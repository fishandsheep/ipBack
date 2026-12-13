package com.ipback.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * RFC 7239 {@code Forwarded} 头解析器（零外部依赖）。
 *
 * <p>语法概要（RFC 7239 §4）：
 * <ul>
 *   <li>多个代理跳以逗号 {@code ,} 分隔（双引号内的逗号不切分）；</li>
 *   <li>单跳内多个参数以分号 {@code ;} 分隔（如 {@code for="[2001:db8::1]:443";proto=https;by=203.0.113.43}）；</li>
 *   <li>参数名大小写不敏感；值可为 token 或带反斜杠转义的 quoted-string；</li>
 *   <li>{@code for=unknown} 或 {@code for=_obfuscated} 为 RFC 7239 合法的匿名/未知节点标识。</li>
 * </ul>
 */
public final class ForwardedParser {

    /** RFC 7239 §6.3 混淆节点（obfnode）：下划线开头的字母/数字/点/下划线/短横线。 */
    private static final Pattern OBFUSCATED_NODE = Pattern.compile("^_[A-Za-z0-9._-]+$");

    private ForwardedParser() {
    }

    /** 单个 Forwarded 跳的解析结果。 */
    public record Element(String forValue, String proto, String by, String host, String raw, boolean malformed) {

        /** 是否为 RFC 7239 定义的 unknown 或 _obfuscated 节点。 */
        public boolean isObfuscatedOrUnknown() {
            if (forValue == null) {
                return false;
            }
            return "unknown".equalsIgnoreCase(forValue) || OBFUSCATED_NODE.matcher(forValue).matches();
        }
    }

    /** 解析合并后的 Forwarded 头值；空或全空白返回空列表。 */
    public static List<Element> parse(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return List.of();
        }
        List<String> rawElements = splitOutsideQuotes(headerValue, ',');
        List<Element> result = new ArrayList<>(rawElements.size());
        for (String rawElement : rawElements) {
            result.add(parseElement(rawElement));
        }
        return result;
    }

    private static Element parseElement(String rawElement) {
        String trimmed = rawElement.trim();
        if (trimmed.isEmpty()) {
            return new Element(null, null, null, null, "", true);
        }
        List<String> params = splitOutsideQuotes(trimmed, ';');
        String forVal = null;
        String proto = null;
        String by = null;
        String host = null;
        boolean malformed = false;

        for (String param : params) {
            String p = param.trim();
            if (p.isEmpty()) {
                continue;
            }
            int eq = p.indexOf('=');
            if (eq <= 0 || eq == p.length() - 1) {
                malformed = true;
                continue;
            }
            String key = p.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String valRaw = p.substring(eq + 1).trim();
            String val = unquote(valRaw);
            if (val == null) {
                malformed = true;
                continue;
            }
            switch (key) {
                case "for" -> {
                    if (forVal != null) {
                        malformed = true; // 同一跳重复出现 for=
                    } else {
                        forVal = val;
                    }
                }
                case "proto" -> proto = val.toLowerCase(Locale.ROOT);
                case "by" -> by = val;
                case "host" -> host = val;
                default -> {
                    // RFC 7239 允许扩展参数，忽略即可
                }
            }
        }
        if (forVal == null || forVal.isEmpty()) {
            malformed = true;
        }
        return new Element(forVal, proto, by, host, trimmed, malformed);
    }

    /** 在双引号之外按分隔符切分（支持 quoted-pair 反斜杠转义）。 */
    private static List<String> splitOutsideQuotes(String input, char delimiter) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        boolean inQuotes = false;
        boolean escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (inQuotes) {
                if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inQuotes = false;
                }
            } else {
                if (c == '"') {
                    inQuotes = true;
                } else if (c == delimiter) {
                    parts.add(input.substring(start, i));
                    start = i + 1;
                }
            }
        }
        parts.add(input.substring(start));
        return parts;
    }

    /** 去掉可选双引号并反转义 quoted-pair；引号未闭合或尾随垃圾返回 null。 */
    private static String unquote(String value) {
        if (value.isEmpty()) {
            return null;
        }
        if (value.charAt(0) != '"') {
            return value.indexOf('"') >= 0 ? null : value;
        }
        if (value.length() < 2 || value.charAt(value.length() - 1) != '"') {
            return null;
        }
        StringBuilder out = new StringBuilder(value.length() - 2);
        boolean escaped = false;
        for (int i = 1; i < value.length() - 1; i++) {
            char c = value.charAt(i);
            if (escaped) {
                out.append(c);
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                // 未转义的引号提前结束 → 后有尾随垃圾
                return null;
            } else {
                out.append(c);
            }
        }
        if (escaped) {
            return null;
        }
        return out.toString();
    }
}
