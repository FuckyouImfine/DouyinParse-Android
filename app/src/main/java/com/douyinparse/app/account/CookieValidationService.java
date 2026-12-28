package com.douyinparse.app.account;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.VisibleForTesting;

import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.security.KuaishouCookieInspector;
import com.douyinparse.app.xhs.network.XhsNetworkClient;
import com.douyinparse.app.xhs.network.XhsPage;
import com.douyinparse.app.xhs.parser.XhsException;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cookie 有效性检测服务：
 * - 网络检测失败记为 NETWORK_UNAVAILABLE/FAILED_UNKNOWN，绝不误判为 INVALID；
 * - 同一平台检测进行中时拒绝重复请求，防止快速点击产生并发请求；
 * - 检测结果绑定 Cookie 指纹，旧结果不会覆盖新 Cookie 的状态。
 */
public final class CookieValidationService {

    public static final class ProbeResult {
        public final CookieStatus status;
        public final String reason;
        public final String nickname;
        public final String avatarUrl;

        private ProbeResult(CookieStatus status, String reason, String nickname, String avatarUrl) {
            this.status = status == null ? CookieStatus.FAILED_UNKNOWN : status;
            this.reason = reason == null ? "" : reason;
            this.nickname = nickname == null ? "" : nickname;
            this.avatarUrl = avatarUrl == null ? "" : avatarUrl;
        }

        public static ProbeResult valid(String nickname, String avatarUrl) {
            return new ProbeResult(CookieStatus.VALID, "验证有效", nickname, avatarUrl);
        }

        /** 本地校验通过：保留检测结论，同时用原因说明未联网核验登录态。 */
        public static ProbeResult validWithReason(String reason, String nickname, String avatarUrl) {
            return new ProbeResult(CookieStatus.VALID,
                    reason == null || reason.isEmpty() ? "验证有效" : reason,
                    nickname, avatarUrl);
        }

        public static ProbeResult invalid(String reason) {
            return new ProbeResult(CookieStatus.INVALID,
                    reason == null || reason.isEmpty() ? "Cookie 已失效" : reason, "", "");
        }

        public static ProbeResult networkUnavailable(String reason) {
            return new ProbeResult(CookieStatus.NETWORK_UNAVAILABLE,
                    reason == null || reason.isEmpty() ? "网络不可用，无法完成检测" : reason, "", "");
        }

        public static ProbeResult unknownFailure(String reason) {
            return new ProbeResult(CookieStatus.FAILED_UNKNOWN,
                    reason == null || reason.isEmpty() ? "验证失败，原因未知" : reason, "", "");
        }
    }

    public interface Probe {
        ProbeResult probe(PlatformType platform, String cookie) throws Exception;
    }

    public enum StartResult {
        STARTED,
        BUSY,
        NOT_CONFIGURED,
        UNSUPPORTED
    }

    public static final class CallbackResult {
        public final PlatformType platform;
        public final CookieStatus status;
        public final String reason;
        public final long validatedAt;
        public final boolean applied;
        public final CookieSnapshot snapshot;

        CallbackResult(PlatformType platform, CookieStatus status, String reason,
                       long validatedAt, boolean applied, CookieSnapshot snapshot) {
            this.platform = platform;
            this.status = status;
            this.reason = reason == null ? "" : reason;
            this.validatedAt = validatedAt;
            this.applied = applied;
            this.snapshot = snapshot;
        }
    }

    public interface Callback {
        void onResult(CallbackResult result);
    }

    private static final class PlatformState {
        int generation;
        int runningToken;
    }

    private final PlatformCookieRepository repository;
    private final Map<PlatformType, Probe> probes = new ConcurrentHashMap<>();
    private final Map<PlatformType, PlatformState> states = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    public CookieValidationService(PlatformCookieRepository repository) {
        this.repository = repository;
        probes.put(PlatformType.DOUYIN, new DouyinProbe());
        probes.put(PlatformType.XHS, new XhsProbe(new XhsNetworkClient()));
        probes.put(PlatformType.KUAISHOU, new KuaishouProbe());
        // 新 Cookie 保存/清除时同步递增 generation 并失效运行令牌，防止旧任务写回/回调。
        repository.setCookieMutationListener(this::invalidate);
    }

    private PlatformState stateFor(PlatformType platform) {
        PlatformState state = states.get(platform);
        if (state == null) {
            state = new PlatformState();
            states.put(platform, state);
        }
        return state;
    }

    public boolean isRunning(PlatformType platform) {
        if (platform == null) {
            return false;
        }
        synchronized (stateLock) {
            PlatformState state = states.get(platform);
            return state != null && state.runningToken != 0;
        }
    }

    public StartResult validate(PlatformType platform, Callback callback) {
        Probe probe = platform == null ? null : probes.get(platform);
        if (probe == null) {
            return StartResult.UNSUPPORTED;
        }
        // 原子读取 Cookie 原文 + revision，保证后续 freshness 校验可发现并发保存/清除。
        PlatformCookieRepository.CookieState cookieState = repository.readCookieState(platform);
        String cookie = cookieState.cookie;
        if (cookie.isEmpty()) {
            return StartResult.NOT_CONFIGURED;
        }
        final String hash = PlatformCookieRepository.fingerprint(cookie);
        final long revision = cookieState.revision;
        final int token;
        synchronized (stateLock) {
            PlatformState state = stateFor(platform);
            if (state.runningToken != 0) {
                return StartResult.BUSY;
            }
            token = ++state.generation;
            state.runningToken = token;
        }
        executor.execute(() -> runValidation(platform, probe, cookie, hash, revision, token, callback));
        return StartResult.STARTED;
    }

    private void runValidation(PlatformType platform, Probe probe, String cookie, String hash,
                               long revision, int token, Callback callback) {
        // 1) 探测开始前：invalidate / 新 Cookie / 清除 Cookie 已发生时直接短路，不发起探测。
        if (!isFresh(platform, token, hash, revision)) {
            clearRunningIfToken(platform, token);
            return;
        }
        ProbeResult probeResult;
        try {
            probeResult = probe.probe(platform, cookie);
            if (probeResult == null) {
                probeResult = ProbeResult.unknownFailure("验证失败，原因未知");
            }
        } catch (IOException e) {
            probeResult = ProbeResult.networkUnavailable("网络连接异常: "
                    + e.getClass().getSimpleName());
        } catch (Exception e) {
            probeResult = ProbeResult.unknownFailure("验证失败，原因未知: "
                    + e.getClass().getSimpleName());
        }
        // 2) 写回前再次确认 generation 与 Cookie revision/指纹均未变化；旧任务必须不写回。
        if (!isFresh(platform, token, hash, revision)) {
            clearRunningIfToken(platform, token);
            return;
        }
        final long validatedAt = System.currentTimeMillis();
        boolean applied = repository.recordValidationResult(platform, hash, revision,
                probeResult.status, validatedAt, probeResult.reason,
                probeResult.nickname, probeResult.avatarUrl);
        if (!isCurrentToken(platform, token)) {
            // 写回窗口期间的保存/清除已使旧任务失效：不得回调，也不得清理新任务 running 状态。
            return;
        }
        final CookieSnapshot snapshot = repository.snapshot(platform);
        final CallbackResult result = new CallbackResult(platform, probeResult.status,
                probeResult.reason, validatedAt, applied, snapshot);
        // 3) 回调前在主线程按 token/generation 再校验一次，避免旧任务清掉新任务状态或误回调。
        main.post(() -> {
            if (!clearRunningIfToken(platform, token)) {
                return;
            }
            if (callback != null) {
                try {
                    callback.onResult(result);
                } catch (RuntimeException ignored) {
                    // 回调异常不影响检测状态与后续请求。
                }
            }
        });
    }

    private boolean isFresh(PlatformType platform, int token, String hash, long revision) {
        if (!isCurrentToken(platform, token)) {
            return false;
        }
        return repository.isCookieCurrent(platform, revision, hash);
    }

    private boolean isCurrentToken(PlatformType platform, int token) {
        synchronized (stateLock) {
            PlatformState state = states.get(platform);
            return state != null && state.generation == token && state.runningToken == token;
        }
    }

    private boolean clearRunningIfToken(PlatformType platform, int token) {
        synchronized (stateLock) {
            PlatformState state = states.get(platform);
            if (state == null || state.generation != token || state.runningToken != token) {
                return false;
            }
            state.runningToken = 0;
            return true;
        }
    }

    /** 用户清除 Cookie 或保存新 Cookie 时调用：使在途检测结果失效。 */
    public void invalidate(PlatformType platform) {
        if (platform == null) {
            return;
        }
        synchronized (stateLock) {
            PlatformState state = stateFor(platform);
            state.generation++;
            state.runningToken = 0;
        }
    }

    @VisibleForTesting
    public void setProbeForTest(PlatformType platform, Probe probe) {
        if (probe == null) {
            probes.remove(platform);
        } else {
            probes.put(platform, probe);
        }
    }

    /** 生产抖音检测：使用隔离 DouyinApi 实例 + 显式 Cookie 快照，绝不修改生产全局 App.api() Cookie。 */
    static final class DouyinProbe implements Probe {
        @Override
        public ProbeResult probe(PlatformType platform, String cookie) throws Exception {
            return probe(new DouyinApi(), cookie);
        }

        @VisibleForTesting
        ProbeResult probe(DouyinApi api, String cookie) throws Exception {
            if (api == null) {
                return ProbeResult.unknownFailure("应用服务尚未初始化");
            }
            try {
                DouyinApi.SelfProfile profile = api.getSelfProfile(cookie);
                if (profile != null) {
                    return ProbeResult.valid(profile.nickname, profile.avatarUrl);
                }
                String diag = api.lastDiagnostic == null ? "" : api.lastDiagnostic;
                if (diag.contains("HTTP 5") || diag.contains("HTTP 429")) {
                    return ProbeResult.networkUnavailable("服务暂时不可用（" + diag + "），无法验证 Cookie");
                }
                if (diag.contains("不是合法 JSON") || diag.contains("无法解析")) {
                    return ProbeResult.unknownFailure("响应格式异常，无法判断 Cookie 是否有效");
                }
                return ProbeResult.invalid("服务端未返回有效登录态");
            } catch (IOException e) {
                return ProbeResult.networkUnavailable("网络连接异常: " + e.getClass().getSimpleName());
            } catch (RuntimeException e) {
                return ProbeResult.unknownFailure("验证失败，原因未知: " + e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 生产快手检测：本地校验 Cookie 是否包含快手主站登录凭据（不联网）。
     * 快手网页接口需要页面 JS 生成的 sig4 签名，原生 HTTP 无法直接查询登录态，
     * 因此只校验凭据字段与格式，并在原因中明确说明未联网核验。
     */
    static final class KuaishouProbe implements Probe {
        @Override
        public ProbeResult probe(PlatformType platform, String cookie) {
            KuaishouCookieInspector.Result inspected = KuaishouCookieInspector.inspect(cookie);
            if (inspected.valid) {
                return ProbeResult.validWithReason(inspected.reason, "", "");
            }
            return ProbeResult.invalid(inspected.reason);
        }
    }

    /** 生产小红书检测：独立 XhsNetworkClient 发起请求，按 401/403/登录跳转判断失效。 */
    static final class XhsProbe implements Probe {
        static final String PROBE_URL = "https://www.xiaohongshu.com/";
        private final com.douyinparse.app.xhs.network.XhsPageFetcher fetcher;

        XhsProbe(com.douyinparse.app.xhs.network.XhsPageFetcher fetcher) {
            this.fetcher = fetcher;
        }

        @Override
        public ProbeResult probe(PlatformType platform, String cookie) throws Exception {
            try {
                XhsPage page = fetcher.fetch(PROBE_URL, cookie);
                String finalUrl = page.finalUrl == null ? "" : page.finalUrl.toLowerCase(Locale.ROOT);
                if (finalUrl.contains("/login") || finalUrl.contains("website-login")) {
                    return ProbeResult.invalid("小红书要求重新登录");
                }
                if (page.html == null || page.html.trim().isEmpty()) {
                    return ProbeResult.unknownFailure("页面内容为空，无法判断登录态");
                }
                // 仅依据页面明确返回的登录态字段判断；页面脚本文案里可能包含“请先登录”等
                // 模板字符串，不能据此把有效 Cookie 误判为失效。
                String compact = page.html.toLowerCase(Locale.ROOT)
                        .replace(" ", "").replace("\t", "")
                        .replace("\n", "").replace("\r", "");
                if (compact.contains("\"loggedin\":false")) {
                    return ProbeResult.invalid("小红书返回未登录状态");
                }
                if (compact.contains("\"loggedin\":true")) {
                    return ProbeResult.valid("", "");
                }
                return ProbeResult.unknownFailure("无法从小红书页面确认登录态");
            } catch (XhsException e) {
                if ("XHS_COOKIE_EXPIRED".equals(e.code)) {
                    return ProbeResult.invalid("小红书登录状态已失效");
                }
                if ("XHS_NETWORK_ERROR".equals(e.code)) {
                    return ProbeResult.networkUnavailable(e.getMessage());
                }
                if (e.getMessage() != null && (e.getMessage().contains("HTTP 5")
                        || e.getMessage().contains("HTTP 429"))) {
                    return ProbeResult.networkUnavailable("服务暂时不可用，无法验证 Cookie");
                }
                return ProbeResult.unknownFailure("验证失败，原因未知（" + e.code + "）");
            } catch (RuntimeException e) {
                return ProbeResult.unknownFailure("验证失败，原因未知: " + e.getClass().getSimpleName());
            }
        }
    }
}