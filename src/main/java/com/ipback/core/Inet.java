package com.ipback.core;

import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 严格的 IP 解析、规范化与网段分类工具（纯内存计算，零外部依赖、零 DNS）。
 *
 * <p>不使用 {@code InetAddress.getByName}：它会对主机名做 DNS 解析，
 * 拿请求头做参数时等于对攻击者可控的值发起网络请求（SSRF 风险）。
 * 本类只做纯字符串解析，解析失败返回 {@code null}。</p>
 *
 * <p>比 ipaddress 库默认行为更严格：拒绝 3 段 IPv4（库会补全成 192.168.0.1）、
 * 前导零（01.2.3.4 及 ::ffff:01.2.3.4）、区间（1.2.3.4-1.2.3.5）、通配符、
 * 前缀（10.0.0.0/8）和 zone 标识（fe80::1%eth0）—— 请求头里的地址必须是单个明确的 IP。</p>
 */
public final class Inet {

    /** 严格点分四段 IPv4：每段 0-255、无前导零（"0" 本身合法）。 */
    private static final Pattern STRICT_IPV4 =
            Pattern.compile("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$");

    /** 严格端口：1-65535、无前导零。 */
    private static final Pattern STRICT_PORT = Pattern.compile("^[1-9]\\d{0,4}$");

    // ---- 零依赖纯数学网段分类表 ----
    private static final IPAddress V4_LOOPBACK = cidr("127.0.0.0/8");
    private static final List<IPAddress> V4_PRIVATE = List.of(
            cidr("10.0.0.0/8"), cidr("172.16.0.0/12"), cidr("192.168.0.0/16"));
    private static final IPAddress V4_LINK_LOCAL = cidr("169.254.0.0/16");
    private static final IPAddress V4_CGNAT = cidr("100.64.0.0/10");
    private static final List<IPAddress> V4_DOCUMENTATION = List.of(
            cidr("192.0.2.0/24"), cidr("198.51.100.0/24"), cidr("203.0.113.0/24"));
    private static final IPAddress V4_MULTICAST = cidr("224.0.0.0/4");
    private static final List<IPAddress> V4_RESERVED = List.of(
            cidr("0.0.0.0/8"), cidr("192.0.0.0/24"), cidr("198.18.0.0/15"), cidr("240.0.0.0/4"));

    private static final IPAddress V6_LOOPBACK = cidr("::1/128");
    private static final IPAddress V6_PRIVATE = cidr("fc00::/7");
    private static final IPAddress V6_LINK_LOCAL = cidr("fe80::/10");
    private static final List<IPAddress> V6_DOCUMENTATION = List.of(
            cidr("2001:db8::/32"), cidr("3fff::/20"));
    private static final IPAddress V6_MULTICAST = cidr("ff00::/8");
    private static final IPAddress V6_GLOBAL_UNICAST = cidr("2000::/3");
    private static final List<IPAddress> V6_SPECIAL_RESERVED = List.of(
            cidr("2001:2::/48"), cidr("2001:10::/28"), cidr("2001:20::/28"));

    private Inet() {
    }

    /**
     * 解析单个明确 IP（不允许端口、前缀、区间、通配符、zone、前导零或 3 段 IPv4）。
     * IPv4-mapped IPv6（如 {@code ::ffff:1.2.3.4}）统一规范为 IPv4。
     */
    public static IPAddress parse(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || containsForbiddenChars(s)) {
            return null;
        }
        boolean hasDot = s.indexOf('.') >= 0;
        boolean hasColon = s.indexOf(':') >= 0;
        if (hasDot && !hasColon) {
            if (!STRICT_IPV4.matcher(s).matches()) {
                return null;
            }
        } else if (hasDot) {
            // IPv6 内嵌 IPv4（如 ::ffff:203.0.113.7）：最后冒号后的 IPv4 部分同样必须严格合法
            int lastColon = s.lastIndexOf(':');
            String embeddedV4 = s.substring(lastColon + 1);
            if (!STRICT_IPV4.matcher(embeddedV4).matches()) {
                return null;
            }
        }
        IPAddress parsed = new IPAddressString(s).getAddress();
        if (parsed == null || parsed.isMultiple() || parsed.getPrefixLength() != null) {
            return null;
        }
        if (parsed.isIPv4Convertible()) {
            parsed = parsed.toIPv4();
        }
        return parsed;
    }

    /**
     * 解析单个明确 IP 并返回规范化字符串（IPv4 点分四段 / IPv6 RFC 5952 压缩形式）。
     */
    public static String normalize(String raw) {
        IPAddress parsed = parse(raw);
        return parsed != null ? parsed.toCompressedString() : null;
    }

    /**
     * 解析允许附带合法端口的代理头地址：
     * {@code 203.0.113.7}、{@code 203.0.113.7:54321}、{@code 2001:db8::1}、
     * {@code [2001:db8::1]}、{@code [2001:db8::1]:443}。
     * 非法端口（如 {@code :notaport}、{@code :99999}、{@code :0}）或括号后垃圾字符一律拒绝。
     */
    public static IPAddress parseWithOptionalPort(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close <= 1) {
                return null;
            }
            String inside = s.substring(1, close);
            // 方括号仅用于 IPv6 字面量（RFC 3986 / RFC 7239）
            if (inside.indexOf(':') < 0) {
                return null;
            }
            if (close < s.length() - 1) {
                if (s.charAt(close + 1) != ':') {
                    return null;
                }
                if (!isValidPort(s.substring(close + 2))) {
                    return null;
                }
            }
            return parse(inside);
        }
        int colon = s.indexOf(':');
        if (colon > 0 && s.indexOf(':', colon + 1) == -1 && s.indexOf('.') >= 0) {
            String host = s.substring(0, colon);
            String port = s.substring(colon + 1);
            if (!isValidPort(port)) {
                return null;
            }
            return parse(host);
        }
        return parse(s);
    }

    /** 返回地址协议族版本：4 或 6（未知返回 null）。 */
    public static Integer version(IPAddress addr) {
        if (addr == null) {
            return null;
        }
        return addr.isIPv4() ? 4 : 6;
    }

    /**
     * 零数据库纯数学网段分类，辅助代理排障（如识别 SNAT/Docker/CGNAT/测试网段）。
     * 返回值：{@code public} / {@code private} / {@code loopback} / {@code link-local} /
     * {@code cgnat} / {@code documentation} / {@code multicast} / {@code reserved} / {@code unknown}。
     */
    public static String scope(IPAddress addr) {
        if (addr == null) {
            return "unknown";
        }
        if (addr.isIPv4()) {
            if (V4_LOOPBACK.contains(addr)) return "loopback";
            if (containsAny(V4_PRIVATE, addr)) return "private";
            if (V4_LINK_LOCAL.contains(addr)) return "link-local";
            if (V4_CGNAT.contains(addr)) return "cgnat";
            if (containsAny(V4_DOCUMENTATION, addr)) return "documentation";
            if (V4_MULTICAST.contains(addr)) return "multicast";
            if (containsAny(V4_RESERVED, addr)) return "reserved";
            return "public";
        }
        if (V6_LOOPBACK.contains(addr)) return "loopback";
        if (V6_PRIVATE.contains(addr)) return "private";
        if (V6_LINK_LOCAL.contains(addr)) return "link-local";
        if (containsAny(V6_DOCUMENTATION, addr)) return "documentation";
        if (V6_MULTICAST.contains(addr)) return "multicast";
        if (containsAny(V6_SPECIAL_RESERVED, addr)) return "reserved";
        if (V6_GLOBAL_UNICAST.contains(addr)) return "public";
        return "reserved";
    }

    /** 校验单个 IP 字符串是否满足严格单地址语法（不含端口与前缀）。 */
    static boolean isStrictIpv4(String s) {
        return STRICT_IPV4.matcher(s).matches();
    }

    static boolean containsForbiddenChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' || c == '/' || c == '-' || c == '*' || c == '_') {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidPort(String port) {
        if (!STRICT_PORT.matcher(port).matches()) {
            return false;
        }
        int num = Integer.parseInt(port);
        return num >= 1 && num <= 65535;
    }

    private static boolean containsAny(List<IPAddress> ranges, IPAddress addr) {
        for (IPAddress range : ranges) {
            if (range.contains(addr)) {
                return true;
            }
        }
        return false;
    }

    private static IPAddress cidr(String spec) {
        return new IPAddressString(spec).getAddress().toPrefixBlock();
    }
}
