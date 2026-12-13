package com.ipback.core;

import inet.ipaddr.IPAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class InetTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "1.2.3.4", "0.0.0.0", "255.255.255.255", "192.168.1.49", "10.0.0.1",
            " 1.2.3.4 ", "::1", "2001:db8::1", "fe80::1", "fd00::dead:beef",
            "::ffff:203.0.113.7", "::FFFF:203.0.113.7", "::ffff:cb00:7107"
    })
    void validAddressesNormalize(String input) {
        assertThat(Inet.normalize(input)).isNotBlank();
    }

    @Test
    void ipv4MappedIpv6NormalizesToIpv4() {
        assertThat(Inet.normalize("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(Inet.normalize("::FFFF:203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(Inet.normalize("::ffff:cb00:7107")).isEqualTo("203.0.113.7");
    }

    @Test
    void trimsWhitespace() {
        assertThat(Inet.normalize("  1.2.3.4  ")).isEqualTo("1.2.3.4");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ", "abc", "example.com", "1.2.3.4.5", "256.1.1.1", "-1.2.3.4",
            "1.2.3.4:8080", "999.999.999.999", "01.2.3.4", "00.1.2.3", "1.2.3.4/24", "192.168.1",
            "1.2.3.4-1.2.3.5", "10.0.0.0/8", "10.*.0.1", "fe80::1%eth0", "1..2.3", ":", ":::",
            "cafe::babe::1", "::ffff:01.2.3.4", "::ffff:192.168.1", "_hidden"
    })
    void invalidAddressesReturnNull(String input) {
        assertThat(Inet.normalize(input)).isNull();
    }

    @Test
    void loopbackIpv6StaysIpv6() {
        assertThat(Inet.normalize("::1")).isEqualTo("::1");
    }

    @ParameterizedTest
    @CsvSource({
            "203.0.113.7, 203.0.113.7",
            "203.0.113.7:54321, 203.0.113.7",
            "203.0.113.7:1, 203.0.113.7",
            "203.0.113.7:65535, 203.0.113.7",
            "2001:db8::1, 2001:db8::1",
            "[2001:db8::1], 2001:db8::1",
            "[2001:db8::1]:443, 2001:db8::1",
            "[::ffff:203.0.113.7]:8443, 203.0.113.7"
    })
    void parseWithOptionalPortAcceptsValidForms(String input, String expected) {
        IPAddress addr = Inet.parseWithOptionalPort(input);
        assertThat(addr).isNotNull();
        assertThat(addr.toCompressedString()).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "203.0.113.7:notaport", "203.0.113.7:0", "203.0.113.7:65536", "203.0.113.7:999999",
            "203.0.113.7:080", "203.0.113.7:", "[2001:db8::1]garbage", "[2001:db8::1]:abc",
            "[2001:db8::1]:0", "[2001:db8::1]:70000", "[1.2.3.4]:80", "[1.2.3.4]", "[]", "[2001:db8::1"
    })
    void parseWithOptionalPortRejectsInvalidPortsAndGarbage(String input) {
        assertThat(Inet.parseWithOptionalPort(input)).isNull();
    }

    @Test
    void versionDetection() {
        assertThat(Inet.version(Inet.parse("203.0.113.7"))).isEqualTo(4);
        assertThat(Inet.version(Inet.parse("::ffff:203.0.113.7"))).isEqualTo(4);
        assertThat(Inet.version(Inet.parse("2001:db8::1"))).isEqualTo(6);
        assertThat(Inet.version(null)).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "8.8.8.8, public",
            "1.1.1.1, public",
            "2606:4700::1111, public",
            "10.0.0.1, private",
            "172.21.0.100, private",
            "192.168.1.49, private",
            "fc00::1, private",
            "fd12:3456::1, private",
            "127.0.0.1, loopback",
            "::1, loopback",
            "169.254.10.20, link-local",
            "fe80::1, link-local",
            "100.64.0.1, cgnat",
            "100.127.255.254, cgnat",
            "192.0.2.1, documentation",
            "198.51.100.8, documentation",
            "203.0.113.7, documentation",
            "2001:db8::1, documentation",
            "3fff::1, documentation",
            "224.0.0.1, multicast",
            "ff02::1, multicast",
            "0.0.0.0, reserved",
            "198.18.0.1, reserved",
            "240.0.0.1, reserved",
            "::, reserved"
    })
    void scopeClassification(String ip, String expectedScope) {
        assertThat(Inet.scope(Inet.parse(ip))).isEqualTo(expectedScope);
    }

    @Test
    void nullAddressHasUnknownScope() {
        assertThat(Inet.scope(null)).isEqualTo("unknown");
    }
}
