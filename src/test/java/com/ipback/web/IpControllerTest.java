package com.ipback.web;

import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.rate-limit-per-minute=1000",
        "app.name=app1",
        "app.trusted-proxies=private"   // MockMvc 的 RemoteAddr 恒为 127.0.0.1，按可信代理处理
})
@AutoConfigureMockMvc
class IpControllerTest {

    @Autowired
    private MockMvc mockMvc;

    // ---- /ip：纯文本 ----

    @Test
    void plainTextEndpointReturnsJustTheIp() throws Exception {
        mockMvc.perform(get("/ip").header("X-Forwarded-For", "6.6.6.6, 203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().string("203.0.113.7\n"))
                .andExpect(header().string("Content-Type", containsString("text/plain")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Permissions-Policy", containsString("camera=()")))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-RateLimit-Limit", "1000"))
                .andExpect(header().exists("X-RateLimit-Reset"));
    }

    @Test
    void directRequestWithoutHeadersReturnsRemoteAddr() throws Exception {
        mockMvc.perform(get("/ip"))
                .andExpect(content().string("127.0.0.1\n"));
    }

    // ---- /healthz ----

    @Test
    void healthzReturnsJsonAndPlainTextAndSkipsRateLimit() throws Exception {
        mockMvc.perform(get("/healthz"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.servedBy").value("app1"))
                .andExpect(header().doesNotExist("X-RateLimit-Limit"));

        mockMvc.perform(get("/healthz").header("Accept", "text/plain"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/plain"))
                .andExpect(content().string("ok\n"));
    }

    // ---- /：RFC 9110 内容协商 + ?format 覆盖 ----

    @Test
    void rootReturnsTextForCurl() throws Exception {
        mockMvc.perform(get("/").header("Accept", "*/*")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().string("203.0.113.7\n"))
                .andExpect(content().contentTypeCompatibleWith("text/plain"))
                .andExpect(header().string("Vary", containsString("Accept")));
    }

    @Test
    void rootReturnsJsonForJsonClientsAndRespectsQualityValues() throws Exception {
        mockMvc.perform(get("/").header("Accept", "application/json")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.ip").value("203.0.113.7"));

        // JSON 权重高于 HTML 时应返回 JSON（修复旧版 .contains("text/html") 缺陷）
        mockMvc.perform(get("/").header("Accept", "application/json, text/html;q=0.5")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.ip").value("203.0.113.7"));

        // 显式拒绝 HTML（q=0）时回退纯文本
        mockMvc.perform(get("/").header("Accept", "text/html;q=0, */*")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/plain"));
    }

    @Test
    void rootFormatQueryParamOverridesAccept() throws Exception {
        mockMvc.perform(get("/?format=json").header("Accept", "text/html")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.ip").value("203.0.113.7"));

        mockMvc.perform(get("/?format=text").header("Accept", "text/html")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/plain"))
                .andExpect(content().string("203.0.113.7\n"));
    }

    @Test
    void rootReturnsHtmlForBrowsersIncludingUppercaseAccept() throws Exception {
        mockMvc.perform(get("/")
                        .header("Accept", "TEXT/HTML,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/html"))
                .andExpect(content().string(containsString("<code class=\"ip\" id=\"client-ip\">203.0.113.7</code>")))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'none'")))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Vary", containsString("Accept-Language")));
    }

    // ---- /api/ip：JSON 完整取证报告 ----

    @Test
    void jsonReportHasFullChainAndEnrichedForensics() throws Exception {
        mockMvc.perform(get("/api/ip")
                        .header("X-Forwarded-For", "6.6.6.6, 203.0.113.7")
                        .header("X-Forwarded-Proto", "https")
                        .header("CF-Connecting-IP", "203.0.113.7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ip").value("203.0.113.7"))
                .andExpect(jsonPath("$.ipVersion").value(4))
                .andExpect(jsonPath("$.ipScope").value("documentation"))
                .andExpect(jsonPath("$.scheme").value("https"))
                .andExpect(jsonPath("$.sourceKind").value("XFF"))
                .andExpect(jsonPath("$.ipSource").value("X-Forwarded-For (via 1 trusted proxy)"))
                .andExpect(jsonPath("$.servedBy").value("app1"))
                .andExpect(jsonPath("$.remoteAddr").value("127.0.0.1"))
                .andExpect(jsonPath("$.clientSuppliedForwardedFor").value(true))
                .andExpect(jsonPath("$.ignoredEntries[0]").value("6.6.6.6"))
                .andExpect(jsonPath("$.hops.length()").value(2))
                .andExpect(jsonPath("$.hops[0].ip").value("127.0.0.1"))
                .andExpect(jsonPath("$.hops[1].ip").value("203.0.113.7"))
                .andExpect(jsonPath("$.hops[1].trusted").value(false))
                .andExpect(jsonPath("$.hops[1].via").value("X-Forwarded-For"))
                .andExpect(jsonPath("$.notes[0]").exists())
                .andExpect(jsonPath("$.trustedProxies").value("private"))
                .andExpect(jsonPath("$.headers.['X-Forwarded-For']").value("6.6.6.6, 203.0.113.7"))
                .andExpect(jsonPath("$.headers.['X-Real-IP']").value(""))
                .andExpect(jsonPath("$.headers.['CF-Connecting-IP']").value("203.0.113.7"));
    }

    @Test
    void rfc7239ForwardedWorksViaApiEndpoint() throws Exception {
        mockMvc.perform(get("/api/ip")
                        .header("Forwarded", "for=\"[2001:db8::1]:443\";proto=https"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ip").value("2001:db8::1"))
                .andExpect(jsonPath("$.ipVersion").value(6))
                .andExpect(jsonPath("$.scheme").value("https"))
                .andExpect(jsonPath("$.sourceKind").value("FORWARDED"))
                .andExpect(jsonPath("$.hops[1].via").value("Forwarded"));
    }

    @Test
    void realIpFallbackInJson() throws Exception {
        mockMvc.perform(get("/api/ip").header("X-Real-IP", "203.0.113.9"))
                .andExpect(jsonPath("$.ip").value("203.0.113.9"))
                .andExpect(jsonPath("$.sourceKind").value("XFF_REAL_IP"))
                .andExpect(jsonPath("$.ipSource").value(containsString("X-Real-IP")));
    }

    @Test
    void jsonNeverEchoesRawHtml() throws Exception {
        mockMvc.perform(get("/api/ip").header("X-Forwarded-For", "<script>alert(1)</script>"))
                .andExpect(jsonPath("$.headers.['X-Forwarded-For']").value("<script>alert(1)</script>"));
    }

    // ---- 语言协商（RFC 4647） ----

    @Test
    void htmlLanguageFollowsAcceptLanguageWithWeightsAndCase() throws Exception {
        mockMvc.perform(get("/")
                        .header("Accept", "text/html")
                        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(content().string(containsString("你的 IP")));
        mockMvc.perform(get("/")
                        .header("Accept", "text/html")
                        .header("Accept-Language", "en;q=0.5, ZH-CN;q=0.9")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(content().string(containsString("你的 IP")));
        mockMvc.perform(get("/")
                        .header("Accept", "text/html")
                        .header("Accept-Language", "en-US,en;q=0.9,zh-CN;q=0.5")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(content().string(containsString("Your IP")));
    }

    @Test
    void langParamOverridesAcceptLanguage() throws Exception {
        mockMvc.perform(get("/?lang=en")
                        .header("Accept", "text/html")
                        .header("Accept-Language", "zh-CN")
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(content().string(containsString("Your IP")))
                .andExpect(content().string(containsString("href=\"/?lang=zh\"")));
    }

    @Test
    void htmlEscapesHostileHeaders() throws Exception {
        mockMvc.perform(get("/")
                        .header("Accept", "text/html")
                        .header("X-Forwarded-For", "<script>alert(1)</script>, 203.0.113.7"))
                .andExpect(content().string(containsString("&lt;script&gt;")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    // ---- 静态资源 ----

    @Test
    void staticAssetsAreServed() throws Exception {
        mockMvc.perform(get("/assets/app.css"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/css"));
        mockMvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk());
    }

    // ---- 错误处理 ----

    @Test
    void notFoundReturnsPlainTextWithEndpointHint() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/nope"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("not found")))
                .andExpect(content().string(containsString("GET /healthz")));
    }

    @Test
    void notFoundUnderApiReturnsJson() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/api/nope"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.error").value("not found"));
    }

    @Test
    void methodNotAllowed() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 405)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/ip"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().string(containsString("method not allowed")));
    }

    // ---- HEAD 支持 ----

    @Test
    void headWorksOnIpAndHealthzEndpoints() throws Exception {
        mockMvc.perform(head("/ip").header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk());
        mockMvc.perform(head("/healthz"))
                .andExpect(status().isOk());
    }
}
