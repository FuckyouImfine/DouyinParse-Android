package com.douyinparse.app.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 抖音 Web API 客户端（移植自 douyin_video_parser.py）。
 * 直接调用 Web 接口并自行生成 a_bogus / X-Bogus 签名，无需浏览器自动化。
 */
public class DouyinApi {

    public static final String UA = UnifiedUserAgent.VALUE;

    private static final String DETAIL_API = "https://www.douyin.com/aweme/v1/web/aweme/detail/";
    private static final String POST_API = "https://www.douyin.com/aweme/v1/web/aweme/post/";
    private static final String SELF_API = "https://www.douyin.com/aweme/v1/web/user/profile/self/";

    private static final Pattern[] TEXT_URL_PATTERNS = {
            Pattern.compile("https?://\\S+"),
            Pattern.compile("v\\.douyin\\.com/\\S+"),
            Pattern.compile("douyin\\.com/video/\\d+"),
            Pattern.compile("douyin\\.com/aweme/detail/\\d+")
    };

    private static final Pattern[] ID_PATTERNS = {
            Pattern.compile("/video/(\\d+)"),
            Pattern.compile("/aweme/detail/(\\d+)"),
            Pattern.compile("/note/(\\d+)"),
            Pattern.compile("video_id=(\\d+)"),
            Pattern.compile("aweme_id=(\\d+)"),
            Pattern.compile("note_id=(\\d+)")
    };

    private static final Pattern[] HTML_ID_PATTERNS = {
            Pattern.compile("\"aweme_id\":\"(\\d+)\""),
            Pattern.compile("\"itemId\":\"(\\d+)\""),
            Pattern.compile("\"video_id\":\"(\\d+)\""),
            Pattern.compile("\"note_id\":\"(\\d+)\""),
            Pattern.compile("/video/(\\d+)"),
            Pattern.compile("/aweme/detail/(\\d+)"),
            Pattern.compile("/note/(\\d+)"),
            Pattern.compile("aweme_id=(\\d+)"),
            Pattern.compile("video_id=(\\d+)"),
            Pattern.compile("note_id=(\\d+)")
    };

    private static final Pattern[] SEC_UID_PATTERNS = {
            Pattern.compile("/user/([^/?\\s]+)"),
            Pattern.compile("sec_uid=([^&\\s]+)"),
            Pattern.compile("user/([^/?\\s]+)")
    };

    private final OkHttpClient http;
    private final Abogus abogus = new Abogus();
    private final Xbogus xbogus = new Xbogus(UA);
    private volatile String cookie = "";
    /** 最近一次失败原因，供界面提示 */
    public String lastDiagnostic = "";
    /** 最近一次请求的 HTTP 状态码与 Retry-After，供解析缓存/退避策略分类，不改变解析算法。 */
    public int lastHttpStatus = 0;
    public String lastRetryAfter = "";
    public String lastErrorCategory = "";

    public DouyinApi() {
        http = new OkHttpClient.Builder()
                .dns(new com.douyinparse.app.core.security.NetworkAddressPolicy.SafeDns())
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build();
    }

    public void setCookie(String cookie) {
        this.cookie = cookie == null ? "" : cookie.replace("\uFEFF", "").trim();
    }

    public String getCookie() {
        return cookie;
    }

    private String cookieSnapshot() {
        String value = cookie;
        return value == null ? "" : value;
    }

    private static String normalizeCookieSnapshot(String raw) {
        return raw == null ? "" : raw.replace("\uFEFF", "").trim();
    }

    /** 当前登录账号的昵称与头像（拿不到就返回 null，界面自行回退）。 */
    public SelfProfile getSelfProfile() throws IOException {
        return getSelfProfile(cookieSnapshot());
    }

    /**
     * 使用显式不可变 Cookie 快照请求个人资料，不修改全局 Cookie。
     * 校验探测必须使用该入口（或隔离实例），避免旧任务覆盖当前登录态。
     */
    public SelfProfile getSelfProfile(String cookieSnapshot) throws IOException {
        String snapshot = normalizeCookieSnapshot(cookieSnapshot);
        if (snapshot.isEmpty()) {
            lastDiagnostic = "Cookie 未配置";
            return null;
        }
        lastDiagnostic = "";
        Map<String, String> headers = buildHeaders("https://www.douyin.com/user/self", snapshot);
        LinkedHashMap<String, String> params = baseParams();
        params.put("publish_video_strategy_type", "2");
        applyArgusContext(params, headers, snapshot);
        JSONObject data = requestJson(SELF_API, params, headers, false);
        if (data == null) {
            return null;
        }
        JSONObject user = data.optJSONObject("user");
        if (user == null) {
            user = data.optJSONObject("user_info");
        }
        if (user == null) {
            lastDiagnostic = "登录态返回为空";
            return null;
        }
        SelfProfile profile = new SelfProfile();
        profile.nickname = user.optString("nickname", "");
        profile.avatarUrl = avatarOf(user);
        if (profile.nickname.isEmpty() && profile.avatarUrl.isEmpty()) {
            lastDiagnostic = "账号信息为空";
            return null;
        }
        return profile;
    }

    public static class SelfProfile {
        public String nickname = "";
        public String avatarUrl = "";
    }

    private static String avatarOf(JSONObject user) {
        for (String key : new String[]{"avatar_thumb", "avatar_medium", "avatar_larger", "avatar_168x168"}) {
            JSONObject avatar = user.optJSONObject(key);
            if (avatar != null) {
                String url = firstUrl(avatar.optJSONArray("url_list"));
                if (url != null) {
                    return url;
                }
            }
        }
        return "";
    }

    private static String firstUrl(JSONArray array) {
        if (array == null) {
            return null;
        }
        for (int i = 0; i < array.length(); i++) {
            String url = array.optString(i, "");
            if (!url.isEmpty()) {
                return url;
            }
        }
        return null;
    }

    public interface PageListener {
        void onPage(int pageIndex, int totalFetched);
    }

    // ---- 链接解析 ----

    /** 从分享文案中提取作品 ID，必要时跟随短链跳转。 */
    public String resolveAwemeId(String shareText) throws IOException {
        if (shareText == null || shareText.trim().isEmpty()) {
            return null;
        }
        String extracted = null;
        for (Pattern pattern : TEXT_URL_PATTERNS) {
            Matcher matcher = pattern.matcher(shareText);
            if (matcher.find()) {
                extracted = matcher.group();
                break;
            }
        }
        if (extracted == null) {
            extracted = shareText.trim();
        }
        if (!extracted.startsWith("http")) {
            extracted = "https://" + extracted;
        }

        String direct = firstGroup(extracted, ID_PATTERNS);
        if (direct != null) {
            return direct;
        }

        Request request;
        try {
            request = new Request.Builder()
                    .url(extracted)
                    .header("User-Agent", UA)
                    .header("Referer", "https://www.douyin.com/")
                    .get()
                    .build();
        } catch (IllegalArgumentException e) {
            return null;
        }

        try (Response response = http.newCall(request).execute()) {
            lastHttpStatus = response.code();
            lastRetryAfter = response.header("Retry-After", "");
            if (!lastRetryAfter.trim().isEmpty()) {
                lastErrorCategory = "RATE_LIMITED";
            }
            String realUrl = response.request().url().toString();
            String fromRedirect = firstGroup(realUrl, ID_PATTERNS);
            if (fromRedirect != null) {
                return fromRedirect;
            }
            ResponseBody body = response.body();
            if (body != null) {
                String html = body.string();
                String fromHtml = firstGroup(html, HTML_ID_PATTERNS);
                if (fromHtml != null && fromHtml.matches("\\d{15,}")) {
                    return fromHtml;
                }
            }
        }
        return null;
    }

    /** 从用户主页链接中提取 sec_uid。 */
    public static String getSecUid(String userUrl) {
        if (userUrl == null || userUrl.trim().isEmpty()) {
            return null;
        }
        String extracted = null;
        for (Pattern pattern : new Pattern[]{
                Pattern.compile("https?://\\S+"),
                Pattern.compile("douyin\\.com/user/[^\\s]+")}) {
            Matcher matcher = pattern.matcher(userUrl);
            if (matcher.find()) {
                extracted = matcher.group();
                break;
            }
        }
        if (extracted == null) {
            extracted = userUrl.trim();
        }
        return firstGroup(extracted, SEC_UID_PATTERNS);
    }

    /** 支持“用户主页链接”或“任意作品链接”两种输入。 */
    public String resolveSecUid(String text) throws IOException {
        String secUid = getSecUid(text);
        if (secUid != null && !secUid.isEmpty()) {
            return secUid;
        }
        String awemeId = resolveAwemeId(text);
        if (awemeId == null) {
            return null;
        }
        Aweme aweme = getAwemeDetail(awemeId, text);
        return aweme == null || aweme.authorSecUid.isEmpty() ? null : aweme.authorSecUid;
    }

    // ---- 作品详情 ----

    public Aweme getAwemeDetail(String awemeId, String originalUrl) throws IOException {
        if (awemeId == null || awemeId.isEmpty()) {
            return null;
        }
        lastDiagnostic = "";
        lastHttpStatus = 0;
        lastRetryAfter = "";
        lastErrorCategory = "";
        LinkedHashMap<String, String> params = baseParams();
        params.put("aweme_id", awemeId);
        boolean isNote = originalUrl != null && originalUrl.contains("/note/");
        // 请求入口一次性快照，确保一次请求的 Header 与 Argus 参数不会混用新旧 Cookie。
        String cookieForRequest = cookieSnapshot();
        Map<String, String> headers = buildHeaders(isNote
                ? "https://www.douyin.com/note/" + awemeId
                : "https://www.douyin.com/video/" + awemeId, cookieForRequest);
        applyArgusContext(params, headers, cookieForRequest);

        JSONObject data = requestJson(DETAIL_API, params, headers);
        if (data == null && !isNote) {
            headers.put("Referer", "https://www.douyin.com/note/" + awemeId);
            data = requestJson(DETAIL_API, params, headers);
        }
        if (data == null) {
            return null;
        }
        JSONObject detail = data.optJSONObject("aweme_detail");
        if (detail == null) {
            lastDiagnostic = "作品不存在或已被删除";
            return null;
        }
        Aweme aweme = DouyinParser.parse(detail);
        if (aweme.isAlbum() && aweme.album == null) {
            lastDiagnostic = "图集数据为空";
            return null;
        }
        if (!aweme.isAlbum() && aweme.qualities.isEmpty()) {
            lastDiagnostic = "未获取到视频地址";
            return null;
        }
        return aweme;
    }

    /** 拉取用户主页作品列表。 */
    public List<Aweme> getUserPosts(String secUid, int maxPages, PageListener listener) throws IOException {
        List<Aweme> result = new ArrayList<>();
        if (secUid == null || secUid.isEmpty()) {
            return result;
        }
        String cookieForRequest = cookieSnapshot();
        Map<String, String> headers = buildHeaders("https://www.douyin.com/", cookieForRequest);
        long maxCursor = 0;
        for (int page = 0; page < maxPages; page++) {
            LinkedHashMap<String, String> params = baseParams();
            params.put("sec_user_id", secUid);
            params.put("max_cursor", String.valueOf(maxCursor));
            params.put("count", "20");
            params.put("locate_query", "false");
            params.put("show_live_replay_strategy", "1");
            params.put("need_time_list", "1");
            params.put("time_list_query", "0");
            params.put("whale_cut_token", "");
            params.put("cut_version", "1");
            params.put("publish_video_strategy_type", "2");
            applyArgusContext(params, headers, cookieForRequest);

            JSONObject data = requestJson(POST_API, params, headers);
            if (data == null) {
                break;
            }
            JSONArray list = data.optJSONArray("aweme_list");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item != null) {
                        result.add(DouyinParser.parse(item));
                    }
                }
            }
            if (listener != null) {
                listener.onPage(page + 1, result.size());
            }
            if (!data.optBoolean("has_more", false)) {
                break;
            }
            maxCursor = data.optLong("max_cursor", 0);
        }
        return result;
    }

    // ---- 请求与签名 ----

    private JSONObject requestJson(String apiUrl, LinkedHashMap<String, String> params,
                                   Map<String, String> headers) throws IOException {
        return requestJson(apiUrl, params, headers, true);
    }

    private JSONObject requestJson(String apiUrl, LinkedHashMap<String, String> params,
                                   Map<String, String> headers, boolean requireStatus) throws IOException {
        String paramStr = UrlCodec.urlEncode(params);

        // 1) A-Bogus
        try {
            String aBogus = abogus.getValue(paramStr);
            String url = apiUrl + "?" + paramStr + "&a_bogus=" + UrlCodec.quote(aBogus);
            JSONObject data = executeGet(url, headers, requireStatus);
            if (data != null) {
                return data;
            }
        } catch (RuntimeException ignored) {
            // 继续尝试 X-Bogus
        }

        // 2) X-Bogus 兜底
        String signed = xbogus.getSignedParams(paramStr);
        return executeGet(apiUrl + "?" + signed, headers, requireStatus);
    }

    private JSONObject executeGet(String url, Map<String, String> headers) throws IOException {
        return executeGet(url, headers, true);
    }

    private JSONObject executeGet(String url, Map<String, String> headers,
                                  boolean requireStatus) throws IOException {
        Request.Builder builder = new Request.Builder().url(url).get();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            builder.header(entry.getKey(), entry.getValue());
        }
        try (Response response = http.newCall(builder.build()).execute()) {
            int code = response.code();
            lastHttpStatus = code;
            lastRetryAfter = response.header("Retry-After", "");
            ResponseBody body = response.body();
            String text = body == null ? "" : body.string();
            if (code != 200) {
                lastDiagnostic = "HTTP " + code;
                lastErrorCategory = classifyErrorCode(code, lastRetryAfter, text);
                return null;
            }
            lastErrorCategory = "";
            if (text.isEmpty()) {
                lastDiagnostic = "接口返回空响应：Cookie 可能已失效或请求被风控拦截";
                return null;
            }
            try {
                JSONObject json = new JSONObject(text);
                int status = json.optInt("status_code", -1);
                if (status == 0 || !requireStatus) {
                    return json;
                }
                lastDiagnostic = "status_code=" + status
                        + (json.optString("status_msg", "").isEmpty() ? "" : "（" + json.optString("status_msg") + "）");
                return null;
            } catch (JSONException e) {
                lastDiagnostic = "接口响应不是合法 JSON";
                return null;
            }
        }
    }

    /** 仅记录 HTTP 元数据用途的轻量分类，不改变请求参数、签名、Cookie 或重试算法。 */
    private static String classifyErrorCode(int code, String retryAfter, String body) {
        if (!retryAfter.trim().isEmpty()) {
            return "RATE_LIMITED";
        }
        if (code == 429) {
            return "RATE_LIMITED";
        }
        if (code >= 500) {
            return "SERVER_ERROR";
        }
        String lower = body == null ? "" : body.toLowerCase(java.util.Locale.ROOT);
        if (code == 403) {
            if (lower.contains("访问频繁") || lower.contains("操作频繁")
                    || lower.contains("rate limit") || lower.contains("too many requests")) {
                return "RATE_LIMITED";
            }
            if (lower.contains("captcha") || lower.contains("验证码") || lower.contains("安全验证")
                    || lower.contains("verify") || lower.contains("风控") || lower.contains("验证")) {
                return "ACCESS_RESTRICTED";
            }
            if (lower.contains("登录已过期") || lower.contains("登录失效") || lower.contains("请先登录")
                    || lower.contains("未登录") || lower.contains("login")) {
                return "COOKIE_INVALID";
            }
            return "HTTP_FORBIDDEN";
        }
        if (code == 401) {
            return "COOKIE_INVALID";
        }
        return "HTTP_ERROR";
    }

    /** 与 video_parse_api 一致的基础参数（顺序即签名顺序，勿随意调整）。 */
    public static LinkedHashMap<String, String> baseParams() {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put("device_platform", "webapp");
        params.put("aid", "6383");
        params.put("channel", "channel_pc_web");
        params.put("pc_client_type", "1");
        params.put("version_code", "190500");
        params.put("version_name", "19.5.0");
        params.put("cookie_enabled", "true");
        params.put("browser_language", "zh-CN");
        params.put("browser_platform", "Win32");
        params.put("browser_name", "Edge");
        params.put("browser_online", "true");
        params.put("engine_name", "Blink");
        params.put("os_name", "Windows");
        params.put("os_version", "10");
        params.put("platform", "PC");
        params.put("screen_width", "1920");
        params.put("screen_height", "1080");
        return params;
    }

    private Map<String, String> buildHeaders(String referer, String cookieSnapshot) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", UA);
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        headers.put("Referer", referer);
        headers.put("Origin", "https://www.douyin.com");
        headers.put("Sec-Fetch-Site", "same-site");
        headers.put("Sec-Fetch-Mode", "cors");
        headers.put("Sec-Fetch-Dest", "empty");
        if (cookieSnapshot != null && !cookieSnapshot.isEmpty()) {
            headers.put("Cookie", cookieSnapshot);
        }
        return headers;
    }

    /** 补全 Argus 网关要求的 uifid / verifyFp 字段（只使用请求级 Cookie 快照）。 */
    private void applyArgusContext(LinkedHashMap<String, String> params, Map<String, String> headers,
                                   String cookieSnapshot) {
        Map<String, String> cookies = parseCookie(cookieSnapshot);
        String uifid = cookies.get("UIFID");
        if (uifid == null || uifid.isEmpty()) {
            uifid = cookies.get("UIFID_TEMP");
        }
        String sVWebId = cookies.get("s_v_web_id");
        if (uifid != null && !uifid.isEmpty()) {
            if (!params.containsKey("uifid")) {
                params.put("uifid", uifid);
            }
            if (!headers.containsKey("uifid")) {
                headers.put("uifid", uifid);
            }
        }
        if (sVWebId != null && !sVWebId.isEmpty()) {
            if (!params.containsKey("verifyFp")) {
                params.put("verifyFp", sVWebId);
            }
            if (!params.containsKey("fp")) {
                params.put("fp", sVWebId);
            }
        }
        if (!headers.containsKey("x-tt-argus")) {
            headers.put("x-tt-argus", "1");
        }
    }

    public static Map<String, String> parseCookie(String cookie) {
        Map<String, String> result = new LinkedHashMap<>();
        if (cookie == null) {
            return result;
        }
        for (String part : cookie.split(";")) {
            String item = part.trim();
            if (item.isEmpty() || !item.contains("=")) {
                continue;
            }
            int index = item.indexOf('=');
            result.put(item.substring(0, index).trim(), item.substring(index + 1).trim());
        }
        return result;
    }

    private static String firstGroup(String text, Pattern[] patterns) {
        if (text == null) {
            return null;
        }
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(text);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return null;
    }
}