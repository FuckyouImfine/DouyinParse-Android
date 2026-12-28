package com.douyinparse.app.ui;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.douyinparse.app.R;
import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.account.CookieInputValidation;
import com.douyinparse.app.account.PlatformCookieRepository;
import com.douyinparse.app.account.WebLoginCookieBridge;
import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.LoginWebSecurityPolicy;
import com.douyinparse.app.databinding.ActivityXhsLoginBinding;
import com.douyinparse.app.databinding.DialogImportCookieBinding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.Locale;

/**
 * 小红书原生登录页：复用原始 xhs-downloader-android 的登录 UI（大号二维码卡片 +
 * 网页登录 + 粘贴 Cookie 登录），底层 WebView 以桌面 Chrome UA 加载真实登录页。
 *
 * <p>状态与 Cookie 读写统一经 {@link AccountServices} / {@link WebLoginCookieBridge}
 * 业务层完成，UI 不直接访问 SharedPreferences、CookieManager 或网络客户端。</p>
 */
public class XhsLoginWebActivity extends AppCompatActivity {

    private static final String LOGIN_URL = "https://www.xiaohongshu.com/login";
    private static final long POLL_INTERVAL_MS = 1200L;
    private static final long QR_TIMEOUT_MS = 9000L;
    private static final String UA_DESKTOP = UnifiedUserAgent.VALUE;

    /**
     * 读取登录页 DOM：提取二维码图片 data URL 与失效 / 已扫码状态。
     * 复用原始 xhs-downloader-android 登录页的二维码提取规则。
     */
    private static final String JS_QR_SNAPSHOT =
            "(function(){try{"
                    + "var imgs=document.querySelectorAll('img.qrcode-img');"
                    + "var src='';"
                    + "for(var i=0;i<imgs.length;i++){var s=imgs[i].currentSrc||imgs[i].src||'';"
                    + "if(s.indexOf('data:image')===0){src=s;break;}}"
                    + "var text=(document.body&&document.body.innerText)?document.body.innerText:'';"
                    + "var expired=/二维码已失效|二维码已过期|二维码失效|点击刷新|刷新二维码|重新获取/.test(text);"
                    + "var scanned=/已扫码|扫码成功|请在手机上确认|确认登录/.test(text);"
                    + "var success=/登录成功/.test(text);"
                    + "return JSON.stringify({src:src,expired:expired,scanned:scanned,success:success,href:location.href});"
                    + "}catch(e){return JSON.stringify({src:'',expired:false,scanned:false,success:false,href:'',error:String(e)});}})()";

    /**
     * 小红书会给未登录访客也写入 web_session（访客态 Cookie），因此不能仅凭存在
     * web_session 就自动保存；必须确认页面 __INITIAL_STATE__.user.loggedIn === true。
     */
    private static final String LOGIN_STATE_JS =
            "(function(){try{var s=window.__INITIAL_STATE__;"
                    + "return !!(s&&s.user&&s.user.loggedIn===true);}"
                    + "catch(e){return false;}})()";

    private ActivityXhsLoginBinding binding;
    private WebLoginCookieBridge bridge;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final OnBackPressedCallback backCallback = new OnBackPressedCallback(true) {
        @Override
        public void handleOnBackPressed() {
            if (webMode) {
                if (binding != null && binding.webView.canGoBack()) {
                    binding.webView.goBack();
                } else {
                    exitWebMode();
                }
            } else {
                finish();
            }
        }
    };

    private boolean saved;
    private boolean finishing;
    private boolean verifying;
    private boolean loginConfirmed;
    private boolean webMode;
    private boolean pageLoaded;
    private boolean qrFailed;
    private boolean verificationFailed;
    private boolean cleanupFailed;
    private String loadError;
    private String lastQrSrc = "";
    private long loadStartedAt;
    private AlertDialog manualDialog;

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (finishing || binding == null) {
                return;
            }
            pollOnce();
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        bridge = AccountServices.get(this).webLoginCookieBridge();
        binding = ActivityXhsLoginBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        applySystemBarInsets(binding.webRoot);
        applySystemBarInsets(binding.nativeRoot);

        binding.btnCancel.setOnClickListener(v -> finish());
        binding.btnHelp.setOnClickListener(v -> showHelpDialog());
        binding.btnRefreshQr.setOnClickListener(v -> refreshQr());
        binding.qrExpired.setOnClickListener(v -> refreshQr());
        binding.rowWebLogin.setOnClickListener(v -> enterWebMode());
        binding.rowCookieLogin.setOnClickListener(v -> showManualDialog());
        binding.btnWebBack.setOnClickListener(v -> exitWebMode());
        binding.btnWebDone.setOnClickListener(v -> captureFromCookies());

        getOnBackPressedDispatcher().addCallback(this, backCallback);

        bridge.prepareWebViewCookies(binding.webView);
        WebSettings settings = binding.webView.getSettings();
        LoginWebSecurityPolicy.applySecureSettings(settings, false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        // 桌面 Chrome UA：移动 UA 下 /login 会返回 404 页面，桌面页才提供扫码 / 手机号登录。
        settings.setUserAgentString(UA_DESKTOP);

        binding.webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view,
                                                             WebResourceRequest request) {
                if (request != null && request.isForMainFrame()
                        && !LoginWebSecurityPolicy.isAllowedMainFrameUrl(
                        PlatformType.XHS, request.getUrl() == null ? ""
                                : request.getUrl().toString())) {
                    return LoginWebSecurityPolicy.blockedMainFrameResponse();
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (binding == null) {
                    return;
                }
                binding.webProgress.setVisibility(View.VISIBLE);
                pageLoaded = false;
                loadStartedAt = SystemClock.elapsedRealtime();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (binding == null) {
                    return;
                }
                binding.webProgress.setVisibility(View.GONE);
                pageLoaded = true;
                if (loadStartedAt <= 0L) {
                    loadStartedAt = SystemClock.elapsedRealtime();
                }
                bridge.flushCookies();
                if (saved || finishing || verificationFailed) {
                    return;
                }
                startPolling();
                if (isXhsPage(url) && !isLoginPath(url)) {
                    checkSessionAndMaybeSave();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        @NonNull WebResourceError error) {
                if (binding == null) {
                    return;
                }
                binding.webProgress.setVisibility(View.GONE);
                if (request.isForMainFrame()) {
                    loadError = error.getErrorCode() + " " + error.getDescription();
                    showQrFailure();
                }
            }
        });

        binding.webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (binding != null) {
                    binding.webProgress.setVisibility(
                            newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
            }
        });

        clearSessionThenReload();
    }

    private void applySystemBarInsets(View view) {
        ViewCompat.setOnApplyWindowInsetsListener(view, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });
    }

    private boolean handleNavigation(Uri uri) {
        if (LoginWebSecurityPolicy.decide(PlatformType.XHS, uri, false)
                == LoginWebSecurityPolicy.Action.ALLOW_IN_WEBVIEW) {
            return false;
        }
        toast("仅支持小红书站内网页登录");
        return true;
    }

    @VisibleForTesting
    boolean handleNavigationForTest(Uri uri) {
        return handleNavigation(uri);
    }

    // ---------------------------------------------------------------------
    // 会话清理与页面加载
    // ---------------------------------------------------------------------

    private void clearSessionThenReload() {
        if (binding == null) {
            return;
        }
        binding.webProgress.setVisibility(View.VISIBLE);
        binding.qrLoading.setVisibility(View.VISIBLE);
        binding.qrExpired.setVisibility(View.GONE);
        binding.qrScanned.setVisibility(View.GONE);
        binding.tvQrStatus.setText("正在准备登录页…");
        binding.tvQrSub.setText("打开小红书 App，点击首页左上角「扫一扫」");

        bridge.clearWebViewSession(PlatformType.XHS, result -> runOnUiThread(() -> {
            if (binding == null || isFinishing() || isDestroyed()) {
                return;
            }
            if (result == null || !result.isCompleteSuccess()) {
                String status = result == null ? "NO_RESULT" : result.status.name();
                loadError = "COOKIE_CLEANUP_" + status;
                showInitFailure("Cookie 清理未完成（" + status + "）");
                toast("Cookie 清理未完成，请重试");
                return;
            }
            binding.webView.clearCache(true);
            binding.webView.clearHistory();
            handler.post(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    reload();
                }
            });
        }));
    }

    private void reload() {
        if (binding == null) {
            return;
        }
        loadError = null;
        loginConfirmed = false;
        verifying = false;
        verificationFailed = false;
        cleanupFailed = false;
        qrFailed = false;
        pageLoaded = false;
        lastQrSrc = "";
        loadStartedAt = SystemClock.elapsedRealtime();
        binding.btnRefreshQr.setText("刷新二维码");
        binding.tvQrExpiredTitle.setText("二维码已失效");
        binding.tvQrExpiredHint.setText("点击刷新");
        binding.ivQr.setImageDrawable(null);
        binding.qrLoading.setVisibility(View.VISIBLE);
        binding.qrExpired.setVisibility(View.GONE);
        binding.qrScanned.setVisibility(View.GONE);
        binding.tvQrStatus.setText("正在获取二维码…");
        binding.tvQrSub.setText("打开小红书 App，点击首页左上角「扫一扫」");
        binding.webView.loadUrl(LOGIN_URL);
        startPolling();
    }

    private void startPolling() {
        handler.removeCallbacks(pollRunnable);
        handler.postDelayed(pollRunnable, 600L);
    }

    private void enterWebMode() {
        if (binding == null || finishing) {
            return;
        }
        webMode = true;
        binding.nativeRoot.setVisibility(View.GONE);
        if (!pageLoaded && loadError != null) {
            loadStartedAt = SystemClock.elapsedRealtime();
            reload();
        }
    }

    private void exitWebMode() {
        webMode = false;
        if (binding != null) {
            binding.nativeRoot.setVisibility(View.VISIBLE);
        }
    }

    // ---------------------------------------------------------------------
    // 二维码提取与登录状态轮询
    // ---------------------------------------------------------------------

    private void pollOnce() {
        if (binding == null || finishing || verificationFailed) {
            return;
        }
        if (!pageLoaded) {
            if (!qrFailed && SystemClock.elapsedRealtime() - loadStartedAt > QR_TIMEOUT_MS) {
                showQrFailure();
            }
            return;
        }
        binding.webView.evaluateJavascript(JS_QR_SNAPSHOT, raw -> {
            if (binding == null || finishing || verificationFailed || saved) {
                return;
            }
            JSONObject snapshot = decodeJsJson(raw);
            if (snapshot == null) {
                return;
            }
            String href = snapshot.optString("href", "");
            boolean leftLogin = isXhsPage(href) && !isLoginPath(href);
            if (leftLogin) {
                // 登录成功后页面会跳到 /explore：此时不再读取二维码，
                // 否则页面没有二维码会被误判为「未获取到二维码」。
                binding.qrLoading.setVisibility(View.GONE);
                binding.qrExpired.setVisibility(View.GONE);
                binding.qrScanned.setVisibility(View.GONE);
                if (!loginConfirmed) {
                    binding.tvQrStatus.setText("正在完成登录…");
                    binding.tvQrSub.setText("正在校验登录状态");
                }
                checkSessionAndMaybeSave();
                return;
            }
            handleQrSnapshot(snapshot.optString("src", ""),
                    snapshot.optBoolean("expired", false),
                    snapshot.optBoolean("scanned", false));
            if (snapshot.optBoolean("success", false)) {
                checkSessionAndMaybeSave();
            }
        });
        checkSessionAndMaybeSave();
    }

    private void checkSessionAndMaybeSave() {
        if (verifying || saved || finishing || binding == null) {
            return;
        }
        String cookie = bridge.collectCookie(PlatformType.XHS);
        if (!bridge.hasSession(PlatformType.XHS, cookie)) {
            return;
        }
        verifyLoggedInState(cookie, false);
    }

    private void verifyLoggedInState(String cookie, boolean notifyOnNotLoggedIn) {
        if (binding == null || saved || finishing || verifying) {
            return;
        }
        verifying = true;
        binding.webView.evaluateJavascript(LOGIN_STATE_JS, value -> {
            if (binding == null || saved || finishing) {
                return;
            }
            if (isLoggedInProbeValue(value)) {
                // 登录确认后重新读取最新 Cookie，避免保存确认前捕获的访客态 web_session。
                loginConfirmed = true;
                saveCookie(bridge.collectCookie(PlatformType.XHS));
                return;
            }
            verifying = false;
            if (notifyOnNotLoggedIn) {
                toast("尚未检测到登录态，请完成登录后再点完成");
            }
        });
    }

    private void handleQrSnapshot(String src, boolean expired, boolean scanned) {
        boolean hasSrc = src != null && !src.isEmpty();
        if (hasSrc && !src.equals(lastQrSrc)) {
            Bitmap bitmap = decodeQr(src);
            if (bitmap != null) {
                lastQrSrc = src;
                qrFailed = false;
                binding.ivQr.setImageBitmap(bitmap);
                binding.qrLoading.setVisibility(View.GONE);
                applyQrState(expired, scanned);
                return;
            }
        }
        if (hasSrc) {
            qrFailed = false;
            applyQrState(expired, scanned);
            return;
        }
        if (lastQrSrc.isEmpty() && !qrFailed
                && SystemClock.elapsedRealtime() - loadStartedAt > QR_TIMEOUT_MS) {
            showQrFailure();
        }
    }

    private void applyQrState(boolean expired, boolean scanned) {
        binding.qrLoading.setVisibility(View.GONE);
        binding.qrExpired.setVisibility(View.GONE);
        binding.qrScanned.setVisibility(View.GONE);
        if (expired) {
            binding.tvQrExpiredTitle.setText("二维码已失效");
            binding.tvQrExpiredHint.setText("点击刷新");
            binding.qrExpired.setVisibility(View.VISIBLE);
            binding.tvQrStatus.setText("二维码已失效");
            binding.tvQrSub.setText("点击上方二维码或下方按钮刷新");
        } else if (scanned) {
            binding.qrScanned.setVisibility(View.VISIBLE);
            binding.tvQrStatus.setText("已扫码，请在手机上确认");
            binding.tvQrSub.setText("在手机上确认后会自动完成登录");
        } else {
            binding.tvQrStatus.setText("请使用小红书 App 扫一扫");
            binding.tvQrSub.setText("打开小红书 App，点击首页左上角「扫一扫」");
        }
    }

    private void showQrFailure() {
        qrFailed = true;
        if (binding == null) {
            return;
        }
        binding.qrLoading.setVisibility(View.GONE);
        binding.tvQrExpiredTitle.setText("二维码已失效");
        binding.tvQrExpiredHint.setText("点击刷新");
        binding.qrExpired.setVisibility(View.VISIBLE);
        binding.qrScanned.setVisibility(View.GONE);
        binding.tvQrStatus.setText("未获取到二维码");
        binding.tvQrSub.setText("请检查网络后点击下方刷新重试");
        binding.btnRefreshQr.setText("刷新二维码");
    }

    private void showInitFailure(String detail) {
        verificationFailed = true;
        cleanupFailed = true;
        qrFailed = true;
        if (binding == null) {
            return;
        }
        binding.qrLoading.setVisibility(View.GONE);
        binding.tvQrExpiredTitle.setText("初始化失败");
        binding.tvQrExpiredHint.setText("点击重试");
        binding.qrExpired.setVisibility(View.VISIBLE);
        binding.qrScanned.setVisibility(View.GONE);
        binding.tvQrStatus.setText("登录页初始化失败");
        binding.tvQrSub.setText(detail + "，请点击下方按钮重新登录");
        binding.btnRefreshQr.setText("重新登录");
    }

    /** 登录动作已完成但保存/校验未通过：给出可重试的原生状态，而不是显示二维码失效。 */
    private void showVerifyFailure(String message) {
        verificationFailed = true;
        qrFailed = true;
        if (binding == null) {
            return;
        }
        binding.qrLoading.setVisibility(View.GONE);
        binding.tvQrExpiredTitle.setText("二维码已失效");
        binding.tvQrExpiredHint.setText("点击刷新");
        binding.qrExpired.setVisibility(View.VISIBLE);
        binding.qrScanned.setVisibility(View.GONE);
        binding.tvQrStatus.setText("登录状态校验未通过");
        binding.tvQrSub.setText(message == null || message.isEmpty()
                ? "请检查网络后点击下方按钮重新登录" : message);
        binding.btnRefreshQr.setText("重新登录");
    }

    private void refreshQr() {
        if (finishing || binding == null) {
            return;
        }
        if (cleanupFailed) {
            // 上次 WebView Cookie 清理未完成：重试必须先等待清理回调与 flush 完成再加载。
            clearSessionThenReload();
            return;
        }
        binding.btnRefreshQr.setText("刷新二维码");
        reload();
    }

    // ---------------------------------------------------------------------
    // 网页登录模式与完成按钮
    // ---------------------------------------------------------------------

    private void captureFromCookies() {
        if (verifying || saved || finishing) {
            return;
        }
        String cookie = bridge.collectCookie(PlatformType.XHS);
        if (!bridge.hasSession(PlatformType.XHS, cookie)) {
            toast("未检测到登录 Cookie，请先完成登录后再点完成");
            return;
        }
        verifying = false;
        verifyLoggedInState(cookie, true);
    }

    private void showHelpDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("登录帮助")
                .setMessage("1. 使用小红书 App 扫描二维码登录；\n"
                        + "2. 或点击「网页登录」，用手机号 / 微信完成登录；\n"
                        + "3. 也可以点击「粘贴 Cookie 登录」手动导入；\n"
                        + "4. 登录信息仅保存在本机，Cookie 不会跨平台发送。")
                .setPositiveButton("知道了", null)
                .show();
    }

    // ---------------------------------------------------------------------
    // 二维码与页面状态解析
    // ---------------------------------------------------------------------

    /** 把登录页里的二维码 data URL 解码为白底黑码的清晰位图。 */
    static Bitmap decodeQr(String dataUrl) {
        if (dataUrl == null) {
            return null;
        }
        int idx = dataUrl.indexOf("base64,");
        if (idx < 0) {
            return null;
        }
        try {
            byte[] bytes = Base64.decode(dataUrl.substring(idx + 7), Base64.DEFAULT);
            Bitmap raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (raw == null || raw.getWidth() <= 0 || raw.getHeight() <= 0) {
                return null;
            }
            int size = 640;
            int padding = 16;
            Bitmap output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);
            canvas.drawColor(Color.WHITE);
            Paint paint = new Paint();
            paint.setFilterBitmap(false);
            int target = size - padding * 2;
            float scale = Math.min(target / (float) raw.getWidth(), target / (float) raw.getHeight());
            int drawW = Math.round(raw.getWidth() * scale);
            int drawH = Math.round(raw.getHeight() * scale);
            int left = (size - drawW) / 2;
            int top = (size - drawH) / 2;
            canvas.drawBitmap(raw, null, new Rect(left, top, left + drawW, top + drawH), paint);
            raw.recycle();
            return output;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject decodeJsJson(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty() || "null".equals(text)) {
            return null;
        }
        try {
            Object value = new JSONTokener(text).nextValue();
            if (value instanceof String) {
                return new JSONObject((String) value);
            }
            if (value instanceof JSONObject) {
                return (JSONObject) value;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static boolean isXhsPage(String url) {
        return LoginWebSecurityPolicy.isXhsLoginPageUrl(url);
    }

    private static boolean isLoginPath(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("/login") || lower.contains("/signin");
    }

    // ---------------------------------------------------------------------
    // 登录确认与保存
    // ---------------------------------------------------------------------

    private void saveCookie(String cookie) {
        if (saved) {
            return;
        }
        if (!bridge.hasSession(PlatformType.XHS, cookie)) {
            // 登录态确认后 Cookie 可能尚未落到 WebView，下一轮继续读取。
            verifying = false;
            return;
        }
        saved = true;
        handler.removeCallbacks(pollRunnable);
        PlatformCookieRepository.SaveResult result =
                bridge.saveCapturedCookie(PlatformType.XHS, cookie);
        if (result.success) {
            toast(R.string.xhs_login_saved);
            setResult(RESULT_OK, new Intent());
            finishing = true;
            finish();
            return;
        }
        saved = false;
        verifying = false;
        showVerifyFailure(result.errorMessage);
        startPolling();
    }

    @VisibleForTesting
    public static String loginStateScript() {
        return LOGIN_STATE_JS;
    }

    @VisibleForTesting
    public static String qrSnapshotScript() {
        return JS_QR_SNAPSHOT;
    }

    @VisibleForTesting
    public static boolean isLoggedInProbeValue(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return "true".equals(trimmed) || "\"true\"".equals(trimmed);
    }

    // ---------------------------------------------------------------------
    // 手动粘贴 Cookie（保持格式校验 + 脱敏确认的业务层流程）
    // ---------------------------------------------------------------------

    @VisibleForTesting
    public void showManualDialog() {
        if (binding == null || isFinishing()) {
            return;
        }
        DialogImportCookieBinding input = DialogImportCookieBinding.inflate(getLayoutInflater());
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.xhs_login_manual_title)
                .setMessage(R.string.xhs_login_manual_hint)
                .setView(input.getRoot())
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.cookie_import_next, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String raw = input.cookieImportInput.getText() == null ? ""
                            : input.cookieImportInput.getText().toString();
                    CookieInputValidation validation = AccountServices.get(this)
                            .cookieRepository().validateInput(PlatformType.XHS, raw);
                    if (!validation.valid) {
                        input.cookieImportError.setText(validation.errorMessage);
                        input.cookieImportError.setVisibility(View.VISIBLE);
                        return;
                    }
                    // 兼容从浏览器直接复制的 Cookie: 前缀写法，再交给业务层规范化。
                    String normalized = PlatformCookieRepository.normalizeCookie(raw);
                    dialog.dismiss();
                    showManualConfirm(normalized, validation);
                }));
        manualDialog = dialog;
        dialog.show();
    }

    private void showManualConfirm(String normalizedCookie, CookieInputValidation validation) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.cookie_import_confirm_title,
                        getString(R.string.platform_xhs)))
                .setMessage(getString(R.string.cookie_import_confirm_message,
                        validation.maskedPreview))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.cookie_import_confirm_save, (d, which) -> {
                    PlatformCookieRepository.SaveResult result =
                            bridge.saveCapturedCookie(PlatformType.XHS, normalizedCookie);
                    if (result.success) {
                        toast(R.string.xhs_login_saved);
                        setResult(RESULT_OK, new Intent());
                        finishing = true;
                        finish();
                    } else {
                        toast(result.errorMessage);
                    }
                })
                .show();
    }

    @VisibleForTesting
    public AlertDialog getManualDialog() {
        return manualDialog;
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (binding != null && !saved && !finishing && pageLoaded) {
            startPolling();
        }
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(pollRunnable);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(pollRunnable);
        if (manualDialog != null) {
            manualDialog.dismiss();
            manualDialog = null;
        }
        if (binding != null) {
            binding.webView.stopLoading();
            binding.webView.destroy();
        }
        super.onDestroy();
    }
}