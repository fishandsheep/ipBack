package com.ipback.core;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端真实 IP 解析器 —— 整个服务的核心。
 *
 * <p>模型：每个可信代理在转发时会把它「看到的对端地址」追加到 X-Forwarded-For 末尾。
 * 因此 XFF 最右边的条目由离 App 最近的代理写入，越往左离 App 越远。从 RemoteAddr
 * 出发、沿 XFF 从右往左走，只要当前跳是可信代理，它左边的条目就可信地描述了再往外
 * 的一跳；遇到第一个不可信的地址，它就是客户端。</p>
 *
 * <pre>
 *   C ──► A(可信) ──► B(可信) ──► App
 *   RemoteAddr = B；XFF = [C, A]
 *   走法：B 可信 → 取 XFF[1]=A；A 可信 → 取 XFF[0]=C；C 不可信 → 客户端 = C ✓
 * </pre>
 *
 * <p>客户端伪造 XFF 首段（如 {@code X-Forwarded-For: 6.6.6.6}）时，伪造值只会落在
 * 结果左侧、永远不会被走到：真实地址（由我们的代理追加）在更右边，先命中。
 * 伪造段通过 {@code clientSuppliedForwardedFor} 标记暴露出来。</p>
 */
@Component
public class IpResolver {

    private final TrustedProxies trusted;

    public IpResolver(TrustedProxies trusted) {
        this.trusted = trusted;
    }

    /**
     * 解析一次请求的链路。
     *
     * @param remoteAddr TCP 层对端地址（request.getRemoteAddr()，无端口）
     * @param forwardedFor 所有 X-Forwarded-For 头合并后的原始值（可为 null）
     * @param realIp X-Real-IP 头（可为 null，仅在无 XFF 且对端可信时作为兜底）
     */
    public ChainResult resolve(String remoteAddr, String forwardedFor, String realIp) {
        String start = Inet.normalize(remoteAddr);
        List<String> notes = new ArrayList<>();
        List<Hop> hops = new ArrayList<>();

        String hop0 = start != null ? start : "unknown";
        hops.add(new Hop(hop0, trusted.isTrusted(start), "RemoteAddr"));

        List<String> entries = parseForwardedFor(forwardedFor);

        if (entries.isEmpty()) {
            // 无 XFF：链路只有一跳。对端不可信 = 直连，客户端就是它；
            // 对端可信却没有 XFF，再给 X-Real-IP 一次机会（部分代理只写这个头）。
            if (trusted.isTrusted(start) && realIp != null) {
                String candidate = Inet.normalize(realIp);
                if (candidate != null) {
                    hops.add(new Hop(candidate, trusted.isTrusted(candidate), "X-Real-IP"));
                    return new ChainResult(SourceKind.XFF_REAL_IP, candidate,
                            List.copyOf(hops), false, notes);
                }
                notes.add("X-Real-IP value is not a valid address, ignored: " + realIp);
            }
            return new ChainResult(SourceKind.REMOTE_ADDR, hop0, List.copyOf(hops), false, notes);
        }

        // 从右往左走：只要当前跳可信，它左边那条就描述了更外的一跳
        String current = hop0;
        String client = hop0;
        SourceKind kind = trusted.isTrusted(start) ? SourceKind.XFF : SourceKind.PEER_UNTRUSTED;
        boolean clientUntrusted = !trusted.isTrusted(start);
        boolean hitInvalidEntry = false;
        int idx = entries.size() - 1;

        while (idx >= 0 && trusted.isTrusted(current)) {
            String raw = entries.get(idx);
            idx--;
            String ip = Inet.normalize(raw);
            if (ip == null) {
                hitInvalidEntry = true;
                notes.add("X-Forwarded-For contains an unparseable entry, chain ends there: " + raw);
                break;
            }
            current = ip;
            hops.add(new Hop(current, trusted.isTrusted(current), "X-Forwarded-For"));
            if (!trusted.isTrusted(current)) {
                client = current;
                kind = SourceKind.XFF;
                clientUntrusted = true;
                break;
            }
        }

        // hitInvalidEntry 时无法解析的那条本身也没被消费，多算一条
        long leftoverCount = hitInvalidEntry ? idx + 2L : idx + 1L;
        boolean leftover = leftoverCount > 0;
        if (hitInvalidEntry) {
            kind = SourceKind.XFF_TRUNCATED;
            client = current;
        } else if (!clientUntrusted) {
            // XFF 走完、沿途全可信：要么链路在可信域内继续延伸（某代理没追加），
            // 要么是本系列实验里 Nginx 直接覆写 XFF 的情况 —— 最外已知跳就是最佳答案。
            kind = SourceKind.XFF_ALL_TRUSTED;
            client = current;
        }
        if (leftover) {
            notes.add("X-Forwarded-For has " + leftoverCount
                    + " entr" + (leftoverCount == 1 ? "y" : "ies")
                    + " not vouched for by a trusted proxy (client-injectable), ignored");
        }

        return new ChainResult(kind, client, List.copyOf(hops), leftover, notes);
    }

    /**
     * 拆分合并后的 XFF 值：逗号分隔、去空白、容忍少量代理附加的端口（1.2.3.4:5678、[::1]:5678）。
     * 只做切分，合法性留给 {@link Inet#normalize}。
     */
    private static List<String> parseForwardedFor(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> entries = new ArrayList<>();
        for (String part : value.split(",")) {
            String entry = stripPort(part.trim());
            if (!entry.isEmpty()) {
                entries.add(entry);
            }
        }
        return entries;
    }

    /** 去掉代理偶尔附加的端口：[v6]:port / v4:port（IPv6 本身含冒号，只处理带括号或 IPv4 形态）。 */
    private static String stripPort(String entry) {
        if (entry.startsWith("[") && entry.indexOf(']') > 0) {
            return entry.substring(1, entry.indexOf(']'));
        }
        // 恰好一个冒号且左半是 IPv4 形态 → v4:port
        int colon = entry.indexOf(':');
        if (colon > 0 && entry.indexOf(':', colon + 1) == -1
                && entry.indexOf('.') > 0 && entry.indexOf('.') < colon) {
            return entry.substring(0, colon);
        }
        return entry;
    }
}
