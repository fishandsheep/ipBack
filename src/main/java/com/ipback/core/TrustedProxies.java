package com.ipback.core;

import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 受信任代理网段集合，决定「哪一跳是我们自己的代理，它追加的转发头才可信」。
 *
 * <p>配置三种形态（app.trusted-proxies）：</p>
 * <ul>
 *   <li>{@code none}（默认 / 空值回落，安全默认）—— 不信任任何代理，RemoteAddr 即客户端。</li>
 *   <li>逗号分隔 CIDR/IP 列表（如 {@code 172.18.0.0/16,10.0.0.8}）—— 生产推荐，
 *       精确列出自己代理的网段，客户端伪造的转发头会被正确丢弃。</li>
 *   <li>{@code private} —— 所有私网/回环/链路本地/ULA 地址（显式开启，适合实验与内网；
 *       注意：如果真实客户端本身也在私网里，客户端可伪造 XFF 首段，详见 README「安全模型」）。</li>
 * </ul>
 */
public final class TrustedProxies {

    private static final Pattern STRICT_PREFIX = Pattern.compile("^(0|[1-9]\\d{0,2})$");

    /** 私网/回环/链路本地预设（IPv4 + IPv6）。 */
    private static final List<String> PRIVATE_RANGES = List.of(
            "10.0.0.0/8",        // RFC1918 A
            "172.16.0.0/12",     // RFC1918 B（Docker Bridge 默认在此）
            "192.168.0.0/16",    // RFC1918 C
            "127.0.0.0/8",       // IPv4 回环
            "169.254.0.0/16",    // IPv4 链路本地
            "::1/128",           // IPv6 回环
            "fe80::/10",         // IPv6 链路本地
            "fc00::/7"           // IPv6 ULA
    );

    private static final TrustedProxies NONE = new TrustedProxies(List.of(), "none");
    private static final TrustedProxies PRIVATE = new TrustedProxies(
            PRIVATE_RANGES.stream().map(TrustedProxies::parseEntry).toList(), "private");

    private final List<IPAddress> ranges;
    private final String description;

    private TrustedProxies(List<IPAddress> ranges, String description) {
        this.ranges = List.copyOf(ranges);
        this.description = description;
    }

    /**
     * 解析配置值。
     * <ul>
     *   <li>{@code null}、空白或 {@code none} → {@code none}（安全默认，fail-closed）；</li>
     *   <li>{@code private} → 全部私网/回环/链路本地/ULA；</li>
     *   <li>非法 IP/CIDR 直接抛出 {@link IllegalArgumentException} 让应用启动失败。</li>
     * </ul>
     */
    public static TrustedProxies parse(String spec) {
        if (spec == null) {
            return NONE;
        }
        String value = spec.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "", "none" -> NONE;
            case "private" -> PRIVATE;
            default -> {
                List<IPAddress> parsed = new ArrayList<>();
                List<String> labels = new ArrayList<>();
                for (String part : value.split(",")) {
                    String token = part.trim();
                    if (token.isEmpty()) {
                        continue;
                    }
                    parsed.add(parseEntry(token));
                    labels.add(token);
                }
                if (parsed.isEmpty()) {
                    yield NONE;
                }
                yield new TrustedProxies(parsed, String.join(",", labels));
            }
        };
    }

    /** 热路径：直接匹配已解析的 {@link IPAddress}，避免重复解析字符串。 */
    public boolean isTrusted(IPAddress addr) {
        if (addr == null || ranges.isEmpty()) {
            return false;
        }
        for (IPAddress range : ranges) {
            if (range.contains(addr)) {
                return true;
            }
        }
        return false;
    }

    /** 该 IP 字符串是否在信任网段内（IPv4-mapped IPv6 由 Inet.parse 统一成 IPv4）。 */
    public boolean isTrusted(String normalizedIp) {
        if (normalizedIp == null || ranges.isEmpty()) {
            return false;
        }
        return isTrusted(Inet.parse(normalizedIp));
    }

    /** 供日志与报告展示当前信任配置。 */
    public String describe() {
        return description;
    }

    /**
     * 严格解析单个 IP 或 CIDR：
     * <ul>
     *   <li>拒绝区间（1.2.3.4-1.2.3.5）、通配符（10.*.0.1）、zone、3 段 IPv4、前导零；</li>
     *   <li>自动 {@code toPrefixBlock()}：允许带主机位的 CIDR（如 {@code 10.0.0.5/24} 正确匹配 {@code 10.0.0.0/24}）；</li>
     *   <li>IPv4-mapped IPv6 CIDR（如 {@code ::ffff:172.18.0.0/112}）规范为对应 IPv4 网段。</li>
     * </ul>
     */
    private static IPAddress parseEntry(String token) {
        int slash = token.indexOf('/');
        if (slash < 0) {
            IPAddress single = Inet.parse(token);
            if (single == null) {
                throw invalidSpec(token);
            }
            return single;
        }
        if (token.indexOf('/', slash + 1) >= 0) {
            throw invalidSpec(token);
        }
        String ipPart = token.substring(0, slash);
        String prefixPart = token.substring(slash + 1);
        if (!STRICT_PREFIX.matcher(prefixPart).matches()) {
            throw invalidSpec(token);
        }
        int prefix = Integer.parseInt(prefixPart);

        // 先按原始地址严格校验语法（保留 IPv6 形态以便校验前缀长度）
        if (ipPart.isEmpty() || Inet.containsForbiddenChars(ipPart)) {
            throw invalidSpec(token);
        }
        boolean hasDot = ipPart.indexOf('.') >= 0;
        boolean hasColon = ipPart.indexOf(':') >= 0;
        if (hasDot && !hasColon && !Inet.isStrictIpv4(ipPart)) {
            throw invalidSpec(token);
        }
        if (hasDot && hasColon) {
            int lastColon = ipPart.lastIndexOf(':');
            if (!Inet.isStrictIpv4(ipPart.substring(lastColon + 1))) {
                throw invalidSpec(token);
            }
        }
        IPAddress base = new IPAddressString(ipPart).getAddress();
        if (base == null || base.isMultiple() || base.getPrefixLength() != null) {
            throw invalidSpec(token);
        }
        int maxPrefix = base.isIPv4() ? 32 : 128;
        if (prefix < 0 || prefix > maxPrefix) {
            throw invalidSpec(token);
        }
        // IPv4-mapped IPv6 CIDR（前缀 >= 96）转为 IPv4 CIDR，以便与规范化后的 IPv4 匹配
        if (!base.isIPv4() && base.isIPv4Convertible() && prefix >= 96) {
            IPAddress v4 = base.toIPv4();
            return v4.setPrefixLength(prefix - 96, false).toPrefixBlock();
        }
        return base.setPrefixLength(prefix, false).toPrefixBlock();
    }

    private static IllegalArgumentException invalidSpec(String token) {
        return new IllegalArgumentException(
                "Invalid trusted proxy CIDR/IP: '" + token + "' (examples: 172.18.0.0/16, 10.0.0.8, private, none)");
    }
}
