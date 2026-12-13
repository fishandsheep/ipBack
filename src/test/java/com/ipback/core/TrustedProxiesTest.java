package com.ipback.core;

import org.junit.jupiter.api.Test;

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
    void privatePresetRejectsPublic() {
        TrustedProxies trusted = TrustedProxies.parse("private");
        assertThat(trusted.isTrusted("8.8.8.8")).isFalse();
        assertThat(trusted.isTrusted("203.0.113.7")).isFalse();
        assertThat(trusted.isTrusted("1.1.1.1")).isFalse();
        assertThat(trusted.isTrusted("2001:db8::1")).isFalse();
        assertThat(trusted.isTrusted("172.32.0.1")).isFalse(); // /12 之外
        assertThat(trusted.isTrusted(null)).isFalse();
        assertThat(trusted.isTrusted("not-an-ip")).isFalse();
    }

    @Test
    void noneTrustsNothing() {
        TrustedProxies trusted = TrustedProxies.parse("none");
        assertThat(trusted.isTrusted("10.0.0.1")).isFalse();
        assertThat(trusted.isTrusted("127.0.0.1")).isFalse();
        assertThat(trusted.isTrusted("::1")).isFalse();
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
    void singleIpIsTreatedAsExactAddress() {
        TrustedProxies trusted = TrustedProxies.parse("172.18.0.5");
        assertThat(trusted.isTrusted("172.18.0.5")).isTrue();
        assertThat(trusted.isTrusted("172.18.0.6")).isFalse();
    }

    @Test
    void blankAndNullFallBackToPrivate() {
        assertThat(TrustedProxies.parse(null).isTrusted("10.0.0.1")).isTrue();
        assertThat(TrustedProxies.parse("  ").isTrusted("10.0.0.1")).isTrue();
    }

    @Test
    void invalidSpecFailsFast() {
        assertThatThrownBy(() -> TrustedProxies.parse("banana"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("banana");
    }
}
