package com.douyinparse.app.kuaishou.security;

import java.util.regex.Pattern;

/**
 * 快手 Cookie 本地结构校验（不联网）。
 *
 * <p>快手网页接口（/rest/v/profile/get 等）依赖页面 JS 生成的 sig4 签名与风控环境，
 * 原生 HTTP 无法直接查询服务端登录态，因此这里只检查 Cookie 是否包含快手主站登录凭据
 * 字段且格式完整，不宣称服务端登录态有效。</p>
 */
public final class KuaishouCookieInspector {

    /** 快手主站登录凭据字段（按优先级匹配）。 */
    private static final String[] MAIN_TOKEN_NAMES = {
            "kuaishou.server.webday7_st",
            "kuaishou.server.web_st",
            "kuaishou.web.day7_st",
            "kuaishou.live.web_st",
            "web_st"
    };

    /** 创作者平台凭据：不等同于主站登录凭据。 */
    private static final String CREATOR_TOKEN_NAME = "kuaishou.web.cp.api_st";

    /** 登录凭据最小长度：真实 webday7_st 为 300+ 字符的 Base64 字符串。 */
    public static final int MIN_TOKEN_LENGTH = 32;

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9+/=_.\\-]+");
    private static final Pattern USER_ID_PATTERN = Pattern.compile("\\d{5,20}");

    private KuaishouCookieInspector() {
    }

    public static final class Result {
        public final boolean valid;
        public final String reason;
        public final String tokenField;

        private Result(boolean valid, String reason, String tokenField) {
            this.valid = valid;
            this.reason = reason == null ? "" : reason;
            this.tokenField = tokenField == null ? "" : tokenField;
        }
    }

    public static Result inspect(String cookie) {
        if (cookie == null || cookie.trim().isEmpty()) {
            return new Result(false, "Cookie 为空", "");
        }
        String mainTokenField = "";
        String mainTokenValue = "";
        String shortTokenField = "";
        String creatorToken = "";
        String userId = "";
        for (String part : cookie.split(";")) {
            String item = part == null ? "" : part.trim();
            int eq = item.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = item.substring(0, eq).trim();
            String value = item.substring(eq + 1).trim();
            if (name.isEmpty() || value.isEmpty()) {
                continue;
            }
            if ("userId".equals(name)) {
                userId = value;
            } else if (CREATOR_TOKEN_NAME.equals(name)) {
                creatorToken = value;
            } else if (isMainTokenName(name)) {
                if (value.length() >= MIN_TOKEN_LENGTH) {
                    if (mainTokenField.isEmpty()) {
                        mainTokenField = name;
                        mainTokenValue = value;
                    }
                } else if (shortTokenField.isEmpty()) {
                    shortTokenField = name;
                }
            }
        }
        if (mainTokenField.isEmpty()) {
            if (!shortTokenField.isEmpty()) {
                return new Result(false, "登录凭据不完整：" + shortTokenField + " 长度不足",
                        shortTokenField);
            }
            if (!creatorToken.isEmpty()) {
                return new Result(false,
                        "仅检测到快手创作者平台 Cookie，缺少主站登录凭据（如 kuaishou.server.webday7_st）",
                        "");
            }
            return new Result(false,
                    "Cookie 缺少快手登录凭据字段（如 kuaishou.server.webday7_st）", "");
        }
        if (!TOKEN_PATTERN.matcher(mainTokenValue).matches()) {
            return new Result(false, "登录凭据格式异常：" + mainTokenField, mainTokenField);
        }
        if (!userId.isEmpty() && !USER_ID_PATTERN.matcher(userId).matches()) {
            return new Result(false, "userId 字段格式异常", mainTokenField);
        }
        return new Result(true,
                "本地结构校验通过：已包含快手主站登录凭据（未联网核验登录态）", mainTokenField);
    }

    private static boolean isMainTokenName(String name) {
        for (String candidate : MAIN_TOKEN_NAMES) {
            if (candidate.equals(name)) {
                return true;
            }
        }
        return false;
    }
}