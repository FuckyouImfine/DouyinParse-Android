package com.douyinparse.app.ui;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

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
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.databinding.ActivityXhsLoginBinding;
import com.douyinparse.app.databinding.DialogImportCookieBinding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Locale;

/**
 * 小红书独立网页登录：WebView 内扫码/网页登录，检测到 web_session 后经业务桥保存。
 * 登录页只清理小红书域名下的 WebView Cookie（等待异步回调 + flush），不触碰抖音。
 */
public class XhsLoginWebActivity extends AppCompatActivity {

    private static final String UA_DESKTOP =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";
    private static final String LOGIN_URL = "https://www.xiaohongshu.com/";
    private static final long POLL_INTERVAL_MS = 1200L;
    /**
     * 小红书会给未登录访客也写入 web_session（访客态 Cookie），因此不能仅凭存在
     * web_session 就自动保存退出；必须确认页面 __INITIAL_STATE__.user.loggedIn === true。
     */
    private static final String LOGIN_STATE_JS =
            "(function(){try{var s=window.__INITIAL_STATE__;"
                    + "return !!(s&&s.user&&s.user.loggedIn===true);}"
                    + "catch(e){return false;}})()";

    private ActivityXhsLoginBinding binding;
    private WebLoginCookieBridge bridge;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean saved;
    private boolean loginConfirmed;
    private String loadError;
    private AlertDialog manualDialog;

    private final Runnable cookiePoll = new Runnable() {
        @Override
        public void run() {
            if (binding == null || saved) {
                return;
            }
            String cookie = bridge.collectCookie(PlatformType.XHS);
            if (bridge.hasSession(PlatformType.XHS, cookie)) {
                verifyLoggedInState(cookie);
                return;
            }
            refreshStatus();
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    private void verifyLoggedInState(String cookie) {
        if (binding == null || saved) {
            return;
        }
        binding.xhsLoginWeb.evaluateJavascript(LOGIN_STATE_JS, value -> {
            if (binding == null || saved) {
                return;
            }
            if (isLoggedInProbeValue(value)) {
                // 登录确认后重新读取最新 Cookie，避免保存确认前捕获的访客态 web_session。
                loginConfirmed = true;
                saveCookie(bridge.collectCookie(PlatformType.XHS));
                return;
            }
            // 访客态 web_session 不视为登录成功，继续等待用户扫码/登录。
            refreshStatus();
            handler.postDelayed(cookiePoll, POLL_INTERVAL_MS);
        });
    }

    @VisibleForTesting
    public static String loginStateScript() {
        return LOGIN_STATE_JS;
    }

    @VisibleForTesting
    public static boolean isLoggedInProbeValue(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return "true".equals(trimmed) || "\"true\"".equals(trimmed);
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityXhsLoginBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        bridge = AccountServices.get(this).webLoginCookieBridge();
        GlassBlur.applyToBackground(binding.xhsLoginAurora, 22f);

        ViewCompat.setOnApplyWindowInsetsListener(binding.xhsLoginShell, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        binding.xhsLoginToolbar.setNavigationOnClickListener(v -> finish());
        binding.xhsLoginRetry.setOnClickListener(v -> clearSessionThenReload());
        binding.xhsLoginManual.setOnClickListener(v -> showManualDialog());

        bridge.prepareWebViewCookies(binding.xhsLoginWeb);
        WebSettings settings = binding.xhsLoginWeb.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString(UA_DESKTOP);

        binding.xhsLoginWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (binding == null) {
                    return;
                }
                binding.xhsLoginProgress.setVisibility(View.GONE);
                refreshStatus();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame() && binding != null) {
                    loadError = error.getErrorCode() + " " + error.getDescription();
                    binding.xhsLoginProgress.setVisibility(View.GONE);
                    binding.xhsLoginStatus.setText(getString(R.string.xhs_login_status_error, loadError));
                }
            }
        });
        binding.xhsLoginWeb.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (binding != null) {
                    binding.xhsLoginProgress.setVisibility(
                            newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
            }
        });

        if (savedInstanceState == null) {
            clearSessionThenReload();
        } else {
            reload();
        }
    }

    private boolean handleNavigation(Uri uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (host.equals("xiaohongshu.com") || host.endsWith(".xiaohongshu.com")) {
                return false;
            }
            toast(R.string.login_blocked_scheme);
            return true;
        }
        toast(R.string.login_blocked_scheme);
        return true;
    }

    private void clearSessionThenReload() {
        binding.xhsLoginProgress.setVisibility(View.VISIBLE);
        binding.xhsLoginStatus.setText(R.string.xhs_login_status_loading);
        bridge.clearWebViewSession(PlatformType.XHS, result -> runOnUiThread(() -> {
            if (binding == null || isFinishing() || isDestroyed()) {
                return;
            }
            if (result == null || !result.isCompleteSuccess()) {
                String status = result == null ? "NO_RESULT" : result.status.name();
                loadError = "COOKIE_CLEANUP_" + status;
                binding.xhsLoginProgress.setVisibility(View.GONE);
                binding.xhsLoginStatus.setText(getString(
                        R.string.login_status_cleanup_failed, status));
                toast(R.string.login_reset_incomplete);
                return;
            }
            binding.xhsLoginWeb.clearCache(true);
            binding.xhsLoginWeb.clearHistory();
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
        binding.xhsLoginProgress.setVisibility(View.VISIBLE);
        binding.xhsLoginStatus.setText(R.string.xhs_login_status_loading);
        handler.removeCallbacks(cookiePoll);
        handler.postDelayed(cookiePoll, POLL_INTERVAL_MS);
        binding.xhsLoginWeb.loadUrl(LOGIN_URL);
    }

    private void refreshStatus() {
        if (binding == null) {
            return;
        }
        if (loginConfirmed) {
            binding.xhsLoginStatus.setText(R.string.xhs_login_status_ok);
        } else if (loadError != null) {
            binding.xhsLoginStatus.setText(getString(R.string.xhs_login_status_error, loadError));
        } else {
            binding.xhsLoginStatus.setText(R.string.xhs_login_status_waiting);
        }
    }

    private void saveCookie(String cookie) {
        if (saved) {
            return;
        }
        if (!bridge.hasSession(PlatformType.XHS, cookie)) {
            // 登录态确认后 Cookie 可能尚未落到 WebView，下一轮继续读取。
            handler.postDelayed(cookiePoll, POLL_INTERVAL_MS);
            return;
        }
        saved = true;
        handler.removeCallbacks(cookiePoll);
        PlatformCookieRepository.SaveResult result =
                bridge.saveCapturedCookie(PlatformType.XHS, cookie);
        if (result.success) {
            toast(R.string.xhs_login_saved);
            setResult(RESULT_OK, new Intent());
            finish();
            return;
        }
        saved = false;
        loadError = "SAVE_FAILED";
        binding.xhsLoginStatus.setText(result.errorMessage);
        handler.postDelayed(cookiePoll, POLL_INTERVAL_MS);
    }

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
                    String normalized = PlatformCookieRepository.normalizeCookie(raw);
                    dialog.dismiss();
                    showManualConfirm(normalized, validation);
                }));
        Window window = dialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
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
    protected void onDestroy() {
        handler.removeCallbacks(cookiePoll);
        if (manualDialog != null) {
            manualDialog.dismiss();
            manualDialog = null;
        }
        if (binding != null) {
            binding.xhsLoginWeb.destroy();
        }
        super.onDestroy();
    }
}