package com.ipback.core;

import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 受信任代理网段集合，决定「哪一跳是我们自己的代理，它追加的 X-Forwarded-For 才可信」。
 *
 * <p>配置三种形态（app.trusted-proxies）：</p>
 * <ul>
 *   <li>{@code private} —— 所有私网/回环/链路本地/ULA 地址。开箱即用，适合实验与内网；
 *       注意：如果真实客户端本身也在私网里，客户端可伪造 XFF 首段（详见 README「安全模型」）。</li>
 *   <li>{@code none} —— 不信任任何代理，RemoteAddr 即客户端（最严格）。</li>
 *   <li>逗号分隔 CIDR 列表（如 {@code 172.18.0.0/16,10.0.0.0/8}）——生产推荐，
 *       精确列出自己代理的网段，客户端伪造的 XFF 会被正确丢弃。</li>
 * </ul>
 */
public final class TrustedProxies {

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
    private static final TrustedProxies PRIVATE = new TrustedProxies(PRIVATE_RANGES, "private");

    private final List<IPAddress> ranges;
    private final String description;

    private TrustedProxies(List<String> cidrs, String description) {
        this.ranges = cidrs.stream()
                .map(cidr -> new IPAddressString(cidr.trim()).getAddress())
                .toList();
        this.description = description;
    }

    /** 解析配置值；非法 CIDR 直接抛出异常让应用启动失败（配置错误应当显式失败）。 */
    public static TrustedProxies parse(String spec) {
        String value = spec == null ? "private" : spec.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "", "private" -> PRIVATE;
            case "none" -> NONE;
            default -> {
                List<String> cidrs = new ArrayList<>();
                for (String part : value.split(",")) {
                    String cidr = part.trim();
                    if (cidr.isEmpty()) {
                        continue;
                    }
                    if (new IPAddressString(cidr).getAddress() == null) {
                        throw new IllegalArgumentException("非法网段: " + cidr + "（示例: 172.18.0.0/16 或 10.0.0.8）");
                    }
                    cidrs.add(cidr);
                }
                if (cidrs.isEmpty()) {
                    yield NONE;
                }
                yield new TrustedProxies(cidrs, String.join(",", cidrs));
            }
        };
    }

    /** 该 IP 是否在信任网段内（IPv4-mapped IPv6 已由 Inet.normalize 统一成 IPv4）。 */
    public boolean isTrusted(String normalizedIp) {
        if (normalizedIp == null) {
            return false;
        }
        IPAddress addr = new IPAddressString(normalizedIp).getAddress();
        if (addr == null) {
            return false;
        }
        for (IPAddress range : ranges) {
            if (range.contains(addr)) {
                return true;
            }
        }
        return false;
    }

    /** 供日志与报告展示当前信任配置。 */
    public String describe() {
        return description;
    }
}
