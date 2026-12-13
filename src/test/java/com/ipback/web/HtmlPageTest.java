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
        return new ChainResult(SourceKind.XFF, clientIp,
                List.of(new Hop("172.18.0.5", true, "RemoteAddr"),
                        new Hop(clientIp, false, "X-Forwarded-For")),
                spoofed, List.of("note-1"));
    }

    @Test
    void rendersChinesePage() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private",
                Map.of("X-Forwarded-For", "203.0.113.7"), "zh");
        assertThat(html).contains("你的 IP");
        assertThat(html).contains("203.0.113.7");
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
        assertThat(html).doesNotContain("{{");
    }

    @Test
    void spoofWarningShownWhenFlagged() {
        String html = page.render(chain("203.0.113.7", true), "app1", "private", Map.of(), "zh");
        assertThat(html).contains("class=\"warning\"");
    }

    @Test
    void marksClientRow() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private", Map.of(), "en");
        assertThat(html).contains("class=\"client\"");
        assertThat(html).contains("← you");
    }

    @Test
    void escapesHostileHeaderValues() {
        String html = page.render(chain("203.0.113.7", false), "app1", "private",
                Map.of("X-Forwarded-For", "<script>alert(1)</script>"), "en");
        assertThat(html).doesNotContain("<script>");
        assertThat(html).contains("&lt;script&gt;");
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
