package com.ipback.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrustedProxiesTest {

    @Test
    void privatePresetTrustsPrivateAndLoopback() {
        TrustedProxies trusted = TrustedProxies.parse("private");
        assertThat(trusted.isTrusted("10.1.2.3")).isTrue();
        assertThat(trusted.isTrusted("172.18.0.5")).isTrue();
        assertThat(trusted.isTrusted("172.31.255.254")).isTrue();
        assertThat(trusted.isTrusted("192.168.1.49")).isTrue();
        assertThat(trusted.isTrusted("127.0.0.1")).isTrue();
        assertThat(trusted.isTrusted("169.254.1.1")).isTrue();
        assertThat(trusted.isTrusted("::1")).isTrue();
        assertThat(trusted.isTrusted("fe80::1")).isTrue();
        assertThat(trusted.isTrusted("fc00::1")).isTrue();
        assertThat(trusted.isTrusted("fd12:3456::1")).isTrue();
    }

    @Test
    void privatePresetRejectsPublicAndCgnat() {
        TrustedProxies trusted = TrustedProxies.parse("private");
        assertThat(trusted.isTrusted("8.8.8.8")).isFalse();
        assertThat(trusted.isTrusted("203.0.113.7")).isFalse();
        assertThat(trusted.isTrusted("1.1.1.1")).isFalse();
        assertThat(trusted.isTrusted("100.64.0.1")).isFalse(); // RFC 6598 CGNAT is shared ISP space
        assertThat(trusted.isTrusted("2001:db8::1")).isFalse();
        assertThat(trusted.isTrusted("172.32.0.1")).isFalse(); // /12 之外
        assertThat(trusted.isTrusted((String) null)).isFalse();
        assertThat(trusted.isTrusted("not-an-ip")).isFalse();
    }

    @Test
    void noneTrustsNothing() {
        TrustedProxies trusted = TrustedProxies.parse("none");
        assertThat(trusted.isTrusted("10.0.0.1")).isFalse();
        assertThat(trusted.isTrusted("127.0.0.1")).isFalse();
        assertThat(trusted.isTrusted("::1")).isFalse();
        assertThat(trusted.describe()).isEqualTo("none");
    }

    @Test
    void blankAndNullFailClosedToNone() {
        assertThat(TrustedProxies.parse(null).describe()).isEqualTo("none");
        assertThat(TrustedProxies.parse(null).isTrusted("10.0.0.1")).isFalse();
        assertThat(TrustedProxies.parse("  ").describe()).isEqualTo("none");
        assertThat(TrustedProxies.parse("  ").isTrusted("127.0.0.1")).isFalse();
        assertThat(TrustedProxies.parse(",").describe()).isEqualTo("none");
    }

    @Test
    void explicitCidrs() {
        TrustedProxies trusted = TrustedProxies.parse("172.18.0.0/16,fd00::/8");
        assertThat(trusted.isTrusted("172.18.0.5")).isTrue();
        assertThat(trusted.isTrusted("172.18.255.255")).isTrue();
        assertThat(trusted.isTrusted("172.19.0.1")).isFalse();
        assertThat(trusted.isTrusted("10.0.0.1")).isFalse();
        assertThat(trusted.isTrusted("fd00::1")).isTrue();
        assertThat(trusted.isTrusted("fc00::1")).isFalse(); // fc00 在 fd00::/8 之外
        assertThat(trusted.describe()).isEqualTo("172.18.0.0/16,fd00::/8");
    }

    @Test
    void cidrWithNonZeroHostBitsMatchesWholePrefixBlock() {
        TrustedProxies trusted = TrustedProxies.parse("10.0.0.5/24");
        assertThat(trusted.isTrusted("10.0.0.1")).isTrue();
        assertThat(trusted.isTrusted("10.0.0.5")).isTrue();
        assertThat(trusted.isTrusted("10.0.0.254")).isTrue();
        assertThat(trusted.isTrusted("10.0.1.1")).isFalse();
    }

    @Test
    void ipv4MappedIpv6CidrMatchesNormalizedIpv4() {
        TrustedProxies trusted = TrustedProxies.parse("::ffff:172.18.0.0/112");
        assertThat(trusted.isTrusted("172.18.0.5")).isTrue();
        assertThat(trusted.isTrusted("172.19.0.5")).isFalse();
    }

    @Test
    void singleIpIsTreatedAsExactAddress() {
        TrustedProxies trusted = TrustedProxies.parse("172.18.0.5");
        assertThat(trusted.isTrusted("172.18.0.5")).isTrue();
        assertThat(trusted.isTrusted("172.18.0.6")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "banana", "example.com", "10.0.0.1-10.0.0.5", "10.*.0.1", "192.168.1",
            "010.0.0.1/8", "10.0.0.0/33", "10.0.0.0/-1", "10.0.0.0/08", "10.0.0.0/8/16",
            "fe80::1%eth0/64", "fe80::/129", "10.0.0.1/"
    })
    void invalidSpecFailsFast(String invalid) {
        assertThatThrownBy(() -> TrustedProxies.parse(invalid))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
