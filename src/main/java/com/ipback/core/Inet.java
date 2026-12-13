package com.ipback.core;

import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;

import java.util.regex.Pattern;

/**
 * 严格的 IP 解析与规范化工具。
 *
 * <p>不使用 {@code InetAddress.getByName}：它会对主机名做 DNS 解析，
 * 拿请求头做参数时等于对攻击者可控的值发起网络请求（SSRF 风险）。
 * 本类只做纯字符串解析，解析失败返回 {@code null}。</p>
 *
 * <p>比 ipaddress 库默认行为更严格：拒绝 3 段 IPv4（库会补全成 192.168.0.1）、
 * 前导零（01.2.3.4）、区间（1.2.3.4-1.2.3.5）、前缀（10.0.0.0/8）和
 * zone 标识（fe80::1%eth0）—— XFF 里的地址必须是单个明确的 IP。</p>
 */
public final class Inet {

    /** 严格点分四段 IPv4：每段 0-255、无前导零（"0" 本身合法）。 */
    private static final Pattern STRICT_IPV4 =
            Pattern.compile("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$");

    private Inet() {
    }

    /**
     * 把字符串解析为规范化 IP。
     *
     * <ul>
     *   <li>IPv4-mapped IPv6（如 {@code ::ffff:1.2.3.4}）规范成 IPv4（{@code 1.2.3.4}），
     *       便于和信任网段统一比较；</li>
     *   <li>IPv6 输出 RFC 5952 压缩形式（{@code 2001:db8::1}）；</li>
     *   <li>非单个明确 IP（主机名、带端口、区间、前缀、前导零、3 段形态）一律返回 {@code null}。</li>
     * </ul>
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.indexOf('%') >= 0) {
            return null;
        }
        // 纯 IPv4 形态先过严格正则：库对 3 段与前导零过于宽容
        if (s.indexOf('.') >= 0 && s.indexOf(':') < 0 && !STRICT_IPV4.matcher(s).matches()) {
            return null;
        }
        IPAddress parsed = new IPAddressString(s).getAddress();
        if (parsed == null || parsed.isMultiple() || parsed.getPrefixLength() != null) {
            return null;
        }
        if (parsed.isIPv4Convertible()) {
            parsed = parsed.toIPv4();
        }
        return parsed.toCompressedString();
    }
}
