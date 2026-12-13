package com.ipback.core;

import java.util.List;

/**
 * 一次请求的完整链路分析结果。
 *
 * <p>说明文本（{@link #describe()}）用英文：这是给排障者看的诊断输出，
 * 与 JSON API 的字段命名保持同一惯例；页面上的界面文案另行双语。</p>
 *
 * @param kind                       判定方式（机器可读，见 {@link SourceKind}）
 * @param clientIp                   解析出的客户端真实 IP（产品核心输出）
 * @param hops                       从 App 出发逐跳向外走的链路（hop0 = RemoteAddr）
 * @param clientSuppliedForwardedFor XFF 里存在未被可信代理消费的剩余条目 —— 客户端自己塞的，已丢弃
 * @param notes                      值得注意的事实（例如 X-Real-IP 因对端不可信被忽略）
 */
public record ChainResult(
        SourceKind kind,
        String clientIp,
        List<Hop> hops,
        boolean clientSuppliedForwardedFor,
        List<String> notes) {

    /** 人类可读的判定依据（英文诊断文本，中文解释见各 README）。 */
    public String describe() {
        return switch (kind) {
            case REMOTE_ADDR -> "RemoteAddr (direct connection)";
            case PEER_UNTRUSTED -> "RemoteAddr (peer " + hops.get(0).ip()
                    + " is not a trusted proxy; its X-Forwarded-For was ignored)";
            case XFF -> "X-Forwarded-For (via " + trustedHopCount() + " trusted "
                    + (trustedHopCount() == 1 ? "proxy" : "proxies") + ")";
            case XFF_ALL_TRUSTED -> "X-Forwarded-For (all hops trusted, outermost known hop used)";
            case XFF_TRUNCATED -> "X-Forwarded-For (chain truncated at unparseable entry, "
                    + "last verifiable hop used)";
            case XFF_REAL_IP -> "X-Real-IP (peer " + hops.get(0).ip() + " is a trusted proxy)";
        };
    }

    /** 走过的可信代理跳数（不含客户端本身）。 */
    public int trustedHopCount() {
        long trusted = hops.stream().filter(Hop::trusted).count();
        return (int) Math.min(trusted, Math.max(0, hops.size() - 1));
    }
}
