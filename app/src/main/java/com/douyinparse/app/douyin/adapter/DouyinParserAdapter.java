package com.douyinparse.app.douyin.adapter;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformType;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/** 抖音适配器：只调用现有 DouyinApi / DouyinParser 模块，不重写原解析算法。 */
public final class DouyinParserAdapter implements ParserAdapter {

    private final DouyinApi api;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicInteger generation = new AtomicInteger();
    private volatile Future<?> current;

    public DouyinParserAdapter(DouyinApi api) {
        this.api = api;
    }

    @Override
    public boolean supports(String normalizedUrl) {
        return PlatformDetector.detectDirect(normalizedUrl).platform == PlatformType.DOUYIN;
    }

    @Override
    public void parse(String normalizedUrl, Callback callback) {
        final int token = generation.incrementAndGet();
        if (current != null) {
            current.cancel(true);
        }
        current = io.submit(() -> {
            try {
                String awemeId = api.resolveAwemeId(normalizedUrl);
                if (isCancelled(token)) {
                    return;
                }
                if (awemeId == null) {
                    notifyFailure(callback, token, "DOUYIN_ID_NOT_FOUND",
                            "无法识别链接中的作品 ID，请确认是抖音分享链接");
                    return;
                }
                Aweme aweme = api.getAwemeDetail(awemeId, normalizedUrl);
                if (isCancelled(token)) {
                    return;
                }
                if (aweme == null) {
                    String diagnostic = api.lastDiagnostic;
                    if (diagnostic == null || diagnostic.trim().isEmpty()) {
                        diagnostic = "未获取到作品信息";
                    }
                    notifyFailure(callback, token, "DOUYIN_DETAIL_FAILED", diagnostic);
                    return;
                }
                UnifiedParseResult result = UnifiedParseResult.fromDouyin(
                        normalizedUrl, normalizedUrl, aweme);
                if (!isCancelled(token) && callback != null) {
                    callback.onResult(ParserResult.success(PlatformType.DOUYIN, result));
                }
            } catch (Exception e) {
                if (!isCancelled(token)) {
                    String message = e.getMessage();
                    if (message == null || message.trim().isEmpty()) {
                        message = e.getClass().getSimpleName();
                    }
                    String category = e instanceof java.io.IOException ? "NETWORK" : "UNKNOWN";
                    if (!isCancelled(token) && callback != null) {
                        callback.onResult(ParserResult.failureWithMeta(PlatformType.DOUYIN,
                                "DOUYIN_PARSE_EXCEPTION", message, api == null ? 0 : api.lastHttpStatus,
                                api == null ? "" : api.lastRetryAfter, false, false, category));
                    }
                }
            }
        });
    }

    private void notifyFailure(Callback callback, int token, String code, String message) {
        if (!isCancelled(token) && callback != null) {
            int status = api == null ? 0 : api.lastHttpStatus;
            String retryAfter = api == null || api.lastRetryAfter == null
                    ? "" : api.lastRetryAfter;
            String category = api == null || api.lastErrorCategory == null
                    ? "" : api.lastErrorCategory;
            boolean rateLimited = "RATE_LIMITED".equals(category) || status == 429
                    || !retryAfter.trim().isEmpty();
            boolean cookieInvalid = "COOKIE_INVALID".equals(category);
            callback.onResult(ParserResult.failureWithMeta(PlatformType.DOUYIN, code, message,
                    status, retryAfter, rateLimited, cookieInvalid, category));
        }
    }

    private boolean isCancelled(int token) {
        return token != generation.get() || Thread.currentThread().isInterrupted();
    }

    @Override
    public void cancel() {
        generation.incrementAndGet();
        Future<?> running = current;
        if (running != null) {
            running.cancel(true);
        }
    }

    @Override
    public PlatformType getPlatformType() {
        return PlatformType.DOUYIN;
    }
}