package com.ipback.web;

import com.ipback.core.ChainResult;
import com.ipback.core.Hop;
import com.ipback.core.Inet;
import com.ipback.core.SourceKind;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 服务端渲染首页（模板在 classpath:templates/home.html）。
 *
 * <p>零模板引擎依赖，采用<b>单遍正则占位符替换</b>（彻底杜绝多遍 {@code String.replace}
 * 导致的二次模板注入），所有动态插值（含请求头与诊断文本）均经严格 {@link #escape} 转义。</p>
 */
@Component
public final class HtmlPage {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Z0-9_]+)\\}\\}");

    private static final Map<String, Map<String, String>> STRINGS = Map.of(
            "zh", Map.ofEntries(
                    Map.entry("title", "我的 IP 是什么？— ipback"),
                    Map.entry("description", "自托管 IP 查询：返回客户端真实 IP 与完整代理链路取证"),
                    Map.entry("h1", "你的 IP"),
                    Map.entry("copy", "复制"),
                    Map.entry("copied", "已复制"),
                    Map.entry("copy_json", "JSON 报告"),
                    Map.entry("source_label", "判定依据"),
                    Map.entry("spoof", "⚠ 转发头含客户端自报条目，已被信任模型拦截并忽略 —— 伪造无效"),
                    Map.entry("chain_title", "请求链路（从服务向外）"),
                    Map.entry("trust_th", "信任状态"),
                    Map.entry("via_th", "来源"),
                    Map.entry("you", "← 你"),
                    Map.entry("trusted", "可信"),
                    Map.entry("untrusted", "不可信"),
                    Map.entry("ignored", "已忽略"),
                    Map.entry("spoof_tag", "未背书 / 伪造"),
                    Map.entry("cli_title", "命令行快速调用"),
                    Map.entry("cli_plain", "纯文本 IP"),
                    Map.entry("cli_json", "完整取证 JSON"),
                    Map.entry("cli_spoof", "验证防伪造"),
                    Map.entry("raw_label", "原始请求头"),
                    Map.entry("served_by_label", "服务实例"),
                    Map.entry("trusted_label", "信任代理"),
                    Map.entry("tagline", "自托管 · 无追踪 · 无状态"),
                    Map.entry("lang_toggle_label", "English"),
                    Map.entry("lang_toggle_title", "切换语言"),
                    Map.entry("verdict_direct", "直连"),
                    Map.entry("verdict_chain", "可信代理链"),
                    Map.entry("verdict_spoof", "已拦截伪造"),
                    Map.entry("verdict_truncated", "链路截断"),
                    Map.entry("scope_public", "公网"),
                    Map.entry("scope_private", "私网"),
                    Map.entry("scope_loopback", "回环"),
                    Map.entry("scope_link-local", "链路本地"),
                    Map.entry("scope_cgnat", "CGNAT"),
                    Map.entry("scope_documentation", "文档测试网"),
                    Map.entry("scope_multicast", "多播"),
                    Map.entry("scope_reserved", "保留段"),
                    Map.entry("scope_unknown", "未知")),
            "en", Map.ofEntries(
                    Map.entry("title", "What is my IP? — ipback"),
                    Map.entry("description", "Self-hosted IP lookup: your real client IP plus full proxy-chain forensics"),
                    Map.entry("h1", "Your IP"),
                    Map.entry("copy", "Copy"),
                    Map.entry("copied", "Copied"),
                    Map.entry("copy_json", "JSON report"),
                    Map.entry("source_label", "Determined via"),
                    Map.entry("spoof", "⚠ Forwarding header contained client-injected entries — ignored, spoofing is ineffective"),
                    Map.entry("chain_title", "Request chain (inside → out)"),
                    Map.entry("trust_th", "Trust"),
                    Map.entry("via_th", "Source"),
                    Map.entry("you", "← you"),
                    Map.entry("trusted", "trusted"),
                    Map.entry("untrusted", "untrusted"),
                    Map.entry("ignored", "ignored"),
                    Map.entry("spoof_tag", "unverified / spoofed"),
                    Map.entry("cli_title", "CLI quick commands"),
                    Map.entry("cli_plain", "Plain IP"),
                    Map.entry("cli_json", "JSON forensics"),
                    Map.entry("cli_spoof", "Test XFF spoof"),
                    Map.entry("raw_label", "Raw request headers"),
                    Map.entry("served_by_label", "Served by"),
                    Map.entry("trusted_label", "Trusted proxies"),
                    Map.entry("tagline", "self-hosted · no tracking · stateless"),
                    Map.entry("lang_toggle_label", "中文"),
                    Map.entry("lang_toggle_title", "switch language"),
                    Map.entry("verdict_direct", "Direct"),
                    Map.entry("verdict_chain", "Trusted chain"),
                    Map.entry("verdict_spoof", "Spoof blocked"),
                    Map.entry("verdict_truncated", "Chain truncated"),
                    Map.entry("scope_public", "Public"),
                    Map.entry("scope_private", "Private"),
                    Map.entry("scope_loopback", "Loopback"),
                    Map.entry("scope_link-local", "Link-local"),
                    Map.entry("scope_cgnat", "CGNAT"),
                    Map.entry("scope_documentation", "Documentation"),
                    Map.entry("scope_multicast", "Multicast"),
                    Map.entry("scope_reserved", "Reserved"),
                    Map.entry("scope_unknown", "Unknown")));

    private final String template;

    public HtmlPage() {
        try {
            template = StreamUtils.copyToString(
                    new ClassPathResource("templates/home.html").getInputStream(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取首页模板", e);
        }
    }

    /** @param lang "zh" 或 "en"（非法值按 zh 处理） */
    public String render(ChainResult chain, String servedBy, String trustedProxies,
                         Map<String, String> headers, String lang) {
        String l = STRINGS.containsKey(lang) ? lang : "zh";
        Map<String, String> s = STRINGS.get(l);
        String other = l.equals("zh") ? "en" : "zh";

        String hopRows = hopRows(chain, s);
        String headerRows = headers.entrySet().stream()
                .map(e -> {
                    String val = e.getValue();
                    String renderedVal = (val == null || val.isEmpty())
                            ? "<span class=\"empty\">—</span>"
                            : "<code>" + escape(val) + "</code>";
                    return "<dt>" + escape(e.getKey()) + "</dt><dd>" + renderedVal + "</dd>";
                })
                .collect(Collectors.joining("\n"));

        String notes = chain.notes().isEmpty() ? ""
                : "<ul class=\"notes\">" + chain.notes().stream()
                        .map(n -> "<li>" + escape(n) + "</li>")
                        .collect(Collectors.joining()) + "</ul>";

        String spoof = chain.clientSuppliedForwardedFor()
                ? "<p class=\"warning\" role=\"alert\">" + s.get("spoof") + "</p>" : "";

        Map<String, String> tokens = new HashMap<>(32);
        tokens.put("LANG", l);
        tokens.put("TITLE", escape(s.get("title")));
        tokens.put("DESCRIPTION", escape(s.get("description")));
        tokens.put("LANG_TOGGLE_URL", "/?lang=" + other);
        tokens.put("LANG_TOGGLE_LABEL", s.get("lang_toggle_label"));
        tokens.put("LANG_TOGGLE_TITLE", escape(s.get("lang_toggle_title")));
        tokens.put("H1", s.get("h1"));
        tokens.put("IP", escape(chain.clientIp()));
        tokens.put("COPY_LABEL", s.get("copy"));
        tokens.put("COPIED_LABEL", escape(s.get("copied")));
        tokens.put("COPY_JSON_LABEL", s.get("copy_json"));
        tokens.put("META_PILLS", metaPills(chain, s));
        tokens.put("SOURCE_LABEL", s.get("source_label"));
        tokens.put("SOURCE", escape(chain.describe()));
        tokens.put("SPOOF_BANNER", spoof);
        tokens.put("CHAIN_TITLE", s.get("chain_title"));
        tokens.put("TRUST_TH", s.get("trust_th"));
        tokens.put("VIA_TH", s.get("via_th"));
        tokens.put("HOP_ROWS", hopRows);
        tokens.put("NOTES_BLOCK", notes);
        tokens.put("CLI_TITLE", s.get("cli_title"));
        tokens.put("CLI_PLAIN", s.get("cli_plain"));
        tokens.put("CLI_JSON", s.get("cli_json"));
        tokens.put("CLI_SPOOF", s.get("cli_spoof"));
        tokens.put("RAW_LABEL", s.get("raw_label"));
        tokens.put("HEADER_ROWS", headerRows);
        tokens.put("SERVED_BY_LABEL", s.get("served_by_label"));
        tokens.put("SERVED_BY", escape(servedBy));
        tokens.put("TRUSTED_LABEL", s.get("trusted_label"));
        tokens.put("TRUSTED_PROXIES", escape(trustedProxies));
        tokens.put("LANG_TOGGLE_TARGET", other);
        tokens.put("LANG_TOGGLE_TARGET_LABEL", s.get("lang_toggle_label"));
        tokens.put("TAGLINE", s.get("tagline"));

        return renderSinglePass(template, tokens);
    }

    /** 单遍替换：每个模板占位符仅展开一次，用户数据中的 {{...}} 绝不会被二次解释。 */
    private static String renderSinglePass(String tpl, Map<String, String> tokens) {
        Matcher m = PLACEHOLDER.matcher(tpl);
        StringBuilder out = new StringBuilder(tpl.length() + 512);
        while (m.find()) {
            String key = m.group(1);
            String replacement = tokens.getOrDefault(key, "");
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String metaPills(ChainResult chain, Map<String, String> s) {
        StringBuilder pills = new StringBuilder();
        if (chain.ipVersion() != null) {
            pills.append("<span class=\"pill\">IPv").append(chain.ipVersion()).append("</span>");
        }
        String scopeKey = "scope_" + (chain.ipScope() != null ? chain.ipScope() : "unknown");
        String scopeLabel = s.getOrDefault(scopeKey, escape(chain.ipScope()));
        String scopeClass = "public".equals(chain.ipScope()) ? "pill good" : "pill";
        pills.append("<span class=\"").append(scopeClass).append("\">").append(scopeLabel).append("</span>");

        String scheme = "https".equalsIgnoreCase(chain.scheme()) ? "HTTPS" : "HTTP";
        String schemeClass = "HTTPS".equals(scheme) ? "pill good" : "pill";
        pills.append("<span class=\"").append(schemeClass).append("\">").append(scheme).append("</span>");

        pills.append(verdictPill(chain, s));
        return pills.toString();
    }

    private static String verdictPill(ChainResult chain, Map<String, String> s) {
        if (chain.kind() == SourceKind.XFF_TRUNCATED || chain.kind() == SourceKind.FORWARDED_TRUNCATED) {
            return "<span class=\"pill warn\">" + s.get("verdict_truncated") + "</span>";
        }
        if (chain.clientSuppliedForwardedFor()) {
            return "<span class=\"pill warn\">" + s.get("verdict_spoof") + "</span>";
        }
        if (chain.kind() == SourceKind.REMOTE_ADDR) {
            return "<span class=\"pill\">" + s.get("verdict_direct") + "</span>";
        }
        return "<span class=\"pill accent\">" + s.get("verdict_chain") + "</span>";
    }

    /** 逐跳渲染链路表（编号从 1 起，1 = 离服务最近的一跳；末尾附被拦截的客户端自报跳）。 */
    private String hopRows(ChainResult chain, Map<String, String> s) {
        List<Hop> hops = chain.hops();
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < hops.size(); i++) {
            boolean isClient = (i == hops.size() - 1) && hops.get(i).ip().equals(chain.clientIp());
            rows.append(hopRow(i + 1, hops.get(i), isClient, s));
            rows.append('\n');
        }
        for (String ignored : chain.ignoredEntries()) {
            rows.append(ignoredRow(ignored, s));
            rows.append('\n');
        }
        if (!rows.isEmpty() && rows.charAt(rows.length() - 1) == '\n') {
            rows.setLength(rows.length() - 1);
        }
        return rows.toString();
    }

    private String hopRow(int number, Hop hop, boolean isClient, Map<String, String> s) {
        String badge = hop.trusted()
                ? "<span class=\"badge trusted\">" + s.get("trusted") + "</span>"
                : "<span class=\"badge untrusted\">" + s.get("untrusted") + "</span>";
        String hopScope = Inet.scope(Inet.parse(hop.ip()));
        String scopeTag = !"unknown".equals(hopScope)
                ? " <span class=\"hop-scope\">" + escape(hopScope) + "</span>" : "";
        return "<tr" + (isClient ? " class=\"client\"" : "") + ">"
                + "<td class=\"num\">" + number + "</td>"
                + "<td><code>" + escape(hop.ip()) + "</code>" + scopeTag + "</td>"
                + "<td>" + badge + "</td>"
                + "<td>" + escape(hop.via()) + "</td>"
                + "<td>" + (isClient ? "<span class=\"you\">" + s.get("you") + "</span>" : "") + "</td>"
                + "</tr>";
    }

    private String ignoredRow(String rawEntry, Map<String, String> s) {
        return "<tr class=\"ignored\">"
                + "<td class=\"num\">×</td>"
                + "<td><code class=\"struck\">" + escape(rawEntry) + "</code></td>"
                + "<td><span class=\"badge ignored\">" + s.get("ignored") + "</span></td>"
                + "<td class=\"muted-cell\">" + s.get("spoof_tag") + "</td>"
                + "<td></td>"
                + "</tr>";
    }

    /** HTML 文本转义（含引号与控制字符，模板中插值一律先过这里）。 */
    static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                case '\r', '\n' -> out.append(' ');
                default -> {
                    if (c < 0x20) {
                        out.append(' ');
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
