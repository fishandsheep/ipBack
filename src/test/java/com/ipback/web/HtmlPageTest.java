package com.ipback.web;

import com.ipback.core.ChainResult;
import com.ipback.core.Hop;
import com.ipback.core.SourceKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HtmlPageTest {

    private final HtmlPage page = new HtmlPage();

    private ChainResult chain(String clientIp, boolean spoofed) {
        return new ChainResult(
                SourceKind.XFF,
                clientIp,
                4,
                "documentation",
                "https",
                List.of(new Hop("172.18.0.5", true, "RemoteAddr"),
                        new Hop(clientIp, false, "X-Forwarded-For")),
                spoofed,
                spoofed ? List.of("6.6.6.6") : List.of(),
                List.of("note-1"));
    }

    @Test
    void rendersChinesePage() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private",
                Map.of("X-Forwarded-For", "203.0.113.7"), "zh");
        assertThat(html).contains("你的 IP");
        assertThat(html).contains("203.0.113.7");
        assertThat(html).contains("IPv4");
        assertThat(html).contains("HTTPS");
        assertThat(html).contains("app1");
        assertThat(html).contains("请求链路");
        assertThat(html).contains("note-1");
        assertThat(html).doesNotContain("{{");
        assertThat(html).doesNotContain("class=\"warning\"");
    }

    @Test
    void rendersEnglishPage() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private",
                Map.of("X-Forwarded-For", "203.0.113.7"), "en");
        assertThat(html).contains("Your IP");
        assertThat(html).contains("Request chain");
        assertThat(html).contains("CLI quick commands");
        assertThat(html).doesNotContain("{{");
    }

    @Test
    void spoofWarningAndIgnoredRowShownWhenFlagged() {
        String html = page.render(chain("203.0.113.7", true), "app1", "private", Map.of(), "zh");
        assertThat(html).contains("class=\"warning\"");
        assertThat(html).contains("class=\"ignored\"");
        assertThat(html).contains("class=\"struck\">6.6.6.6</code>");
    }

    @Test
    void marksClientRowIncludingAllTrustedChains() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private", Map.of(), "en");
        assertThat(html).contains("class=\"client\"");
        assertThat(html).contains("← you");

        // 全可信链路（XFF_ALL_TRUSTED）最后一跳同样应标出 ← you
        ChainResult allTrusted = new ChainResult(
                SourceKind.XFF_ALL_TRUSTED, "192.168.1.50", 4, "private", "http",
                List.of(new Hop("172.18.0.5", true, "RemoteAddr"),
                        new Hop("192.168.1.50", true, "X-Forwarded-For")),
                false, List.of(), List.of());
        String htmlAllTrusted = page.render(allTrusted, "app1", "private", Map.of(), "en");
        assertThat(htmlAllTrusted).contains("class=\"client\"");
        assertThat(htmlAllTrusted).contains("← you");
    }

    @Test
    void escapesHostileHeaderValues() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private",
                Map.of("X-Forwarded-For", "<script>alert(1)</script>"), "en");
        assertThat(html).doesNotContain("<script>");
        assertThat(html).contains("&lt;script&gt;");
    }

    @Test
    void singlePassRenderingPreventsTemplateInjectionFromHeadersAndNotes() {
        // 攻击者在请求头/诊断文本里注入模板占位符 —— 单遍替换绝不能二次展开！
        ChainResult injected = new ChainResult(
                SourceKind.XFF_TRUNCATED, "172.18.0.5", 4, "private", "http",
                List.of(new Hop("172.18.0.5", true, "RemoteAddr")),
                true, List.of("{{HEADER_ROWS}}"),
                List.of("unparseable entry: {{HEADER_ROWS}} {{TRUSTED_PROXIES}} {{SERVED_BY}}"));
        String html = page.render(injected, "SECRET_APP", "10.99.99.99",
                Map.of("X-Forwarded-For", "{{TRUSTED_PROXIES}}"), "en");

        // 占位符作为字面量安全保留，未被替换成 HTML 或服务器配置
        assertThat(html).contains("<li>unparseable entry: {{HEADER_ROWS}} {{TRUSTED_PROXIES}} {{SERVED_BY}}</li>");
        assertThat(html).contains("<code>{{TRUSTED_PROXIES}}</code>");
        assertThat(html).doesNotContain("<li>unparseable entry: <dt>");
    }

    @Test
    void invalidLangFallsBackToChinese() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private",
                Map.of(), "klingon");
        assertThat(html).contains("你的 IP");
    }

    @Test
    void escapeCoversQuotesAndControls() {
        assertThat(HtmlPage.escape("<a href=\"x\" y='1'>&\r\n"))
                .isEqualTo("&lt;a href=&quot;x&quot; y=&#39;1&#39;&gt;&amp;  ");
        assertThat(HtmlPage.escape(null)).isEmpty();
        assertThat(HtmlPage.escape("\t")).isEqualTo(" ");
    }
}
