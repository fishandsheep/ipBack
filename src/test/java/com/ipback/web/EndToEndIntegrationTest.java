package com.ipback.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 Tomcat 端到端：错误分发（ERROR dispatch）、真实 socket 的 RemoteAddr、
 * 过滤器链注册、/healthz 与 RFC 7239 Forwarded —— 这些是 MockMvc 无法如实覆盖的行为。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.rate-limit-per-minute=1000", "app.name=integ",
                "app.trusted-proxies=private"})
class EndToEndIntegrationTest {

    @Autowired
    private TestRestTemplate rest;

    @Test
    void healthzOverRealSocketSkipsRateLimit() {
        ResponseEntity<String> response = rest.getForEntity("/healthz", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"ok\"").contains("\"servedBy\":\"integ\"");
        assertThat(response.getHeaders().getFirst("X-RateLimit-Limit")).isNull();
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void plainTextOverRealSocket() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Real-IP", "203.0.113.9");
        ResponseEntity<String> response = rest.exchange("/ip", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("203.0.113.9\n");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Permissions-Policy")).contains("camera=()");
        assertThat(response.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("1000");
        assertThat(response.getHeaders().getFirst("X-RateLimit-Reset")).isNotBlank();
    }

    @Test
    void rfc7239ForwardedOverRealSocket() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Forwarded", "for=6.6.6.6, for=\"[2001:db8::1]:4711\";proto=https");
        ResponseEntity<String> response = rest.exchange("/api/ip", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody())
                .contains("\"ip\":\"2001:db8::1\"")
                .contains("\"ipVersion\":6")
                .contains("\"scheme\":\"https\"")
                .contains("\"sourceKind\":\"FORWARDED\"")
                .contains("\"clientSuppliedForwardedFor\":true")
                .contains("\"ignoredEntries\":[\"6.6.6.6\"]");
    }

    @Test
    void htmlPageOverRealSocket() {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.TEXT_HTML));
        ResponseEntity<String> response = rest.exchange("/", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.TEXT_HTML)).isTrue();
        assertThat(response.getBody()).contains("<code class=\"ip\"");
        assertThat(response.getBody()).doesNotContain("{{");
        assertThat(response.getHeaders().getFirst("Content-Security-Policy")).contains("default-src 'none'");
    }

    @Test
    void notFoundDispatchesToCustomErrorPage() {
        ResponseEntity<String> response = rest.getForEntity("/nope", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody()).contains("not found").contains("GET /ip").contains("GET /healthz");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void notFoundUnderApiReturnsJsonError() {
        ResponseEntity<String> response = rest.getForEntity("/api/nope", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getBody()).contains("\"error\":\"not found\"");
    }

    @Test
    void methodNotAllowedOverRealSocket() {
        ResponseEntity<String> response = rest.exchange("/ip", HttpMethod.POST,
                HttpEntity.EMPTY, String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(405);
        assertThat(response.getBody()).contains("method not allowed");
    }
}
