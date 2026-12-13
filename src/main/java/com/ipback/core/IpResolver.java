package com.ipback.core;

import inet.ipaddr.IPAddress;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 客户端真实 IP 与代理链路取证解析器 —— 整个服务的核心。
 *
 * <p>模型：每个可信代理在转发时会把它「看到的对端地址」追加到转发头（{@code X-Forwarded-For}
 * 或 RFC 7239 {@code Forwarded}）末尾。从 RemoteAddr 出发、沿转发头从右往左走，
 * 只要当前跳是可信代理，它左边的条目就可信地描述了再往外的一跳；遇到第一个不可信地址，
 * 它就是客户端。</p>
 *
 * <p>安全特性：</p>
 * <ul>
 *   <li>客户端伪造的左侧条目永不被采信，且通过 {@code clientSuppliedForwardedFor} 与
 *       {@code ignoredEntries} 明确暴露；</li>
 *   <li>默认 {@link ForwardingHeaderMode#AUTO} 在 XFF 与 Forwarded 同时出现时优先 XFF
 *       并告警，防止未清理 Forwarded 头的传统反代（Nginx/HAProxy）被头走私绕过；</li>
 *   <li>{@code X-Forwarded-Proto} / {@code Forwarded: proto=} 仅在对端可信时采信；</li>
 *   <li>诊断文本对攻击者可控的原始片段做长度封顶，防止日志/响应膨胀。</li>
 * </ul>
 */
@Component
public class IpResolver {

    /** 诊断文本中原始片段的最大长度（防超大恶意头膨胀响应）。 */
    private static final int MAX_SNIPPET_LEN = 96;

    /** 最多记录多少条被忽略的客户端注入条目（防超大逗号列表内存膨胀）。 */
    private static final int MAX_IGNORED_ENTRIES = 16;

    private final TrustedProxies trusted;
    private final ForwardingHeaderMode headerMode;

    /** 一次请求的原始取证输入（与 Servlet 解耦，便于单测）。 */
    public record RequestEvidence(
            String remoteAddr,
            String forwardedFor,
            String forwarded,
            String realIp,
            String forwardedProto,
            String requestScheme) {
    }

    public IpResolver(TrustedProxies trusted) {
        this(trusted, ForwardingHeaderMode.AUTO);
    }

    @Autowired
    public IpResolver(TrustedProxies trusted, ForwardingHeaderMode headerMode) {
        this.trusted = trusted;
        this.headerMode = headerMode != null ? headerMode : ForwardingHeaderMode.AUTO;
    }

    /** 便捷重载：只传 RemoteAddr + XFF + X-Real-IP（兼容既有调用与单测）。 */
    public ChainResult resolve(String remoteAddr, String forwardedFor, String realIp) {
        return resolve(new RequestEvidence(remoteAddr, forwardedFor, null, realIp, null, "http"));
    }

    /** 解析一次请求的完整链路、可信协议与取证结论。 */
    public ChainResult resolve(RequestEvidence ev) {
        IPAddress startAddr = Inet.parse(ev.remoteAddr());
        boolean peerTrusted = trusted.isTrusted(startAddr);
        String hop0 = startAddr != null ? startAddr.toCompressedString() : "unknown";

        List<String> notes = new ArrayList<>();
        List<Hop> hops = new ArrayList<>();
        hops.add(new Hop(hop0, peerTrusted, "RemoteAddr"));

        List<String> xffEntries = parseForwardedFor(ev.forwardedFor());
        List<ForwardedParser.Element> forwardedElements = ForwardedParser.parse(ev.forwarded());
        boolean hasXff = !xffEntries.isEmpty();
        boolean hasForwarded = !forwardedElements.isEmpty();

        String baseScheme = normalizeScheme(ev.requestScheme(), "http");

        // ---- 场景 1：TCP 对端不可信 —— 一切客户端自报转发头一律忽略 ----
        if (!peerTrusted) {
            if (hasXff || hasForwarded) {
                List<String> ignored = new ArrayList<>();
                if (hasXff) {
                    collectIgnored(ignored, xffEntries);
                }
                if (hasForwarded) {
                    collectIgnored(ignored, forwardedElements.stream()
                            .map(e -> e.forValue() != null ? e.forValue() : e.raw())
                            .toList());
                }
                int totalIgnored = xffEntries.size() + forwardedElements.size();
                notes.add(headerListLabel(hasXff, hasForwarded) + " has " + totalIgnored
                        + " entr" + (totalIgnored == 1 ? "y" : "ies")
                        + " not vouched for by a trusted proxy (client-injectable), ignored");
                noteUntrustedProtoIfPresent(ev.forwardedProto(), baseScheme, notes);
                noteUntrustedRealIpIfPresent(ev.realIp(), notes);
                return buildResult(SourceKind.PEER_UNTRUSTED, startAddr, hop0, baseScheme,
                        hops, true, ignored, notes);
            }
            noteUntrustedProtoIfPresent(ev.forwardedProto(), baseScheme, notes);
            noteUntrustedRealIpIfPresent(ev.realIp(), notes);
            return buildResult(SourceKind.REMOTE_ADDR, startAddr, hop0, baseScheme,
                    hops, false, List.of(), notes);
        }

        // ---- 场景 2：TCP 对端可信 —— 按 ForwardingHeaderMode 选定主链路头 ----
        boolean useForwarded = false;
        boolean useXff = false;
        switch (headerMode) {
            case AUTO -> {
                if (hasXff) {
                    useXff = true;
                    if (hasForwarded) {
                        notes.add("Both X-Forwarded-For and Forwarded headers are present; "
                                + "using X-Forwarded-For (strip unused forwarding headers at your proxy)");
                    }
                } else if (hasForwarded) {
                    useForwarded = true;
                }
            }
            case XFF -> {
                if (hasXff) {
                    useXff = true;
                } else if (hasForwarded) {
                    notes.add("Forwarded header ignored (forwarding-header mode is xff)");
                }
            }
            case FORWARDED -> {
                if (hasForwarded) {
                    useForwarded = true;
                    if (hasXff) {
                        notes.add("Both Forwarded and X-Forwarded-For headers are present; "
                                + "using Forwarded (forwarding-header mode is forwarded)");
                    }
                } else if (hasXff) {
                    useXff = true;
                }
            }
        }

        String verifiedScheme = resolveTrustedScheme(
                useForwarded ? forwardedElements : List.of(), ev.forwardedProto(), baseScheme, notes);

        if (useXff) {
            return walkXff(startAddr, hop0, xffEntries, ev.realIp(), verifiedScheme, hops, notes);
        }
        if (useForwarded) {
            return walkForwarded(startAddr, hop0, forwardedElements, ev.realIp(), verifiedScheme, hops, notes);
        }

        // ---- 场景 3：无 XFF / Forwarded，对端可信，尝试 X-Real-IP 兜底 ----
        if (ev.realIp() != null && !ev.realIp().isBlank()) {
            IPAddress candidate = Inet.parseWithOptionalPort(ev.realIp());
            if (candidate != null) {
                String candidateIp = candidate.toCompressedString();
                hops.add(new Hop(candidateIp, trusted.isTrusted(candidate), "X-Real-IP"));
                return buildResult(SourceKind.XFF_REAL_IP, candidate, candidateIp, verifiedScheme,
                        hops, false, List.of(), notes);
            }
            notes.add("X-Real-IP value is not a valid address, ignored: " + snippet(ev.realIp()));
        }
        return buildResult(SourceKind.REMOTE_ADDR, startAddr, hop0, verifiedScheme,
                hops, false, List.of(), notes);
    }

    private ChainResult walkXff(IPAddress startAddr, String hop0, List<String> entries, String realIp,
                                String scheme, List<Hop> hops, List<String> notes) {
        IPAddress currentAddr = startAddr;
        String current = hop0;
        IPAddress clientAddr = startAddr;
        String client = hop0;
        SourceKind kind = SourceKind.XFF;
        boolean clientUntrusted = false;
        boolean hitInvalidEntry = false;
        int idx = entries.size() - 1;

        while (idx >= 0 && trusted.isTrusted(currentAddr)) {
            String raw = entries.get(idx);
            idx--;
            IPAddress parsed = Inet.parseWithOptionalPort(raw);
            if (parsed == null) {
                hitInvalidEntry = true;
                String label = raw.isEmpty() ? "<empty>" : snippet(raw);
                notes.add("X-Forwarded-For contains an unparseable entry, chain ends there: " + label);
                break;
            }
            currentAddr = parsed;
            current = parsed.toCompressedString();
            boolean hopTrusted = trusted.isTrusted(currentAddr);
            hops.add(new Hop(current, hopTrusted, "X-Forwarded-For"));
            if (!hopTrusted) {
                clientAddr = currentAddr;
                client = current;
                kind = SourceKind.XFF;
                clientUntrusted = true;
                break;
            }
        }

        int leftoverEnd = hitInvalidEntry ? idx + 1 : idx; // inclusive index in entries
        int leftoverCount = leftoverEnd + 1;
        boolean leftover = leftoverCount > 0;
        List<String> ignored = List.of();
        if (leftover) {
            ignored = sliceIgnored(entries, leftoverEnd);
            notes.add("X-Forwarded-For has " + leftoverCount
                    + " entr" + (leftoverCount == 1 ? "y" : "ies")
                    + " not vouched for by a trusted proxy (client-injectable), ignored");
        }

        if (hitInvalidEntry) {
            kind = SourceKind.XFF_TRUNCATED;
            clientAddr = currentAddr;
            client = current;
        } else if (!clientUntrusted) {
            kind = SourceKind.XFF_ALL_TRUSTED;
            clientAddr = currentAddr;
            client = current;
        }

        noteSingleProxyRealIpDiscrepancy(hops, client, realIp, notes);
        return buildResult(kind, clientAddr, client, scheme, hops, leftover, ignored, notes);
    }

    private ChainResult walkForwarded(IPAddress startAddr, String hop0, List<ForwardedParser.Element> elements,
                                      String realIp, String scheme, List<Hop> hops, List<String> notes) {
        IPAddress currentAddr = startAddr;
        String current = hop0;
        IPAddress clientAddr = startAddr;
        String client = hop0;
        SourceKind kind = SourceKind.FORWARDED;
        boolean clientUntrusted = false;
        boolean hitInvalidEntry = false;
        int idx = elements.size() - 1;

        while (idx >= 0 && trusted.isTrusted(currentAddr)) {
            ForwardedParser.Element elem = elements.get(idx);
            idx--;
            if (elem.malformed()) {
                hitInvalidEntry = true;
                String label = elem.raw().isEmpty() ? "<empty>" : snippet(elem.raw());
                notes.add("Forwarded contains a malformed element, chain ends there: " + label);
                break;
            }
            if (elem.isObfuscatedOrUnknown()) {
                hitInvalidEntry = true;
                notes.add("Forwarded contains an obfuscated/unknown node (" + snippet(elem.forValue())
                        + "), chain ends there");
                break;
            }
            IPAddress parsed = Inet.parseWithOptionalPort(elem.forValue());
            if (parsed == null) {
                hitInvalidEntry = true;
                notes.add("Forwarded contains an unparseable for= address, chain ends there: "
                        + snippet(elem.forValue()));
                break;
            }
            currentAddr = parsed;
            current = parsed.toCompressedString();
            boolean hopTrusted = trusted.isTrusted(currentAddr);
            hops.add(new Hop(current, hopTrusted, "Forwarded"));
            if (!hopTrusted) {
                clientAddr = currentAddr;
                client = current;
                kind = SourceKind.FORWARDED;
                clientUntrusted = true;
                break;
            }
        }

        int leftoverEnd = hitInvalidEntry ? idx + 1 : idx;
        int leftoverCount = leftoverEnd + 1;
        boolean leftover = leftoverCount > 0;
        List<String> ignored = List.of();
        if (leftover) {
            List<String> rawValues = elements.stream()
                    .map(e -> e.forValue() != null ? e.forValue() : e.raw())
                    .toList();
            ignored = sliceIgnored(rawValues, leftoverEnd);
            notes.add("Forwarded has " + leftoverCount
                    + " entr" + (leftoverCount == 1 ? "y" : "ies")
                    + " not vouched for by a trusted proxy (client-injectable), ignored");
        }

        if (hitInvalidEntry) {
            kind = SourceKind.FORWARDED_TRUNCATED;
            clientAddr = currentAddr;
            client = current;
        } else if (!clientUntrusted) {
            kind = SourceKind.FORWARDED_ALL_TRUSTED;
            clientAddr = currentAddr;
            client = current;
        }

        noteSingleProxyRealIpDiscrepancy(hops, client, realIp, notes);
        return buildResult(kind, clientAddr, client, scheme, hops, leftover, ignored, notes);
    }

    private static ChainResult buildResult(SourceKind kind, IPAddress clientAddr, String clientIp, String scheme,
                                           List<Hop> hops, boolean clientSupplied,
                                           List<String> ignoredEntries, List<String> notes) {
        return new ChainResult(
                kind,
                clientIp,
                Inet.version(clientAddr),
                Inet.scope(clientAddr),
                scheme,
                List.copyOf(hops),
                clientSupplied,
                List.copyOf(ignoredEntries),
                List.copyOf(notes));
    }

    /**
     * 拆分合并后的 XFF 值：逗号分隔、去空白；全空/纯空白视为无 XFF。
     * 若非空白且包含空段（如 {@code 203.0.113.7, , 172.18.0.5}），保留空串以便在回溯时显式识别畸形跳。
     */
    private static List<String> parseForwardedFor(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        String[] parts = value.split(",", -1);
        List<String> entries = new ArrayList<>(parts.length);
        for (String part : parts) {
            entries.add(part.trim());
        }
        return entries;
    }

    /** 仅在单代理场景下比对 X-Real-IP 与解析结论（多跳链路中 X-Real-IP 往往是上一跳代理，不误报）。 */
    private static void noteSingleProxyRealIpDiscrepancy(List<Hop> hops, String resolvedClient,
                                                         String realIp, List<String> notes) {
        if (hops.size() != 2 || realIp == null || realIp.isBlank()) {
            return;
        }
        IPAddress realAddr = Inet.parseWithOptionalPort(realIp);
        if (realAddr != null) {
            String normalizedReal = realAddr.toCompressedString();
            if (!normalizedReal.equals(resolvedClient)) {
                notes.add("X-Real-IP (" + normalizedReal + ") disagrees with resolved client IP ("
                        + resolvedClient + "); check proxy header configuration");
            }
        }
    }

    private static String resolveTrustedScheme(List<ForwardedParser.Element> activeForwarded,
                                               String forwardedProto, String baseScheme, List<String> notes) {
        if (!activeForwarded.isEmpty()) {
            String proto = activeForwarded.get(activeForwarded.size() - 1).proto();
            if (proto != null && !proto.isEmpty()) {
                if ("http".equals(proto) || "https".equals(proto)) {
                    return proto;
                }
                notes.add("Forwarded proto value is invalid, ignored: " + snippet(proto));
            }
        }
        if (forwardedProto != null && !forwardedProto.isBlank()) {
            // 多跳追加时取最右段（离可信边缘最近）
            String[] parts = forwardedProto.split(",");
            String candidate = parts[parts.length - 1].trim().toLowerCase(Locale.ROOT);
            if ("http".equals(candidate) || "https".equals(candidate)) {
                return candidate;
            }
            notes.add("X-Forwarded-Proto value is invalid, ignored: " + snippet(forwardedProto));
        }
        return baseScheme;
    }

    private static void noteUntrustedProtoIfPresent(String forwardedProto, String baseScheme, List<String> notes) {
        if (forwardedProto == null || forwardedProto.isBlank()) {
            return;
        }
        String candidate = forwardedProto.trim().toLowerCase(Locale.ROOT);
        if (!candidate.equals(baseScheme)) {
            notes.add("X-Forwarded-Proto (" + snippet(forwardedProto)
                    + ") ignored because peer is not a trusted proxy");
        }
    }

    private static void noteUntrustedRealIpIfPresent(String realIp, List<String> notes) {
        if (realIp != null && !realIp.isBlank()) {
            notes.add("X-Real-IP ignored because peer is not a trusted proxy");
        }
    }

    private static String normalizeScheme(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return ("https".equals(s) || "http".equals(s)) ? s : fallback;
    }

    private static String headerListLabel(boolean hasXff, boolean hasForwarded) {
        if (hasXff && hasForwarded) {
            return "X-Forwarded-For / Forwarded";
        }
        return hasForwarded ? "Forwarded" : "X-Forwarded-For";
    }

    private static List<String> sliceIgnored(List<String> entries, int inclusiveEnd) {
        int count = inclusiveEnd + 1;
        int start = Math.max(0, count - MAX_IGNORED_ENTRIES);
        List<String> out = new ArrayList<>(Math.min(count, MAX_IGNORED_ENTRIES));
        for (int i = start; i <= inclusiveEnd; i++) {
            String raw = entries.get(i);
            out.add(raw.isEmpty() ? "<empty>" : snippet(raw));
        }
        return Collections.unmodifiableList(out);
    }

    private static void collectIgnored(List<String> target, List<String> entries) {
        for (String raw : entries) {
            if (target.size() >= MAX_IGNORED_ENTRIES) {
                break;
            }
            target.add(raw == null || raw.isEmpty() ? "<empty>" : snippet(raw));
        }
    }

    static String snippet(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() <= MAX_SNIPPET_LEN) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_SNIPPET_LEN) + "...";
    }
}
