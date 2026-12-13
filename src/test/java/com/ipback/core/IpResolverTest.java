package com.ipback.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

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
        assertThat(r.kind()).isEqualTo(SourceKind.REMOTE_ADDR);
        assertThat(r.hops()).hasSize(1);
        assertThat(r.hops().get(0).trusted()).isFalse();
        assertThat(r.clientSuppliedForwardedFor()).isFalse();
    }

    @Test
    void xffFromUntrustedPeerIsIgnoredEntirely() {
        // 客户端直连 App 并自带 XFF（没有任何可信代理背书）
        ChainResult r = privateResolver.resolve("203.0.113.7", "6.6.6.6, 7.7.7.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.PEER_UNTRUSTED);
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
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
    }

    @Test
    void unparseableRealIpNotedAndIgnored() {
        ChainResult r = privateResolver.resolve("172.18.0.5", null, "garbage");
        assertThat(r.clientIp()).isEqualTo("172.18.0.5");
        assertThat(r.notes()).anyMatch(n -> n.contains("X-Real-IP"));
    }

    // ---- 单层代理（Nginx 覆写 XFF —— 本项目实验的形态） ----

    @Test
    void singleProxyOverwritingXff() {
        // Nginx 把 XFF 覆写为真实客户端（步骤 3/4/6 的做法）
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF);
        assertThat(r.hops()).hasSize(2);
        assertThat(r.hops().get(0).ip()).isEqualTo("172.18.0.5");
        assertThat(r.hops().get(0).trusted()).isTrue();
        assertThat(r.hops().get(1).ip()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isFalse();
    }

    // ---- 多层代理（标准「逐跳追加」形态） ----

    @Test
    void multiHopAppendChain() {
        // C(公网) → A(私网) → B(私网) → App；XFF = [C, A]
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7, 172.18.0.9", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.hops()).extracting(Hop::ip)
                .containsExactly("172.18.0.5", "172.18.0.9", "203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isFalse();
    }

    // ---- 伪造 ----

    @Test
    void spoofedLeftmostEntryIgnoredAndFlagged() {
        // 客户端发送 XFF: 6.6.6.6；Nginx 追加真实地址 → [6.6.6.6, 203.0.113.7]
        ChainResult r = privateResolver.resolve("172.18.0.5", "6.6.6.6, 203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
        assertThat(r.notes()).anyMatch(n -> n.contains("1 entry"));
    }

    @Test
    void spoofSucceedsFromTrustedNetwork_documentedWeakness() {
        // 已知且已记录的弱点：真实客户端在「私网可信」范围内、又伪造 XFF 时，
        // 走链会越过真实客户端继续向左，取到伪造值。显式网段（生产推荐）不受影响
        //（见 explicitProxyTrustStopsAtRealClient）。
        ChainResult r = privateResolver.resolve("172.18.0.5", "6.6.6.6, 192.168.1.50", null);
        assertThat(r.clientIp()).isEqualTo("6.6.6.6");
    }

    @Test
    void explicitProxyTrustStopsAtRealClient() {
        // 同样的链路，显式信任只有 172.18.0.0/16：192.168.1.50 不可信 → 停在真实客户端
        ChainResult r = explicitResolver.resolve("172.18.0.5", "6.6.6.6, 192.168.1.50", null);
        assertThat(r.clientIp()).isEqualTo("192.168.1.50");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
    }

    @Test
    void clientOnTrustedNetworkWithNoSpoof() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "192.168.1.50, 172.18.0.9", null);
        assertThat(r.clientIp()).isEqualTo("192.168.1.50");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_ALL_TRUSTED);
    }

    // ---- 异常输入 ----

    @Test
    void garbageEntriesOnTheLeftAreFlagged() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "unknown, 203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
    }

    @Test
    void garbageEntryEncounteredDuringWalkTruncatesChain() {
        // 可信代理之间转发了一个无法解析的条目 → 链路截断在最后一个可验证跳
        ChainResult r = privateResolver.resolve("172.18.0.5", "203.0.113.7, garbage, 172.18.0.9", null);
        assertThat(r.clientIp()).isEqualTo("172.18.0.9");
        assertThat(r.kind()).isEqualTo(SourceKind.XFF_TRUNCATED);
        assertThat(r.notes()).anyMatch(n -> n.contains("garbage"));
        assertThat(r.clientSuppliedForwardedFor()).isTrue();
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
    }

    @Test
    void ipv4MappedEntryNormalized() {
        ChainResult r = privateResolver.resolve("172.18.0.5", "::ffff:203.0.113.7", null);
        assertThat(r.clientIp()).isEqualTo("203.0.113.7");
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
