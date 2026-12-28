package com.douyinparse.app.account;

import android.content.Context;

import com.douyinparse.app.core.cookie.WebViewCookieCleanupSession;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.util.Prefs;

/** 账号状态仓库：统一向 UI 提供两个平台的独立登录状态与退出登录能力。 */
public final class AccountStatusRepository {

    public interface LogoutCallback {
        void onComplete(LogoutResult result);
    }

    public static final class LogoutResult {
        public final PlatformType platform;
        public final CookieSnapshot snapshot;
        public final WebViewCookieCleanupSession.Status cleanupStatus;
        public final boolean cleanupComplete;
        public final String diagnostic;

        LogoutResult(PlatformType platform, CookieSnapshot snapshot,
                     WebViewCookieCleanupSession.Status cleanupStatus,
                     boolean cleanupComplete, String diagnostic) {
            this.platform = platform;
            this.snapshot = snapshot;
            this.cleanupStatus = cleanupStatus;
            this.cleanupComplete = cleanupComplete;
            this.diagnostic = diagnostic == null ? "" : diagnostic;
        }
    }

    private final Context context;
    private final PlatformCookieRepository cookieRepository;

    public AccountStatusRepository(Context context, PlatformCookieRepository cookieRepository) {
        this.context = context.getApplicationContext();
        this.cookieRepository = cookieRepository;
    }

    public AccountSnapshot snapshot(PlatformType platform) {
        String platformName = platform == PlatformType.XHS ? "小红书"
                : platform == PlatformType.KUAISHOU ? "快手" : "抖音";
        CookieSnapshot cookie = cookieRepository.snapshot(platform);
        String nickname = "";
        String avatar = "";
        if (platform == PlatformType.DOUYIN) {
            nickname = Prefs.getNickname(context);
            avatar = Prefs.getAvatar(context);
        }
        String fallbackName = platform == PlatformType.XHS ? "小红书账号"
                : platform == PlatformType.KUAISHOU ? "快手账号" : "抖音账号";
        String accountName;
        String statusTitle;
        String detail;
        switch (cookie.status) {
            case NOT_CONFIGURED:
                accountName = "未登录";
                statusTitle = "未登录";
                detail = "尚未登录或导入 Cookie";
                break;
            case UNVERIFIED:
                accountName = nickname.isEmpty() ? fallbackName : nickname;
                statusTitle = "已配置，未验证";
                detail = "已保存登录凭据，尚未检测有效性";
                break;
            case VALID:
                if (platform == PlatformType.KUAISHOU) {
                    // 快手为本地凭据校验，不宣称服务端登录态有效。
                    accountName = fallbackName;
                    statusTitle = "本地校验通过";
                    detail = "已包含快手主站登录凭据（未联网核验登录态）";
                } else {
                    accountName = nickname.isEmpty() ? "已登录" + platformName : nickname;
                    statusTitle = "已登录";
                    detail = "Cookie 验证有效，可正常解析";
                }
                break;
            case INVALID:
                if (platform == PlatformType.KUAISHOU) {
                    accountName = "校验未通过";
                    statusTitle = "校验未通过";
                    detail = "Cookie 缺少快手主站登录凭据或格式异常，请重新复制导入";
                } else {
                    accountName = "登录已失效";
                    statusTitle = "登录失效";
                    detail = "Cookie 已失效，请重新登录或更新 Cookie";
                }
                break;
            case NETWORK_UNAVAILABLE:
                accountName = nickname.isEmpty() ? fallbackName : nickname;
                statusTitle = "网络不可用";
                detail = "网络异常，暂时无法验证 Cookie（未判定为失效）";
                break;
            case FAILED_UNKNOWN:
            default:
                accountName = nickname.isEmpty() ? fallbackName : nickname;
                statusTitle = "验证失败";
                detail = "验证失败，原因未知（Cookie 未判定为失效）";
                break;
        }
        if (cookie.status != CookieStatus.VALID) {
            avatar = "";
        }
        return new AccountSnapshot(platform, platformName, cookie.configured, cookie.status,
                accountName, avatar, statusTitle, detail, cookie.maskedPreview,
                cookie.updatedAt, cookie.lastValidatedAt);
    }

    /**
     * 退出当前平台：只清理当前平台的 Cookie、资料与 WebView 会话；
     * 等待异步清理回调完成后才通知 UI，不触碰另一平台。
     */
    public void logout(PlatformType platform, LogoutCallback callback) {
        CookieSnapshot cleared = cookieRepository.clearCookie(platform);
        cookieRepository.clearWebViewSession(platform, result -> {
            if (callback != null) {
                callback.onComplete(new LogoutResult(platform, cleared,
                        result == null ? WebViewCookieCleanupSession.Status.UNAVAILABLE : result.status,
                        result != null && result.isCompleteSuccess(),
                        result == null ? "COOKIE_CLEANUP_NO_RESULT" : result.diagnostic));
            }
        });
    }
}