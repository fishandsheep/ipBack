package com.ipback.core;

/**
 * 请求链路上的一跳：这个地址是谁、是否可信、依据从哪来。
 *
 * @param ip      规范化后的地址
 * @param trusted 是否在信任网段内
 * @param via     该地址的来源（"RemoteAddr" / "X-Forwarded-For" / "X-Real-IP"）
 */
public record Hop(String ip, boolean trusted, String via) {
}
