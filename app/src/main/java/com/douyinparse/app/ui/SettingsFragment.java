package com.douyinparse.app.ui;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.bumptech.glide.Glide;
import com.douyinparse.app.App;
import com.douyinparse.app.BuildConfig;
import com.douyinparse.app.R;
import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.databinding.FragmentSettingsBinding;
import com.douyinparse.app.util.CookieMask;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsFragment extends Fragment {

    public interface CookieValidator {
        DouyinApi.SelfProfile validate(String cookie) throws Exception;
    }

    private enum CookieState {MISSING, PENDING, CHECKING, VALID, INVALID}

    private static final long VALID_CACHE_TTL_MS = 5 * 60 * 1000L;
    private static final long INVALID_CACHE_TTL_MS = 30 * 1000L;

    private FragmentSettingsBinding b;
    private ActivityResultLauncher<Intent> loginLauncher;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private CookieValidator validator = cookie -> {
        App.api().setCookie(cookie);
        return App.api().getSelfProfile();
    };

    private final XhsCookieProvider xhsCookieProvider = new XhsCookieProvider();
    private String rawCookie = "";
    private String checkingCookie;
    private CookieState cookieState = CookieState.MISSING;
    private int validationVersion;
    private String validatedCookie;
    private CookieState validatedState;
    private long validatedAt;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loginLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (isAdded() && result.getResultCode() == android.app.Activity.RESULT_OK) {
                        loadCookie(true);
                    }
                });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        b = FragmentSettingsBinding.inflate(inflater, container, false);
        return b.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ScreenInsets.appendBottomInset(b.getRoot());

        b.aboutVersion.setText(BuildConfig.VERSION_NAME);
        b.btnCookieSave.setOnClickListener(v -> saveCookie());
        b.btnCookieClear.setOnClickListener(v -> clearCookie());
        b.btnCookiePaste.setOnClickListener(v -> pasteCookie());
        b.btnLogin.setOnClickListener(v ->
                loginLauncher.launch(new Intent(requireContext(), LoginWebActivity.class)));
        b.rowCookieTutorial.setOnClickListener(v ->
                startActivity(new Intent(requireContext(), CookieTutorialActivity.class)));
        b.btnXhsCookiePaste.setOnClickListener(v -> saveXhsCookieFromClipboard());
        b.btnXhsCookieClear.setOnClickListener(v -> clearXhsCookie());

        b.switchAutoClip.setChecked(Prefs.isAutoClipboard(requireContext()));
        b.switchAutoClip.setOnCheckedChangeListener((button, checked) ->
                Prefs.setAutoClipboard(requireContext(), checked));

        b.rowDisclaimer.setOnClickListener(v -> new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_disclaimer_title)
                .setMessage(R.string.settings_disclaimer)
                .setPositiveButton(R.string.close, null)
                .show());

        loadCookie(false);
        renderXhsCookie();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (b != null) {
            loadCookie(false);
            renderXhsCookie();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && b != null) {
            loadCookie(false);
            renderXhsCookie();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        validationVersion++;
        b = null;
    }

    /** 测试时替换网络层，避免 Robolectric 访问真实抖音接口。 */
    @VisibleForTesting
    public void setCookieValidatorForTest(CookieValidator validator) {
        this.validator = validator;
    }

    private void loadCookie(boolean forceRevalidate) {
        if (b == null) {
            return;
        }
        String cookie = Prefs.getCookie(requireContext());
        rawCookie = cookie == null ? "" : cookie.trim();
        if (rawCookie.isEmpty()) {
            checkingCookie = null;
            clearValidationCache();
            setState(CookieState.MISSING);
            return;
        }
        if (rawCookie.equals(checkingCookie) && cookieState == CookieState.CHECKING) {
            renderCookieUi();
            return;
        }
        if (!forceRevalidate && isValidationCacheFresh(rawCookie)) {
            setState(validatedState);
            return;
        }
        validateCookie(rawCookie);
    }

    private boolean isValidationCacheFresh(String cookie) {
        if (validatedState == null || validatedCookie == null
                || !validatedCookie.equals(cookie) || validatedAt <= 0L) {
            return false;
        }
        long ttl = validatedState == CookieState.VALID
                ? VALID_CACHE_TTL_MS : INVALID_CACHE_TTL_MS;
        return System.currentTimeMillis() - validatedAt < ttl;
    }

    private void clearValidationCache() {
        validatedCookie = null;
        validatedState = null;
        validatedAt = 0L;
    }

    private void validateCookie(String cookie) {
        if (b == null || cookie == null || cookie.trim().isEmpty()) {
            return;
        }
        final String target = cookie.trim();
        final int version = ++validationVersion;
        checkingCookie = target;
        setState(CookieState.CHECKING);

        io.execute(() -> {
            DouyinApi.SelfProfile profile = null;
            try {
                profile = validator.validate(target);
            } catch (Exception ignored) {
            }
            final DouyinApi.SelfProfile result = profile;
            if (!isAdded()) {
                return;
            }
            requireActivity().runOnUiThread(() -> {
                if (b == null || version != validationVersion || !target.equals(rawCookie)) {
                    return;
                }
                checkingCookie = null;
                CookieState resultState = result != null ? CookieState.VALID : CookieState.INVALID;
                validatedCookie = target;
                validatedState = resultState;
                validatedAt = System.currentTimeMillis();
                if (result != null) {
                    String nickname = result.nickname == null ? "" : result.nickname;
                    String avatar = result.avatarUrl == null ? "" : result.avatarUrl;
                    if (!nickname.isEmpty() || !avatar.isEmpty()) {
                        Prefs.setProfile(requireContext(), nickname, avatar);
                    }
                }
                setState(resultState);
            });
        });
    }

    private void setState(CookieState state) {
        cookieState = state;
        renderCookieUi();
    }

    private void renderCookieUi() {
        if (b == null) {
            return;
        }
        switch (cookieState) {
            case CHECKING:
                b.cookieStatus.setText(R.string.cookie_status_checking);
                b.cookieStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand));
                b.cookieStatus.setBackgroundResource(R.drawable.bg_pill_brand);
                break;
            case VALID:
                b.cookieStatus.setText(R.string.cookie_status_short_ok);
                b.cookieStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.cyan));
                b.cookieStatus.setBackgroundResource(R.drawable.bg_pill_ok);
                break;
            case INVALID:
                b.cookieStatus.setText(R.string.cookie_status_invalid);
                b.cookieStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.danger));
                b.cookieStatus.setBackgroundResource(R.drawable.bg_pill_warn);
                break;
            case PENDING:
                b.cookieStatus.setText(R.string.cookie_status_pending);
                b.cookieStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand));
                b.cookieStatus.setBackgroundResource(R.drawable.bg_pill_brand);
                break;
            case MISSING:
            default:
                b.cookieStatus.setText(R.string.cookie_status_short_missing);
                b.cookieStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.warn));
                b.cookieStatus.setBackgroundResource(R.drawable.bg_pill_warn);
                break;
        }

        b.btnLogin.setText(cookieState == CookieState.MISSING
                ? R.string.login_get_cookie : R.string.account_relogin);
        String preview = CookieMask.preview(rawCookie);
        b.cookiePreview.setText(preview.isEmpty()
                ? getString(R.string.cookie_preview_empty) : preview);
        b.cookiePreviewHint.setText(cookieState == CookieState.PENDING
                ? R.string.cookie_preview_pending : R.string.cookie_preview_hint);
        renderAccount();
    }

    private void renderAccount() {
        if (b == null) {
            return;
        }
        String nickname = Prefs.getNickname(requireContext());
        String avatar = Prefs.getAvatar(requireContext());
        boolean showAccount = cookieState == CookieState.VALID
                || (cookieState == CookieState.CHECKING && !nickname.isEmpty());
        String display;
        if (showAccount) {
            display = nickname.isEmpty() ? getString(R.string.account_logged_in_name) : nickname;
        } else {
            display = getString(R.string.account_not_logged_in);
        }
        b.accountName.setText(display);
        b.accountAvatarFallback.setText(display.isEmpty() ? "未" : display.substring(0, 1));

        b.accountSub.setText(cookieState == CookieState.INVALID
                ? R.string.cookie_invalid_hint
                : cookieState == CookieState.CHECKING
                ? R.string.cookie_checking_hint
                : cookieState == CookieState.VALID
                ? R.string.account_hint_logged
                : cookieState == CookieState.PENDING
                ? R.string.cookie_pending_hint
                : R.string.account_hint);

        if (showAccount && !avatar.isEmpty()) {
            b.accountAvatar.setVisibility(View.VISIBLE);
            Glide.with(this).load(avatar).circleCrop().into(b.accountAvatar);
        } else {
            b.accountAvatar.setVisibility(View.GONE);
        }
        b.accountAvatarFallback.setVisibility(View.VISIBLE);
    }

    private void clearCookie() {
        validationVersion++;
        checkingCookie = null;
        rawCookie = "";
        clearValidationCache();
        // 平台隔离清理：只清理抖音 Cookie 与资料，不触碰小红书存储，也不调用 WebView 全局 Cookie 清理。
        DouyinCookieProvider provider = new DouyinCookieProvider();
        provider.clearCookie(requireContext());
        Prefs.clearProfile(requireContext());
        App.api().setCookie("");
        setState(CookieState.MISSING);
        toast(getString(R.string.cookie_cleared));
    }

    private void saveCookie() {
        if (b == null) {
            return;
        }
        String cookie = rawCookie == null ? "" : rawCookie.trim();
        if (cookie.isEmpty()) {
            toast(getString(R.string.cookie_empty));
            return;
        }
        String before = Prefs.getCookie(requireContext());
        if (!cookie.equals(before)) {
            Prefs.clearProfile(requireContext());
        }
        rawCookie = cookie;
        Prefs.setCookie(requireContext(), cookie);
        App.api().setCookie(cookie);
        clearValidationCache();
        toast(getString(R.string.cookie_saved));
        validateCookie(cookie);
    }

    private void pasteCookie() {
        ClipboardManager manager = (ClipboardManager) requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null || !manager.hasPrimaryClip() || manager.getPrimaryClip() == null
                || manager.getPrimaryClip().getItemCount() == 0) {
            toast(getString(R.string.cookie_empty));
            return;
        }
        CharSequence text = manager.getPrimaryClip().getItemAt(0).coerceToText(requireContext());
        if (text == null || text.toString().trim().isEmpty()) {
            toast(getString(R.string.cookie_empty));
            return;
        }
        rawCookie = text.toString().trim();
        validationVersion++;
        checkingCookie = null;
        setState(CookieState.PENDING);
        toast(getString(R.string.cookie_pasted));
    }


    private void renderXhsCookie() {
        if (b == null) {
            return;
        }
        String cookie = xhsCookieProvider.getCookie(requireContext());
        cookie = cookie == null ? "" : cookie.trim();
        boolean saved = !cookie.isEmpty();
        b.xhsCookieStatus.setText(saved
                ? R.string.xhs_cookie_status_saved : R.string.xhs_cookie_status_missing);
        b.xhsCookieStatus.setTextColor(ContextCompat.getColor(requireContext(),
                saved ? R.color.cyan : R.color.warn));
        b.xhsCookieStatus.setBackgroundResource(saved
                ? R.drawable.bg_pill_ok : R.drawable.bg_pill_warn);
        String preview = CookieMask.preview(cookie);
        b.xhsCookiePreview.setText(preview.isEmpty()
                ? getString(R.string.cookie_preview_empty) : preview);
    }

    private void saveXhsCookieFromClipboard() {
        ClipboardManager manager = (ClipboardManager) requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null || !manager.hasPrimaryClip() || manager.getPrimaryClip() == null
                || manager.getPrimaryClip().getItemCount() == 0) {
            toast(getString(R.string.xhs_cookie_empty));
            return;
        }
        CharSequence text = manager.getPrimaryClip().getItemAt(0).coerceToText(requireContext());
        String cookie = text == null ? "" : text.toString().trim();
        if (cookie.isEmpty()) {
            toast(getString(R.string.xhs_cookie_empty));
            return;
        }
        xhsCookieProvider.saveCookie(requireContext(), cookie);
        renderXhsCookie();
        toast(getString(R.string.xhs_cookie_saved));
    }

    private void clearXhsCookie() {
        xhsCookieProvider.clearCookie(requireContext());
        renderXhsCookie();
        toast(getString(R.string.xhs_cookie_cleared));
    }

    private void toast(String text) {
        if (isAdded()) {
            Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
        }
    }
}