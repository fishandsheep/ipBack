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
 * 过滤器链注册 —— 这些是 MockMvc 无法如实覆盖的行为。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.rate-limit-per-minute=1000", "app.name=integ",
                "app.trusted-proxies=private"})   // TestRestTemplate 走 127.0.0.1，按可信代理处理
class EndToEndIntegrationTest {

    @Autowired
    private TestRestTemplate rest;

    @Test
    void plainTextOverRealSocket() {
        // 本机直连：RemoteAddr = 127.0.0.1（可信），无 XFF → X-Real-IP 兜底生效
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Real-IP", "203.0.113.9");
        ResponseEntity<String> response = rest.exchange("/ip", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("203.0.113.9\n");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        // 限流过滤器在真实链路里生效
        assertThat(response.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("1000");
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
        assertThat(response.getBody()).doesNotContain("{{"); // 占位符全部替换
        assertThat(response.getHeaders().getFirst("Content-Security-Policy")).contains("default-src 'none'");
    }

    @Test
    void notFoundDispatchesToCustomErrorPage() {
        ResponseEntity<String> response = rest.getForEntity("/nope", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody()).contains("not found").contains("GET /ip");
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
