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
 * @param ipVersion                  IP 协议版本：4 / 6 / null
 * @param ipScope                    网段分类：public / private / loopback / link-local / cgnat / documentation / multicast / reserved / unknown
 * @param scheme                     经信任校验的请求协议：http / https
 * @param hops                       从 App 出发逐跳向外走的链路（hop0 = RemoteAddr）
 * @param clientSuppliedForwardedFor 转发头里存在未被可信代理消费的剩余条目 —— 客户端自己塞的，已丢弃
 * @param ignoredEntries             被忽略的客户端自报/无法解析条目（安全截断，供取证与页面展示）
 * @param notes                      值得注意的诊断事实（例如伪造、冲突头、不可信协议头被忽略）
 */
public record ChainResult(
        SourceKind kind,
        String clientIp,
        Integer ipVersion,
        String ipScope,
        String scheme,
        List<Hop> hops,
        boolean clientSuppliedForwardedFor,
        List<String> ignoredEntries,
        List<String> notes) {

    /** 人类可读的判定依据（英文诊断文本，中文解释见各 README）。 */
    public String describe() {
        int proxies = trustedHopCount();
        String proxyWord = proxies == 1 ? "proxy" : "proxies";
        return switch (kind) {
            case REMOTE_ADDR -> "RemoteAddr (direct connection)";
            case PEER_UNTRUSTED -> "RemoteAddr (peer " + hops.get(0).ip()
                    + " is not a trusted proxy; forwarding headers were ignored)";
            case XFF -> "X-Forwarded-For (via " + proxies + " trusted " + proxyWord + ")";
            case XFF_ALL_TRUSTED -> "X-Forwarded-For (all hops trusted, outermost known hop used)";
            case XFF_TRUNCATED -> "X-Forwarded-For (chain truncated at unparseable entry, "
                    + "last verifiable hop used)";
            case XFF_REAL_IP -> "X-Real-IP (peer " + hops.get(0).ip() + " is a trusted proxy)";
            case FORWARDED -> "Forwarded (RFC 7239, via " + proxies + " trusted " + proxyWord + ")";
            case FORWARDED_ALL_TRUSTED -> "Forwarded (RFC 7239, all hops trusted, outermost known hop used)";
            case FORWARDED_TRUNCATED -> "Forwarded (RFC 7239, chain truncated at unparseable or obfuscated entry, "
                    + "last verifiable hop used)";
        };
    }

    /** 走过的可信代理跳数（不含客户端本身）。 */
    public int trustedHopCount() {
        long trusted = hops.stream().filter(Hop::trusted).count();
        return (int) Math.min(trusted, Math.max(0, hops.size() - 1));
    }
}
