package com.ipback.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ForwardedParserTest {

    @Test
    void parsesSingleIpv4AndParams() {
        List<ForwardedParser.Element> elements = ForwardedParser.parse(
                "for=192.0.2.43;proto=https;by=203.0.113.60;host=example.com");
        assertThat(elements).hasSize(1);
        ForwardedParser.Element e = elements.get(0);
        assertThat(e.malformed()).isFalse();
        assertThat(e.forValue()).isEqualTo("192.0.2.43");
        assertThat(e.proto()).isEqualTo("https");
        assertThat(e.by()).isEqualTo("203.0.113.60");
        assertThat(e.host()).isEqualTo("example.com");
    }

    @Test
    void parsesQuotedIpv6WithPortAndCaseInsensitiveKeys() {
        List<ForwardedParser.Element> elements = ForwardedParser.parse(
                "FOR=\"[2001:db8:cafe::17]:4711\";PROTO=HTTPS");
        assertThat(elements).hasSize(1);
        assertThat(elements.get(0).malformed()).isFalse();
        assertThat(elements.get(0).forValue()).isEqualTo("[2001:db8:cafe::17]:4711");
        assertThat(elements.get(0).proto()).isEqualTo("https");
    }

    @Test
    void parsesMultipleHopsAndIgnoresCommasInsideQuotes() {
        List<ForwardedParser.Element> elements = ForwardedParser.parse(
                "for=192.0.2.43;host=\"a,b;c\", for=172.18.0.9;proto=http");
        assertThat(elements).hasSize(2);
        assertThat(elements.get(0).forValue()).isEqualTo("192.0.2.43");
        assertThat(elements.get(0).host()).isEqualTo("a,b;c");
        assertThat(elements.get(1).forValue()).isEqualTo("172.18.0.9");
        assertThat(elements.get(1).proto()).isEqualTo("http");
    }

    @Test
    void recognizesUnknownAndObfuscatedNodes() {
        List<ForwardedParser.Element> elements = ForwardedParser.parse("for=unknown, for=_gazonk");
        assertThat(elements).hasSize(2);
        assertThat(elements.get(0).isObfuscatedOrUnknown()).isTrue();
        assertThat(elements.get(1).isObfuscatedOrUnknown()).isTrue();
    }

    @Test
    void marksMalformedElements() {
        assertThat(ForwardedParser.parse("for=\"unclosed").get(0).malformed()).isTrue();
        assertThat(ForwardedParser.parse("proto=https").get(0).malformed()).isTrue();
        assertThat(ForwardedParser.parse("for=1.2.3.4;for=5.6.7.8").get(0).malformed()).isTrue();
        assertThat(ForwardedParser.parse("for=1.2.3.4, , for=5.6.7.8").get(1).malformed()).isTrue();
    }

    @Test
    void blankReturnsEmpty() {
        assertThat(ForwardedParser.parse(null)).isEmpty();
        assertThat(ForwardedParser.parse("   ")).isEmpty();
    }
}
