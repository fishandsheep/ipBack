package com.ipback.core;

/**
 * 客户端 IP 的判定方式（机器可读；对应的人类可读文本见 {@link ChainResult#describe()}）。
 */
public enum SourceKind {
    /** 无 XFF 且对端不可信：直连，RemoteAddr 即客户端 */
    REMOTE_ADDR,
    /** 对端不可信却携带 XFF：全部忽略 */
    PEER_UNTRUSTED,
    /** 沿 XFF 从右往左走到第一个不可信地址 —— 标准代理链 */
    XFF,
    /** XFF 走完沿途全可信（代理覆写 XFF 或链路在可信域内延伸），取最外已知跳 */
    XFF_ALL_TRUSTED,
    /** XFF 中途遇到无法解析的条目，链路截断 */
    XFF_TRUNCATED,
    /** 无 XFF、对端可信，采用 X-Real-IP 兜底 */
    XFF_REAL_IP
}
