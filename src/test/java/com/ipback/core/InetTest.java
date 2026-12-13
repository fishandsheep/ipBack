package com.ipback.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class InetTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "1.2.3.4", "0.0.0.0", "255.255.255.255", "192.168.1.49", "10.0.0.1",
            " 1.2.3.4 ", "::1", "2001:db8::1", "fe80::1", "fd00::dead:beef",
            "::ffff:203.0.113.7", "::FFFF:203.0.113.7"
    })
    void validAddressesNormalize(String input) {
        assertThat(Inet.normalize(input)).isNotBlank();
    }

    @Test
    void ipv4MappedIpv6NormalizesToIpv4() {
        assertThat(Inet.normalize("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(Inet.normalize("::FFFF:203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    void trimsWhitespace() {
        assertThat(Inet.normalize("  1.2.3.4  ")).isEqualTo("1.2.3.4");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "abc", "example.com", "1.2.3.4.5", "256.1.1.1", "-1.2.3.4",
            "1.2.3.4:8080", "999.999.999.999", "01.2.3.4", "00.1.2.3", "1.2.3.4/24", "192.168.1",
            "1.2.3.4-1.2.3.5", "10.0.0.0/8", "fe80::1%eth0", "1..2.3", ":", ":::", "cafe::babe::1"})
    void invalidAddressesReturnNull(String input) {
        assertThat(Inet.normalize(input)).isNull();
    }

    @Test
    void loopbackIpv6StaysIpv6() {
        assertThat(Inet.normalize("::1")).isEqualTo("::1");
    }
}
