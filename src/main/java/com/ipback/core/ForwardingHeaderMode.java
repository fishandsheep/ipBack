package com.ipback.core;

import java.util.Locale;

/**
 * 当可信代理同时发送多种转发头时的优先策略（app.forwarding-header / FORWARDING_HEADER）。
 *
 * <ul>
 *   <li>{@link #AUTO}（默认）—— 有 {@code X-Forwarded-For} 时优先走 XFF（防止未清理 {@code Forwarded}
 *       头的 Nginx/HAProxy 被客户端注入 {@code Forwarded} 绕过）；仅含 RFC 7239 {@code Forwarded}
 *       时自动走 {@code Forwarded}；两者都无时兜底 {@code X-Real-IP}。</li>
 *   <li>{@link #XFF} —— 只认 {@code X-Forwarded-For}（与 {@code X-Real-IP} 兜底），忽略 {@code Forwarded}。</li>
 *   <li>{@link #FORWARDED} —— 优先认 RFC 7239 {@code Forwarded}（适合 Envoy/Caddy 等纯 RFC 7239 架构）。</li>
 * </ul>
 */
public enum ForwardingHeaderMode {
    AUTO,
    XFF,
    FORWARDED;

    public static ForwardingHeaderMode parse(String spec) {
        if (spec == null || spec.isBlank()) {
            return AUTO;
        }
        return switch (spec.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> AUTO;
            case "xff", "x-forwarded-for" -> XFF;
            case "forwarded", "rfc7239" -> FORWARDED;
            default -> throw new IllegalArgumentException(
                    "Invalid forwarding-header mode: '" + spec + "' (expected: auto, xff, forwarded)");
        };
    }
}
