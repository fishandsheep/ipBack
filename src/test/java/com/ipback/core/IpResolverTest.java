package com.ipback.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IpResolverTest {

    // 两种信任模型：实验室默认（私网可信）与生产推荐（显式网段）
    private final IpResolver privateResolver = new IpResolver(TrustedProxies.parse("private"));
    private final IpResolver explicitResolver =
            new IpResolver(TrustedProxies.parse("172.18.0.0/16"));

    // ---- 直连 ----

    @Test
    void directConnectionClientIsRemoteAddr() {
        ChainResult r = privateResolver.resolve("203.0.113.7", null, null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.ipVersion()).isEqualTo(4);
        assertThat(r.ipScope()).isEqualTo("documentation");
        assertThat(r.scheme()).isEqualTo("http");
        assertThat(r.kind()).isEqualTo(SourceKind.REMOTE_ADDR);
        assertThat(r.hops()).hasSize(1);
        assertThat(r.hops().get(0).trusted()).isFalse();
        assertThat(r.clientSuppliedForwardedFor()).isFalse();
        assertThat(r.ignoredEntries()).isEmpty();
    }

    @Test
    void xffFromUntrustedPeerIsIgnoredEntirely() {
        ChainResult r = privateResolver.resolve("203.0.113.7", "6.6.6.6, 7.7.7.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.PEER_UNTRUSTED);
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("6.6.6.6", "7.7.7.7");
        assertThat(r.hops()).hasSize(1);
    }

    // ---- X-Real-IP 兜底 ----

    @Test
    void realIpUsedWhenPeerTrustedAndNoXff() {
        ChainResult r = privateResolver.resolve("172.18.0.5", null, "203.0.113.9");
        assertThat(r.clientIp()).isEqualTo("203.0.113.9");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_REAL_IP);
        assertThat(r.hops()).hasSize(2);
        assertThat(r.hops().get(1).via()).isEqualTo("X-Real-IP");
    }

    @Test
    void realIpIgnoredWhenPeerUntrusted() {
        ChainResult r = privateResolver.resolve("203.0.113.7", null, "1.2.3.4");
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.REMOTE_ADDR);
        assertThat(r.notes()).anyMatch(n -> n.contains("X-Real-IP ignored"));
    }

    @Test
    void unparseableRealIpNotedAndIgnored() {
        ChainResult r = privateResolver.resolve("172.18.0.5", null, "garbage");
        assertThat(r.clientIp()).isEqualTo("172.18.0.5");
        assertThat(r.notes()).anyMatch(n -> n.contains("X-Real-IP"));
    }

    // ---- 单层代理 ----

    @Test
    void singleProxyOverwritingXff() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF);
        assertThat(r.hops()).hasSize(2);
        assertThat(r.hops().get(0).ip()).isEqualTo("172.18.0.5");
        assertThat(r.hops().get(0).trusted()).isTrue();
        assertThat(r.hops().get(1).ip()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isFalse();
    }

    @Test
    void singleProxyDiscrepancyBetweenXffAndRealIpIsNoted() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7", "198.51.100.1");
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.notes()).anyMatch(n -> n.contains("X-Real-IP (198.51.100.1) disagrees"));
    }

    // ---- 多层代理 ----

    @Test
    void multiHopAppendChain() {
        // C(公网) → A(私网) → B(私网) → App；XFF = [C, A]
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7, 172.18.0.9", "172.18.0.9");
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.hops()).extracting(Hop::ip)
                .containsExactly("172.18.0.5", "172.18.0.9", "203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isFalse();
        // 多跳场景中 X-Real-IP 是上一跳代理，不误报冲突
        assertThat(r.notes()).noneMatch(n -> n.contains("disagrees"));
    }

    // ---- 伪造 ----

    @Test
    void spoofedLeftmostEntryIgnoredAndFlagged() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "6.6.6.6, 203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("6.6.6.6");
        assertThat(r.notes()).anyMatch(n -> n.contains("1 entry"));
    }

    @Test
    void spoofSucceedsFromTrustedNetwork_documentedWeakness() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "6.6.6.6, 192.168.1.50", null);
        assertThat(r.clientIp()).isEqualTo("6.6.6.6");
    }

    @Test
    void explicitProxyTrustStopsAtRealClient() {
        ChainResult r = explicitResolver.resolve("172.18.0.5", "6.6.6.6, 192.168.1.50", null);
        assertThat(r.clientIp()).isEqualTo("192.168.1.50");
        assertThat(r.ipScope()).isEqualTo("private");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("6.6.6.6");
    }

    @Test
    void clientOnTrustedNetworkWithNoSpoof() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "192.168.1.50, 172.18.0.9", null);
        assertThat(r.clientIp()).isEqualTo("192.168.1.50");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_ALL_TRUSTED);
    }

    // ---- RFC 7239 Forwarded ----

    @Test
    void rfc7239ForwardedResolvesMultiHopAndProto() {
        ChainResult r = privateResolver.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5",
                null,
                "for=6.6.6.6, for=\"[2001:db8::1]:4711\";proto=https, for=172.18.0.9;proto=https",
                null,
                null,
                "http"));
        assertThat(r.clientIp()).isEqualTo("2001:db8::1");
        assertThat(r.ipVersion()).isEqualTo(6);
        assertThat(r.scheme()).isEqualTo("https");
        assertThat(r.kind()).isEqualTo(SourceKind.FORWARDED);
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("6.6.6.6");
        assertThat(r.hops()).extracting(Hop::via)
                .containsExactly("RemoteAddr", "Forwarded", "Forwarded");
    }

    @Test
    void rfc7239ObfuscatedNodeTruncatesChain() {
        ChainResult r = privateResolver.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5", null, "for=203.0.113.7, for=_hidden, for=172.18.0.9", null, null, "http"));
        assertThat(r.clientIp()).isEqualTo("172.18.0.9");
        assertThat(r.kind()).isEqualTo(SourceKind.FORWARDED_TRUNCATED);
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("203.0.113.7", "_hidden");
        assertThat(r.notes()).anyMatch(n -> n.contains("obfuscated/unknown"));
    }

    @Test
    void autoModePreventsForwardedHeaderSmugglingWhenXffPresent() {
        // Nginx 只写 XFF 不剥离 Forwarded；攻击者注入 Forwarded: for=6.6.6.6 → XFF 胜出且告警
        ChainResult r = explicitResolver.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5", "203.0.113.7", "for=6.6.6.6", null, null, "http"));
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF);
        assertThat(r.notes()).anyMatch(n -> n.contains("Both X-Forwarded-For and Forwarded"));
    }

    @Test
    void forwardedModePrefersForwardedOverXff() {
        IpResolver rfcResolver = new IpResolver(
                TrustedProxies.parse("172.18.0.0/16"), ForwardingHeaderMode.FORWARDED);
        ChainResult r = rfcResolver.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5", "6.6.6.6", "for=203.0.113.7;proto=https", null, null, "http"));
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.FORWARDED);
        assertThat(r.scheme()).isEqualTo("https");
        assertThat(r.notes()).anyMatch(n -> n.contains("Both Forwarded and X-Forwarded-For"));
    }

    @Test
    void xffOnlyModeIgnoresForwardedHeader() {
        IpResolver xffOnly = new IpResolver(
                TrustedProxies.parse("172.18.0.0/16"), ForwardingHeaderMode.XFF);
        ChainResult r = xffOnly.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5", null, "for=6.6.6.6", null, null, "http"));
        assertThat(r.clientIp()).isEqualTo("172.18.0.5");
        assertThat(r.kind()).isEqualTo(SourceKind.REMOTE_ADDR);
        assertThat(r.notes()).anyMatch(n -> n.contains("Forwarded header ignored"));
    }

    @Test
    void invalidForwardingHeaderModeFailsFast() {
        assertThatThrownBy(() -> ForwardingHeaderMode.parse("bogus"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- Scheme 安全验证 ----

    @Test
    void forwardedProtoTrustedOnlyFromTrustedPeer() {
        ChainResult trustedRes = explicitResolver.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5", "203.0.113.7", null, null, "https", "http"));
        assertThat(trustedRes.scheme()).isEqualTo("https");

        ChainResult untrustedRes = explicitResolver.resolve(new IpResolver.RequestEvidence(
                "203.0.113.7", null, null, null, "https", "http"));
        assertThat(untrustedRes.scheme()).isEqualTo("http");
        assertThat(untrustedRes.notes()).anyMatch(n -> n.contains("X-Forwarded-Proto"));
    }

    @Test
    void invalidForwardedProtoIsIgnoredAndNoted() {
        ChainResult r = explicitResolver.resolve(new IpResolver.RequestEvidence(
                "172.18.0.5", "203.0.113.7", null, null, "javascript", "http"));
        assertThat(r.scheme()).isEqualTo("http");
        assertThat(r.notes()).anyMatch(n -> n.contains("X-Forwarded-Proto value is invalid"));
    }

    // ---- 异常输入与安全边界 ----

    @Test
    void garbageEntriesOnTheLeftAreFlagged() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "unknown, 203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("unknown");
    }

    @Test
    void garbageEntryEncounteredDuringWalkTruncatesChain() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7, garbage, 172.18.0.9", null);
        assertThat(r.clientIp()).isEqualTo("172.18.0.9");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_TRUNCATED);
        assertThat(r.notes()).anyMatch(n -> n.contains("garbage"));
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.ignoredEntries()).containsExactly("203.0.113.7", "garbage");
    }

    @Test
    void emptyMiddleXffEntryTruncatesChain() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7, , 172.18.0.9", null);
        assertThat(r.clientIp()).isEqualTo("172.18.0.9");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_TRUNCATED);
        assertThat(r.notes()).anyMatch(n -> n.contains("<empty>"));
    }

    @Test
    void invalidPortOrBracketSuffixRejected() {
        ChainResult badV4 = privateResolver.resolve("172.18.0.5", "203.0.113.7:notaport", null);
        assertThat(badV4.kind()).isEqualTo(SourceKind.XFF_TRUNCATED);
        assertThat(badV4.clientIp()).isEqualTo("172.18.0.5");

        ChainResult badV6 = privateResolver.resolve("172.18.0.5", "[2001:db8::1]garbage", null);
        assertThat(badV6.kind()).isEqualTo(SourceKind.XFF_TRUNCATED);
        assertThat(badV6.clientIp()).isEqualTo("172.18.0.5");
    }

    @Test
    void oversizedGarbageSnippetIsBounded() {
        String huge = "A".repeat(2000);
        ChainResult r = privateResolver.resolve("172.18.0.5", huge, null);
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_TRUNCATED);
        assertThat(r.notes().get(0).length()).isLessThan(200);
        assertThat(r.ignoredEntries().get(0).length()).isLessThan(120);
    }

    @Test
    void blankXffBehavesLikeDirect() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "   ", null);
        assertThat(r.clientIp()).isEqualTo("172.18.0.5");
        assertThat(r.kind()).isEqualTo(SourceKind.REMOTE_ADDR);
    }

    // ---- IPv6 与端口形态 ----

    @Test
    void ipv6ClientThroughProxy() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "2001:db8::1", null);
        assertThat(r.clientIp()).isEqualTo("2001:db8::1");
        assertThat(r.ipVersion()).isEqualTo(6);
    }

    @Test
    void ipv4MappedEntryNormalized() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "::ffff:203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.ipVersion()).isEqualTo(4);
    }

    @Test
    void portSuffixStripped() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7:54321", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
    }

    @Test
    void bracketedIpv6WithPortStripped() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "[2001:db8::1]:443", null);
        assertThat(r.clientIp()).isEqualTo("2001:db8::1");
    }

    @Test
    void loopbackIpv6RemoteAddrTrusted() {
        ChainResult r = privateResolver.resolve("::1", "203.0.113.7", null);
        assertThat(r.hops().get(0).trusted()).isTrue();
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
    }

    @Test
    void multipleSloppyEntriesWithSpaces() {
        ChainResult r = privateResolver.resolve("172.18.0.5", " 6.6.6.6 ,  203.0.113.7 , 172.18.0.9 ", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
    }
}
