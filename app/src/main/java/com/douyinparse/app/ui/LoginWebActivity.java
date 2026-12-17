package com.douyinparse.app.ui;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.InputType;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.douyinparse.app.App;
import com.douyinparse.app.R;
import com.douyinparse.app.databinding.ActivityLoginBinding;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.util.CookieMask;
import com.douyinparse.app.util.Prefs;
import com.douyinparse.app.util.QrCodec;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONTokener;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 应用内登录抖音并抓取 Cookie。
 *
 * <p>抖音的手机版网页会把「登录」按钮指向 App scheme（snssdk1128://），WebView 直接跳转会变成错误页，
 * 所以这里默认用桌面版 UA（网页版扫码登录更稳定），并拦截非 http(s) 跳转；同时补上弹窗、DOM Storage、
 * 第三方 Cookie、加载失败提示与手动粘贴兜底。
 */
public class LoginWebActivity extends AppCompatActivity {

    /**
     * 短信登录直接进入验证码登录页，避免先落到抖音首页、还要用户自己找登录入口。
     * 手机 UA 下这个页面只展示验证码/密码登录，不会出现二维码。
     */
    private static final String HOME_SMS =
            "https://www.douyin.com/login_page?service=https%3A%2F%2Fwww.douyin.com";
    private static final String HOME_SSO = "https://sso.douyin.com/";
    /**
     * 抖音 Passport 的扫码登录页。直接用 get_qrcode 入口，避免在首页里再找「登录」按钮；
     * next 指回网页版首页，扫码确认后会带着登录态跳回。
     */
    private static final String HOME_QR =
            "https://sso.douyin.com/get_qrcode/?next=https%3A%2F%2Fwww.douyin.com%2F"
                    + "&aid=6383&service=https%3A%2F%2Fwww.douyin.com";
    /**
     * 抖音当前登录页的二维码不再挂在旧版固定类名上，而是 class 随机哈希（如 RhjdbXj8）的 img。
     * 因此优先扫描所有 data:image 大图，再兜底旧版选择器；二维码可能是 512×512，也可能是更小的旧图。
     */
    private static final String QR_READ_JS =
            "(function(){"
                    + "function isQr(i){var s=(i&&i.src)||'';"
                    + "return s.indexOf('data:image')===0&&i.complete&&i.naturalWidth>=200"
                    + "&&Math.abs(i.naturalWidth-i.naturalHeight)<=8;}"
                    + "function pick(d){"
                    + "var all=d.querySelectorAll('img'),best=null;"
                    + "for(var n=0;n<all.length;n++){var i=all[n];"
                    + "if(isQr(i)&&(!best||i.naturalWidth>best.naturalWidth)){best=i;}}"
                    + "if(best){return best;}"
                    + "return d.querySelector('.web-login-scan-code__content__qrcode-wrapper__qrcode');}"
                    + "var i=pick(document);"
                    + "if(!i){var fs=document.querySelectorAll('iframe');"
                    + "for(var n=0;n<fs.length;n++){try{var d=fs[n].contentDocument;"
                    + "if(d){i=pick(d);if(i){break;}}}catch(e){}}}"
                    + "if(!i||!i.src||!i.complete||!i.naturalWidth){return '';}"
                    + "var s=i.src;"
                    + "if(s.indexOf('data:image')===0){return s;}"
                    + "try{var c=document.createElement('canvas');"
                    + "c.width=i.naturalWidth;c.height=i.naturalHeight;"
                    + "c.getContext('2d').drawImage(i,0,0);"
                    + "return c.toDataURL('image/png');}catch(e){return '';}"
                    + "})();";
    private static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/130.0.0.0 Safari/537.36";
    private static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/130.0.0.0 Mobile Safari/537.36";

    private ActivityLoginBinding binding;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean saved;
    private String loadError;
    private WebView popupWeb;
    private AlertDialog manualDialog;
    private String lastQrData;
    private int qrMissCount;

    private final Runnable cookiePoll = new Runnable() {
        @Override
        public void run() {
            String cookie = collectCookie();
            if (hasSession(cookie)) {
                saveCookie(cookie);
                return;
            }
            if (Prefs.isDesktopUa(LoginWebActivity.this)) {
                pollQrCode();
            }
            refreshStatus();
            handler.postDelayed(this, 1200);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityLoginBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        if (savedInstanceState == null) {
            // 1.3.3 起登录页有独立的「扫码登录」入口；老用户升级后先默认落在扫码页。
            Prefs.applyQrDefaultOnce(this);
        }

        binding.loginToolbar.setNavigationOnClickListener(v -> finish());
        binding.loginToolbar.inflateMenu(R.menu.menu_login);
        binding.loginToolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_save) {
                saveFromCurrentPage();
                return true;
            }
            if (id == R.id.action_reset) {
                resetWebCookies();
                return true;
            }
            if (id == R.id.action_manual) {
                showManualDialog();
                return true;
            }
            if (id == R.id.action_diag) {
                copyDiagnostics();
                return true;
            }
            return false;
        });
        binding.loginRetry.setOnClickListener(v -> clearSessionThenReload());
        binding.btnLoginManual.setOnClickListener(v -> showManualDialog());
        binding.qrRefresh.setOnClickListener(v -> {
            lastQrData = null;
            qrMissCount = 0;
            reload();
        });

        binding.uaGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            boolean qrMode = checkedId == R.id.btn_ua_desktop;
            if (Prefs.isDesktopUa(this) == qrMode) {
                return;
            }
            Prefs.setDesktopUa(this, qrMode);
            applyUserAgent();
            toast(qrMode ? R.string.login_mode_qr_toast : R.string.login_mode_sms_toast);
            reload();
        });
        binding.uaGroup.check(Prefs.isDesktopUa(this) ? R.id.btn_ua_desktop : R.id.btn_ua_mobile);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(binding.loginWeb, true);

        WebSettings settings = binding.loginWeb.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        applyUserAgent();

        binding.loginWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                binding.loginProgress.setVisibility(View.GONE);
                refreshStatus();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    loadError = error.getErrorCode() + " " + error.getDescription();
                    binding.loginProgress.setVisibility(View.GONE);
                    binding.loginStatus.setText(getString(R.string.login_status_error, loadError));
                }
            }
        });

        binding.loginWeb.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                binding.loginProgress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                // 登录弹窗（window.open）在同一个 WebView 里打开，避免点按钮没反应
                WebView popup = new WebView(LoginWebActivity.this);
                popup.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                        loadInMain(request.getUrl().toString());
                        return true;
                    }
                });
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(1, 1);
                binding.webContainer.addView(popup, params);
                popupWeb = popup;
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                return true;
            }
        });

        if (savedInstanceState == null) {
            clearSessionThenReload();
        } else {
            reload();
        }
    }

    /**
     * 每次打开登录页都先清掉 WebView 的登录态，避免切号时直接回到上一个账号。
     * 只清 WebView，不清已保存的业务 Cookie；用户完成登录后会覆盖旧的。
     */
    private void clearSessionThenReload() {
        binding.loginProgress.setVisibility(View.VISIBLE);
        binding.loginStatus.setText(R.string.login_status_loading);
        // 严格平台隔离：只清理抖音相关域名/Domain/Path 的 Cookie，等待异步回调完成或超时后，
        // 才允许 flush/清缓存/reload；超时跳过 flush 并记录诊断，不报告完全成功。
        new DouyinCookieProvider().clearWebViewSession(result -> {
            if (binding == null || isFinishing() || isDestroyed()) {
                return;
            }
            if (!result.isCompleteSuccess()) {
                Log.w("LoginWeb", "cookie cleanup incomplete: status=" + result.status
                        + " state=" + result.diagnostic);
                loadError = "COOKIE_CLEANUP_" + result.status.name();
                binding.loginProgress.setVisibility(View.GONE);
                binding.loginStatus.setText(getString(R.string.login_status_cleanup_failed,
                        result.status.name()));
                toast(R.string.login_reset_incomplete);
                return;
            }
            binding.loginWeb.clearCache(true);
            binding.loginWeb.clearHistory();
            handler.post(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    reload();
                }
            });
        });
    }

    // ---- 导航 ----

    private boolean handleNavigation(Uri uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if ("http".equals(scheme) || "https".equals(scheme)) {
            if (uri.getHost() != null && uri.getHost().contains("douyin.com")) {
                return false;
            }
            // 第三方页面（如扫码授权）也用同一个 WebView 打开
            binding.loginWeb.loadUrl(uri.toString());
            return true;
        }
        if (Prefs.isDesktopUa(this)) {
            // 扫码模式只需要网页里的二维码，不能离开 App 去唤起抖音，否则页面流程会被打断。
            Log.i("LoginWeb", "Blocked scheme in QR mode: " + uri);
            return true;
        }
        if ("intent".equals(scheme)) {
            try {
                Intent intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                startActivity(intent);
            } catch (Exception ignored) {
                toast(R.string.login_blocked_scheme);
            }
            return true;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            toast(R.string.login_blocked_scheme);
        }
        return true;
    }

    private void loadInMain(String url) {
        if (url == null) {
            return;
        }
        if (popupWeb != null) {
            binding.webContainer.removeView(popupWeb);
            popupWeb.destroy();
            popupWeb = null;
        }
        binding.loginWeb.loadUrl(url);
    }

    private void reload() {
        loadError = null;
        binding.loginProgress.setVisibility(View.VISIBLE);
        binding.loginStatus.setText(R.string.login_status_loading);
        lastQrData = null;
        qrMissCount = 0;
        applyLoginModeUi();
        handler.removeCallbacks(cookiePoll);
        handler.postDelayed(cookiePoll, 1200);
        boolean qrMode = Prefs.isDesktopUa(this);
        binding.loginWeb.loadUrl(qrMode ? HOME_QR : HOME_SMS);
    }

    private void applyLoginModeUi() {
        boolean qrMode = Prefs.isDesktopUa(this);
        binding.qrPanel.setVisibility(qrMode ? View.VISIBLE : View.GONE);
        // 不再用 alpha=0 隐藏 WebView：部分机型会把不可见页面当成后台页，暂停渲染和
        // IntersectionObserver，二维码就一直不生成。二维码面板是不透明的，直接盖在网页上。
        binding.loginWeb.setAlpha(1f);
        applyUserAgent();
        if (qrMode) {
            binding.qrImage.setVisibility(View.INVISIBLE);
            binding.qrLoading.setVisibility(View.VISIBLE);
            binding.qrState.setText(R.string.login_qr_waiting);
        }
    }

    private void pollQrCode() {
        if (binding.qrPanel.getVisibility() != View.VISIBLE) {
            return;
        }
        binding.loginWeb.evaluateJavascript(QR_READ_JS, value -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            String src = jsString(value);
            if (src != null && src.startsWith("data:image")) {
                qrMissCount = 0;
                if (!src.equals(lastQrData)) {
                    lastQrData = src;
                    showQrImage(src);
                }
                return;
            }
            qrMissCount++;
            if (qrMissCount == 10) {
                binding.qrState.setText(R.string.login_qr_slow);
            }
        });
    }

    private void showQrImage(String dataUrl) {
        int comma = dataUrl.indexOf(',');
        if (comma < 0) {
            qrFailed();
            return;
        }
        try {
            byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
            Bitmap source = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (source == null) {
                qrFailed();
                return;
            }
            // 网页二维码只是内容载体：先解出真实内容，再由 App 重新画一张清晰的大图。
            String content = QrCodec.decode(source);
            Bitmap display = content == null ? null : QrCodec.render(content, QrCodec.DEFAULT_SIZE);
            if (display == null) {
                Log.w("LoginWeb", "QR decode failed, fallback to source image");
                display = source;
            } else {
                source.recycle();
            }
            binding.qrImage.setImageBitmap(display);
            binding.qrImage.setVisibility(View.VISIBLE);
            binding.qrLoading.setVisibility(View.GONE);
            binding.qrState.setText(R.string.login_qr_ready);
        } catch (IllegalArgumentException e) {
            qrFailed();
        }
    }

    private void qrFailed() {
        lastQrData = null;
        binding.qrImage.setVisibility(View.INVISIBLE);
        binding.qrLoading.setVisibility(View.GONE);
        binding.qrState.setText(R.string.login_qr_failed);
    }

    @VisibleForTesting
    public static String jsString(String raw) {
        if (raw == null || raw.isEmpty() || "null".equals(raw) || !raw.startsWith("\"")) {
            return null;
        }
        try {
            Object value = new JSONTokener(raw).nextValue();
            if (value instanceof String) {
                String text = (String) value;
                return text.isEmpty() ? null : text;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    @VisibleForTesting
    public static String qrReadScript() {
        return QR_READ_JS;
    }

    private void applyUserAgent() {
        WebSettings settings = binding.loginWeb.getSettings();
        settings.setUserAgentString(Prefs.isDesktopUa(this) ? UA_DESKTOP : UA_MOBILE);
    }

    // ---- Cookie ----

    private String collectCookie() {
        CookieManager manager = CookieManager.getInstance();
        Map<String, String> pairs = new LinkedHashMap<>();
        mergeCookie(pairs, manager.getCookie(HOME_SMS));
        mergeCookie(pairs, manager.getCookie(HOME_SSO));
        if (pairs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String pair : pairs.values()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(pair);
        }
        return sb.toString();
    }

    private static void mergeCookie(Map<String, String> target, String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return;
        }
        for (String part : cookie.split(";")) {
            String pair = part.trim();
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq > 0 ? pair.substring(0, eq).trim() : pair;
            String value = eq > 0 ? pair.substring(eq + 1).trim() : "";
            // 空值/已过期的 Cookie 不代表登录态。
            if (value.isEmpty()) {
                continue;
            }
            target.put(name, pair);
        }
    }

    private static boolean hasSession(String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return false;
        }
        for (String part : cookie.split(";")) {
            String pair = part.trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (!value.isEmpty() && ("sessionid".equals(name) || "sessionid_ss".equals(name))) {
                return true;
            }
        }
        return false;
    }

    private void saveFromCurrentPage() {
        String cookie = collectCookie();
        if (!hasSession(cookie)) {
            toast(R.string.login_failed);
            refreshStatus();
            return;
        }
        saveCookie(cookie);
    }

    private void saveCookie(String cookie) {
        if (saved) {
            return;
        }
        saved = true;
        handler.removeCallbacks(cookiePoll);
        CookieManager.getInstance().flush();
        if (!cookie.equals(Prefs.getCookie(this))) {
            Prefs.clearProfile(this);
        }
        Prefs.setCookie(this, cookie);
        App.api().setCookie(cookie);
        toast(R.string.login_manual_save);
        setResult(RESULT_OK);
        finish();
    }

    private void resetWebCookies() {
        // 严格平台隔离：不调用全局 removeAllCookies，按抖音域名/Path 清理并等待回调。
        new DouyinCookieProvider().clearWebViewSession(result -> {
            if (binding == null || isFinishing() || isDestroyed()) {
                return;
            }
            if (!result.isCompleteSuccess()) {
                Log.w("LoginWeb", "cookie reset incomplete: status=" + result.status
                        + " state=" + result.diagnostic);
                toast(R.string.login_reset_incomplete);
                return;
            }
            toast(R.string.login_reset_done);
            saved = false;
            reload();
        });
    }

    // ---- 状态与兜底 ----

    private void refreshStatus() {
        if (binding == null) {
            return;
        }
        String cookie = collectCookie();
        boolean logged = hasSession(cookie);
        if (logged) {
            binding.loginStatus.setText(R.string.login_status_ok);
        } else if (loadError != null) {
            binding.loginStatus.setText(getString(R.string.login_status_error, loadError));
        } else if (Prefs.isDesktopUa(this)) {
            binding.loginStatus.setText(R.string.login_status_qr_waiting);
        } else {
            binding.loginStatus.setText(R.string.login_status_sms_waiting);
        }
    }

    @VisibleForTesting
    public void showManualDialog() {
        String current = Prefs.getCookie(this);
        if (current == null || current.isEmpty()) {
            current = cookieFromClipboard();
        }
        EditText input = buildManualCookieInput(current);
        FrameLayout inputBox = new FrameLayout(this);
        inputBox.setPadding(dp(20), 0, dp(20), 0);
        inputBox.addView(input, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.login_manual_title)
                .setMessage(R.string.login_manual_hint)
                .setView(inputBox)
                .setNegativeButton(R.string.login_manual_cancel, null)
                .setPositiveButton(R.string.login_manual_action, null)
                .create();

        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String cookie = input.getText() == null ? "" : input.getText().toString().trim();
                    if (!hasSession(cookie)) {
                        toast(R.string.login_failed);
                        return;
                    }
                    saved = false;
                    saveCookie(cookie);
                    dialog.dismiss();
                }));
        manualDialog = dialog;
        dialog.show();

        Window window = dialog.getWindow();
        if (window != null) {
            // 键盘弹出时压缩对话框，而不是把底部「保存」顶出屏幕。
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    /**
     * 超长 Cookie 必须限制输入框行数并允许内部滚动，否则会把对话框撑得比屏幕还高，
     * 底部按钮被顶出可视区域（1.3.2 真机问题）。
     */
    @VisibleForTesting
    public EditText buildManualCookieInput(String current) {
        EditText input = new EditText(this);
        input.setId(R.id.manual_cookie_input);
        input.setHint(R.string.cookie_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(3);
        input.setMaxLines(5);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setVerticalScrollBarEnabled(true);
        input.setScrollBarStyle(View.SCROLLBARS_INSIDE_INSET);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        input.setTypeface(Typeface.MONOSPACE);
        input.setPadding(dp(8), dp(6), dp(8), dp(6));
        if (current != null && !current.isEmpty()) {
            input.setText(current);
            // 让用户先看到 Cookie 开头（sessionid 通常在最前面），而不是直接滚到末尾。
            input.setSelection(0);
        }
        return input;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @VisibleForTesting
    public AlertDialog getManualDialog() {
        return manualDialog;
    }

    private String cookieFromClipboard() {
        ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null || !manager.hasPrimaryClip() || manager.getPrimaryClip() == null
                || manager.getPrimaryClip().getItemCount() == 0) {
            return null;
        }
        CharSequence text = manager.getPrimaryClip().getItemAt(0).coerceToText(this);
        if (text == null) {
            return null;
        }
        String value = text.toString().trim();
        return value.contains("sessionid=") ? value : null;
    }

    private void copyDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("UA: ").append(binding.loginWeb.getSettings().getUserAgentString()).append('\n');
        sb.append("URL: ").append(binding.loginWeb.getUrl()).append('\n');
        sb.append("Title: ").append(binding.loginWeb.getTitle()).append('\n');
        sb.append("Cookie: ").append(CookieMask.forDiagnostics(collectCookie())).append('\n');
        sb.append("Error: ").append(loadError == null ? "(无)" : loadError).append('\n');
        sb.append("WebView: ");
        try {
            android.content.pm.PackageInfo info = WebView.getCurrentWebViewPackage();
            sb.append(info == null ? "(未知)" : info.packageName + " " + info.versionName);
        } catch (Exception e) {
            sb.append("(读取失败)");
        }
        ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager != null) {
            manager.setPrimaryClip(ClipData.newPlainText("douyin-login-diagnostics", sb.toString()));
            toast(R.string.login_diag_copied);
        }
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(cookiePoll);
        if (manualDialog != null) {
            manualDialog.dismiss();
            manualDialog = null;
        }
        if (popupWeb != null) {
            popupWeb.destroy();
            popupWeb = null;
        }
        if (binding != null) {
            binding.loginWeb.destroy();
        }
        super.onDestroy();
    }
}