package com.douyinparse.app.util;

import java.util.ArrayList;
import java.util.List;

/** Cookie 脱敏工具：界面、诊断信息都只能拿脱敏结果。 */
public final class CookieMask {

    private static final int MAX_PAIRS = 4;
    private static final int MAX_LENGTH = 180;

    private CookieMask() {
    }

    /** 生成可展示的脱敏预览，保留字段名和少量首尾字符。 */
    public static String preview(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        List<String> pairs = new ArrayList<>();
        int total = 0;
        for (String part : raw.split(";")) {
            String item = part == null ? "" : part.trim();
            if (item.isEmpty()) {
                continue;
            }
            total++;
            if (pairs.size() >= MAX_PAIRS) {
                continue;
            }
            int eq = item.indexOf('=');
            if (eq <= 0) {
                pairs.add(maskValue(item));
            } else {
                String name = item.substring(0, eq).trim();
                String value = item.substring(eq + 1).trim();
                pairs.add(name + "=" + maskValue(value));
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < pairs.size(); i++) {
            if (i > 0) {
                out.append("; ");
            }
            out.append(pairs.get(i));
        }
        if (total > pairs.size()) {
            out.append("; …（共 ").append(total).append(" 项）");
        }
        if (out.length() > MAX_LENGTH) {
            return out.substring(0, MAX_LENGTH) + "…";
        }
        return out.toString();
    }

    /** 诊断信息使用：只保留字段名，值全部隐藏。 */
    public static String forDiagnostics(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "(空)";
        }
        StringBuilder out = new StringBuilder();
        for (String part : raw.split(";")) {
            String item = part == null ? "" : part.trim();
            if (item.isEmpty()) {
                continue;
            }
            int eq = item.indexOf('=');
            if (out.length() > 0) {
                out.append("; ");
            }
            if (eq > 0) {
                out.append(item, 0, eq).append("=****");
            } else {
                out.append("****");
            }
        }
        return out.length() == 0 ? "(空)" : out.toString();
    }

    private static String maskValue(String value) {
        if (value == null || value.isEmpty()) {
            return "****";
        }
        int length = value.length();
        if (length <= 8) {
            return "****";
        }
        int keep = length >= 16 ? 4 : 2;
        return value.substring(0, keep) + "****" + value.substring(length - keep);
    }
}