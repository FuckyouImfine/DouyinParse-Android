package com.douyinparse.app.kuaishou.parser;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 HTML 中定位页面状态标记并扫描一个平衡的 JSON 对象。
 * 仅做字符串与括号扫描，不执行 JavaScript、不使用 eval、不加载 YAML。
 */
public final class KuaishouJsonScanner {

    public static final int MAX_STATE_CHARS = 4 * 1024 * 1024;

    private KuaishouJsonScanner() {
    }

    /**
     * 找到 marker（例如 {@code window.__APOLLO_STATE__\\s*=}）后提取紧随其后的 JSON 对象。
     * 未找到 marker 返回 null；marker 存在但对象缺失/不平衡/过大时抛出解析错误。
     */
    public static String findMarkerObject(String html, Pattern marker, String markerLabel)
            throws KuaishouException {
        if (html == null || html.isEmpty() || marker == null) {
            return null;
        }
        Matcher matcher = marker.matcher(html);
        if (!matcher.find()) {
            return null;
        }
        int cursor = matcher.end();
        int length = html.length();
        while (cursor < length && Character.isWhitespace(html.charAt(cursor))) {
            cursor++;
        }
        if (cursor >= length || html.charAt(cursor) != '{') {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR",
                    "快手页面状态对象缺失: " + markerLabel);
        }
        return scanObject(html, cursor);
    }

    public static String scanObject(String html, int start) throws KuaishouException {
        if (html == null || start < 0 || start >= html.length() || html.charAt(start) != '{') {
            throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手页面状态对象无法解析");
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        int scanned = 0;
        int limit = Math.min(html.length(), start + MAX_STATE_CHARS);
        for (int i = start; i < limit; i++) {
            char c = html.charAt(i);
            scanned++;
            if (scanned > MAX_STATE_CHARS) {
                break;
            }
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return html.substring(start, i + 1);
                }
                if (depth < 0) {
                    break;
                }
            }
        }
        throw new KuaishouException("KUAISHOU_HTML_PARSE_ERROR", "快手页面状态对象过大或无法解析");
    }
}