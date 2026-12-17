package com.douyinparse.app.account;

import android.content.Context;

import androidx.annotation.VisibleForTesting;

import com.douyinparse.app.App;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.cookie.PlatformCookieProvider;
import com.douyinparse.app.core.cookie.WebViewCookieCleanupSession;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.CookieMask;
import com.douyinparse.app.util.Prefs;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 平台 Cookie 统一业务仓库：
 * - 复用既有 DouyinCookieProvider（旧 douyin_prefs Cookie 键兼容）与 XhsCookieProvider 独立存储；
 * - 负责输入格式校验、脱敏摘要、更新时间/检测结果元数据、平台隔离清理；
 * - 不向 UI 暴露 SharedPreferences / CookieManager / 网络客户端。
 */
public final class PlatformCookieRepository {

    public interface CleanupCallback {
        void onComplete(WebViewCookieCleanupSession.Result result);
    }

    public static final class SaveResult {
        public final boolean success;
        public final String errorMessage;
        public final CookieSnapshot snapshot;

        private SaveResult(boolean success, String errorMessage, CookieSnapshot snapshot) {
            this.success = success;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.snapshot = snapshot;
        }

        public static SaveResult success(CookieSnapshot snapshot) {
            return new SaveResult(true, "", snapshot);
        }

        public static SaveResult failure(String errorMessage, CookieSnapshot snapshot) {
            return new SaveResult(false, errorMessage, snapshot);
        }
    }

    private static final int MAX_COOKIE_LENGTH = 16384;
    private static final Pattern NAME_PATTERN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    /** 单段裸凭据值（如用户只复制了 sessionid 值）：只匹配不含空白/分隔符的长 token。 */
    private static final Pattern BARE_PRIMARY_VALUE_PATTERN =
            Pattern.compile("[A-Za-z0-9._~+/%=:-]{32,}");
    /** Set-Cookie 常见属性；遇到时忽略，不当作 Cookie 字段保存。 */
    private static final Set<String> COOKIE_ATTRIBUTE_NAMES = new HashSet<>(Arrays.asList(
            "path", "domain", "expires", "max-age", "samesite", "priority",
            "partitioned", "version", "comment", "discard"));
    private static final Set<String> COOKIE_ATTRIBUTE_FLAGS = new HashSet<>(Arrays.asList(
            "httponly", "secure", "partitioned"));

    private final Context context;
    private final Map<PlatformType, PlatformCookieProvider> providers = new LinkedHashMap<>();
    private final CookieMetadataStore metadataStore;

    public PlatformCookieRepository(Context context) {
        this.context = context.getApplicationContext();
        providers.put(PlatformType.DOUYIN, new DouyinCookieProvider());
        providers.put(PlatformType.XHS, new XhsCookieProvider());
        this.metadataStore = new CookieMetadataStore(this.context);
    }

    public CookieSnapshot snapshot(PlatformType platform) {
        PlatformCookieProvider provider = providers.get(platform);
        if (provider == null) {
            return new CookieSnapshot(platform, false, "", 0L, 0L,
                    CookieStatus.NOT_CONFIGURED, "");
        }
        String cookie = safeTrim(provider.getCookie(context));
        if (cookie.isEmpty()) {
            return new CookieSnapshot(platform, false, "", 0L, 0L,
                    CookieStatus.NOT_CONFIGURED, "");
        }
        CookieMetadataStore.Metadata meta = metadataStore.load(platform);
        String hash = fingerprint(cookie);
        CookieStatus status = meta.status;
        long validatedAt = meta.validatedAt;
        String reason = meta.reason;
        if (meta.cookieHash == null || !meta.cookieHash.equals(hash)) {
            // 旧版本直接保存的 Cookie 或外部变更：只能视为已配置未验证。
            status = CookieStatus.UNVERIFIED;
            validatedAt = 0L;
            reason = "";
        }
        if (status == CookieStatus.NOT_CONFIGURED) {
            status = CookieStatus.UNVERIFIED;
        }
        return new CookieSnapshot(platform, true, CookieMask.preview(cookie),
                meta.updatedAt, validatedAt, status, reason);
    }

    /** 校验输入 Cookie 格式；仅返回脱敏预览与错误原因。 */
    public CookieInputValidation validateInput(PlatformType platform, String raw) {
        String normalized = normalizeCookie(raw);
        if (normalized.isEmpty()) {
            return CookieInputValidation.error("请粘贴 Cookie 字符串");
        }
        if (normalized.length() > MAX_COOKIE_LENGTH) {
            return CookieInputValidation.error("Cookie 内容过长（最多 " + MAX_COOKIE_LENGTH + " 字符）");
        }
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || c < 0x20 && c != '\t') {
                return CookieInputValidation.error("Cookie 格式不正确：包含非法控制字符");
            }
        }
        ParsedCookie parsed = parseCookiePairs(platform, normalized);
        if (parsed.errorMessage != null) {
            return CookieInputValidation.error(parsed.errorMessage);
        }
        if (parsed.pairs.isEmpty()) {
            return CookieInputValidation.error("请粘贴 Cookie 字符串");
        }
        if (platform == PlatformType.DOUYIN) {
            if (safeTrim(parsed.pairs.get("sessionid")).isEmpty()
                    && safeTrim(parsed.pairs.get("sessionid_ss")).isEmpty()) {
                return CookieInputValidation.error("Cookie 缺少 sessionid 或 sessionid_ss 字段");
            }
        } else if (platform == PlatformType.XHS) {
            if (safeTrim(parsed.pairs.get("web_session")).isEmpty()) {
                return CookieInputValidation.error("Cookie 缺少 web_session 字段");
            }
        } else {
            return CookieInputValidation.error("不支持的平台");
        }
        return CookieInputValidation.ok(CookieMask.preview(parsed.canonical), parsed.pairs.size());
    }

    /**
     * 解析 Cookie 片段：
     * - 支持单个/多个 Set-Cookie 属性（Path/Domain/Expires/HttpOnly/Secure 等自动忽略，不写入 Cookie）；
     * - 修复用户只复制了主凭据值的情况：首段为长 token 且缺少 = 时，按平台补全为
     *   sessionid（抖音）或 web_session（小红书）；其他缺少 name 的片段仍判格式错误；
     * - 同名 Cookie 以最后一次出现的值为准，输出规范化 name=value 字符串。
     */
    private static ParsedCookie parseCookiePairs(PlatformType platform, String normalized) {
        ParsedCookie out = new ParsedCookie();
        String[] parts = normalized.split(";");
        boolean firstPart = true;
        for (String part : parts) {
            String item = part == null ? "" : part.trim();
            if (item.isEmpty()) {
                continue;
            }
            int eq = item.indexOf('=');
            if (eq <= 0) {
                String lower = item.toLowerCase(Locale.ROOT);
                if (COOKIE_ATTRIBUTE_FLAGS.contains(lower)) {
                    firstPart = false;
                    continue;
                }
                if (isPlatformDomainToken(platform, item)) {
                    // 复制 Cookie 时混入的独立域名片段（如 douyin.com）不属于 Cookie 字段。
                    firstPart = false;
                    continue;
                }
                if (firstPart && isBarePrimaryCandidate(platform, item)) {
                    String primary = platform == PlatformType.XHS ? "web_session" : "sessionid";
                    out.pairs.put(primary, item);
                    firstPart = false;
                    continue;
                }
                out.errorMessage = "Cookie 格式不正确：每项应为 name=value";
                return out;
            }
            firstPart = false;
            String name = item.substring(0, eq).trim();
            String value = item.substring(eq + 1).trim();
            if (name.isEmpty()) {
                out.errorMessage = "Cookie 格式不正确：每项应为 name=value";
                return out;
            }
            if (COOKIE_ATTRIBUTE_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                // 来自 Set-Cookie 头的 Path/Domain/Expires/Max-Age/SameSite 等属性，不属于请求 Cookie。
                continue;
            }
            if (!NAME_PATTERN.matcher(name).matches()) {
                out.errorMessage = "Cookie 格式不正确：字段名 \"" + name + "\" 非法";
                return out;
            }
            out.pairs.put(name, value);
        }
        if (!out.pairs.isEmpty()) {
            StringBuilder canonical = new StringBuilder();
            for (Map.Entry<String, String> entry : out.pairs.entrySet()) {
                if (canonical.length() > 0) {
                    canonical.append("; ");
                }
                canonical.append(entry.getKey()).append('=').append(entry.getValue());
            }
            out.canonical = canonical.toString();
        }
        return out;
    }

    private static boolean isPlatformDomainToken(PlatformType platform, String item) {
        String value = item.toLowerCase(Locale.ROOT);
        if (value.startsWith(".")) {
            value = value.substring(1);
        }
        if (platform == PlatformType.DOUYIN) {
            return value.equals("douyin.com") || value.endsWith(".douyin.com");
        }
        if (platform == PlatformType.XHS) {
            return value.equals("xiaohongshu.com") || value.endsWith(".xiaohongshu.com");
        }
        return false;
    }

    private static boolean isBarePrimaryCandidate(PlatformType platform, String item) {
        if (platform != PlatformType.DOUYIN && platform != PlatformType.XHS) {
            return false;
        }
        // 首段脏值若包含空白或引号（如 "sessionid"、Cookie: 等）仍判格式错误。
        return BARE_PRIMARY_VALUE_PATTERN.matcher(item).matches();
    }

    private static final class ParsedCookie {
        final Map<String, String> pairs = new LinkedHashMap<>();
        String canonical = "";
        String errorMessage;
    }

    /** 校验并保存当前平台 Cookie；仅写入当前平台的 Provider，不触碰另一平台。 */
    public SaveResult saveCookie(PlatformType platform, String raw) {
        CookieInputValidation validation = validateInput(platform, raw);
        PlatformCookieProvider provider = providers.get(platform);
        if (provider == null) {
            return SaveResult.failure("不支持的平台", snapshot(platform));
        }
        if (!validation.valid) {
            return SaveResult.failure(validation.errorMessage, snapshot(platform));
        }
        String normalized = parseCookiePairs(platform, normalizeCookie(raw)).canonical;
        String before = safeTrim(provider.getCookie(context));
        provider.saveCookie(context, normalized);
        CookieMetadataStore.Metadata meta = new CookieMetadataStore.Metadata();
        meta.updatedAt = System.currentTimeMillis();
        meta.validatedAt = 0L;
        meta.status = CookieStatus.UNVERIFIED;
        meta.reason = "";
        meta.cookieHash = fingerprint(normalized);
        metadataStore.save(platform, meta);
        if (platform == PlatformType.DOUYIN) {
            if (!normalized.equals(before)) {
                Prefs.clearProfile(context);
            }
            syncDouyinApi(normalized);
        }
        return SaveResult.success(snapshot(platform));
    }

    /** 清除当前平台 Cookie 与资料；绝不触碰另一平台存储。 */
    public CookieSnapshot clearCookie(PlatformType platform) {
        PlatformCookieProvider provider = providers.get(platform);
        if (provider != null) {
            provider.clearCookie(context);
        }
        metadataStore.clear(platform);
        if (platform == PlatformType.DOUYIN) {
            Prefs.clearProfile(context);
            syncDouyinApi("");
        }
        return snapshot(platform);
    }

    /** 校验服务专用：返回当前保存的 Cookie 原文，仅供业务层发起检测，不得交给 UI。 */
    public String getCookieForValidation(PlatformType platform) {
        PlatformCookieProvider provider = providers.get(platform);
        return provider == null ? "" : safeTrim(provider.getCookie(context));
    }

    public String fingerprint(PlatformType platform, String cookie) {
        return fingerprint(safeTrim(cookie));
    }

    /**
     * 写回检测结果：只有当前 Cookie 指纹与检测时一致才写入，避免旧请求覆盖新 Cookie 状态。
     */
    public boolean recordValidationResult(PlatformType platform, String checkedCookieHash,
                                          CookieStatus status, long validatedAt, String reason,
                                          String nickname, String avatarUrl) {
        String current = getCookieForValidation(platform);
        if (current.isEmpty() || checkedCookieHash == null
                || !checkedCookieHash.equals(fingerprint(current))) {
            return false;
        }
        CookieMetadataStore.Metadata meta = metadataStore.load(platform);
        meta.cookieHash = checkedCookieHash;
        meta.status = status;
        meta.validatedAt = validatedAt;
        meta.reason = reason == null ? "" : reason;
        if (meta.updatedAt <= 0L) {
            meta.updatedAt = validatedAt;
        }
        metadataStore.save(platform, meta);
        if (platform == PlatformType.DOUYIN) {
            if (status == CookieStatus.VALID) {
                String nicknameSafe = nickname == null ? "" : nickname;
                String avatarSafe = avatarUrl == null ? "" : avatarUrl;
                if (!nicknameSafe.isEmpty() || !avatarSafe.isEmpty()) {
                    Prefs.setProfile(context, nicknameSafe, avatarSafe);
                }
            } else if (status == CookieStatus.INVALID) {
                Prefs.clearProfile(context);
            }
        }
        return true;
    }

    /** 仅清理当前平台 WebView Cookie，等待异步回调与 flush 后回调结果。 */
    public void clearWebViewSession(PlatformType platform, CleanupCallback callback) {
        if (platform == PlatformType.DOUYIN) {
            new DouyinCookieProvider().clearWebViewSession(result -> {
                if (callback != null) {
                    callback.onComplete(result);
                }
            });
            return;
        }
        if (platform == PlatformType.XHS) {
            new XhsCookieProvider().clearWebViewSession(result -> {
                if (callback != null) {
                    callback.onComplete(result);
                }
            });
            return;
        }
        if (callback != null) {
            callback.onComplete(null);
        }
    }

    public static String normalizeCookie(String raw) {
        String cookie = raw == null ? "" : raw.replace("\uFEFF", "").trim();
        if (cookie.regionMatches(true, 0, "Cookie:", 0, 7)) {
            cookie = cookie.substring(7).trim();
        }
        return cookie;
    }

    public static String fingerprint(String cookie) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(safeTrim(cookie).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 在 Android/Java 环境必须存在；兜底使用不可逆占位，绝不回退到明文。
            return "unavailable-" + cookie.hashCode();
        }
    }

    @VisibleForTesting
    public void syncDouyinApi(String cookie) {
        if (App.instanceAvailable()) {
            App.api().setCookie(cookie);
        }
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }
}