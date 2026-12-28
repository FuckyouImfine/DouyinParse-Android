package com.douyinparse.app.ui;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.douyinparse.app.R;
import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.account.CookieInputValidation;
import com.douyinparse.app.account.CookieSnapshot;
import com.douyinparse.app.account.CookieStatus;
import com.douyinparse.app.account.CookieValidationService;
import com.douyinparse.app.account.PlatformCookieRepository;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.databinding.ActivityCookieCenterBinding;
import com.douyinparse.app.databinding.DialogImportCookieBinding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * Cookie 管理页面：统一页面 + 平台隔离。
 * 所有状态读取/写入/检测均经 AccountServices 业务层，Activity 不直接访问 SharedPreferences、
 * CookieManager 或网络客户端；保存前确认、清除二次确认、快速点击防重。
 */
public class CookieCenterActivity extends AppCompatActivity {

    public static final String EXTRA_PLATFORM = "platform";

    private ActivityCookieCenterBinding binding;
    private PlatformType selectedPlatform = PlatformType.DOUYIN;
    private boolean busy;
    private String busyMessage = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        selectedPlatform = parsePlatform(getIntent());
        binding = ActivityCookieCenterBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        GlassBlur.applyToBackground(binding.cookieCenterAurora, 22f);

        ViewCompat.setOnApplyWindowInsetsListener(binding.cookieCenterShell, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        binding.cookieCenterToolbar.setNavigationOnClickListener(v -> finish());
        binding.cookiePlatformGroup.check(tabIdFor(selectedPlatform));
        binding.cookiePlatformGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            PlatformType target = platformForTabId(checkedId);
            if (target == selectedPlatform) {
                return;
            }
            if (busy) {
                // 忙碌时禁止切换平台，避免状态串台。
                group.check(tabIdFor(selectedPlatform));
                return;
            }
            selectedPlatform = target;
            render();
        });
        binding.cookieBtnImport.setOnClickListener(v -> showImportDialog());
        binding.cookieBtnValidate.setOnClickListener(v -> validateCurrent());
        binding.cookieBtnClear.setOnClickListener(v -> confirmClearCurrent());
        render();
    }

    private static int tabIdFor(PlatformType platform) {
        if (platform == PlatformType.XHS) {
            return R.id.btn_cookie_tab_xhs;
        }
        if (platform == PlatformType.KUAISHOU) {
            return R.id.btn_cookie_tab_kuaishou;
        }
        return R.id.btn_cookie_tab_douyin;
    }

    private static PlatformType platformForTabId(int checkedId) {
        if (checkedId == R.id.btn_cookie_tab_xhs) {
            return PlatformType.XHS;
        }
        if (checkedId == R.id.btn_cookie_tab_kuaishou) {
            return PlatformType.KUAISHOU;
        }
        return PlatformType.DOUYIN;
    }

    private static int platformNameRes(PlatformType platform) {
        if (platform == PlatformType.XHS) {
            return R.string.platform_xhs;
        }
        if (platform == PlatformType.KUAISHOU) {
            return R.string.platform_kuaishou;
        }
        return R.string.platform_douyin;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (binding != null) {
            render();
        }
    }

    private static PlatformType parsePlatform(Intent intent) {
        String id = intent == null ? null : intent.getStringExtra(EXTRA_PLATFORM);
        if (PlatformType.XHS.id.equals(id)) {
            return PlatformType.XHS;
        }
        if (PlatformType.KUAISHOU.id.equals(id)) {
            return PlatformType.KUAISHOU;
        }
        return PlatformType.DOUYIN;
    }

    private PlatformCookieRepository repository() {
        return AccountServices.get(this).cookieRepository();
    }

    private String platformName() {
        return getString(platformNameRes(selectedPlatform));
    }

    private String platformName(PlatformType platform) {
        return getString(platformNameRes(platform));
    }

    @VisibleForTesting
    public void refreshStateForTest() {
        render();
    }

    private void render() {
        if (binding == null) {
            return;
        }
        boolean kuaishou = selectedPlatform == PlatformType.KUAISHOU;
        CookieSnapshot snapshot = repository().snapshot(selectedPlatform);

        int badgeRes = selectedPlatform == PlatformType.XHS
                ? R.drawable.platform_xhs
                : (kuaishou ? R.drawable.platform_kuaishou : R.drawable.platform_douyin);
        binding.cookiePlatformBadge.setImageResource(badgeRes);
        binding.cookiePlatformBadge.setContentDescription(platformName());
        binding.cookiePlatformName.setText(platformName());
        binding.cookiePlatformSubtitle.setText(kuaishou
                ? "独立存储 · 本地校验" : "独立存储 · 独立检测");
        binding.cookieIsolationNote.setText(getString(
                R.string.cookie_platform_isolation, platformName()));

        String statusOverride = "";
        if (kuaishou) {
            if (snapshot.status == CookieStatus.VALID) {
                statusOverride = getString(R.string.kuaishou_cookie_status_local_valid);
            } else if (snapshot.status == CookieStatus.INVALID) {
                statusOverride = getString(R.string.kuaishou_cookie_status_invalid);
            }
        }
        CookieUiText.apply(binding.cookiePlatformStatus, snapshot.status, statusOverride);
        binding.cookieValueConfig.setText(snapshot.configured
                ? R.string.cookie_configured : R.string.cookie_not_configured);

        String updated = CookieUiText.formatTime(snapshot.updatedAt);
        binding.cookieValueUpdated.setText(updated.isEmpty()
                ? getString(R.string.cookie_time_unrecorded) : updated);

        String validated = CookieUiText.formatTime(snapshot.lastValidatedAt);
        if (!snapshot.configured) {
            binding.cookieValueValidated.setText(R.string.cookie_never_validated);
            binding.cookieValueResult.setText(R.string.cookie_result_none);
        } else if (snapshot.lastValidatedAt <= 0L) {
            binding.cookieValueValidated.setText(R.string.cookie_never_validated);
            binding.cookieValueResult.setText(R.string.cookie_state_unverified);
        } else {
            binding.cookieValueValidated.setText(validated);
            binding.cookieValueResult.setText(statusOverride.isEmpty()
                    ? CookieUiText.label(this, snapshot.status) : statusOverride);
        }

        binding.cookieValuePreview.setText(snapshot.configured
                ? snapshot.maskedPreview : getString(R.string.cookie_empty_summary));

        String reason = snapshot.reason == null ? "" : snapshot.reason.trim();
        if (snapshot.configured && !reason.isEmpty()) {
            binding.cookieValueReason.setText(reason);
            binding.cookieValueReason.setVisibility(View.VISIBLE);
        } else if (kuaishou) {
            binding.cookieValueReason.setText(R.string.kuaishou_cookie_validate_hint);
            binding.cookieValueReason.setVisibility(View.VISIBLE);
        } else if (snapshot.configured && snapshot.status == CookieStatus.UNVERIFIED) {
            binding.cookieValueReason.setText("已保存 Cookie，尚未进行有效性检测。");
            binding.cookieValueReason.setVisibility(View.VISIBLE);
        } else {
            binding.cookieValueReason.setVisibility(View.GONE);
            binding.cookieValueReason.setText("");
        }

        binding.cookieBtnImport.setText(snapshot.configured
                ? R.string.cookie_btn_update : R.string.cookie_btn_import);
        binding.cookieBtnImport.setEnabled(!busy);
        binding.cookieBtnValidate.setEnabled(!busy && snapshot.configured);
        binding.cookieBtnClear.setEnabled(!busy && snapshot.configured);
        binding.cookiePlatformGroup.setEnabled(!busy);
        binding.btnCookieTabDouyin.setEnabled(!busy);
        binding.btnCookieTabXhs.setEnabled(!busy);
        binding.btnCookieTabKuaishou.setEnabled(!busy);

        if (busy) {
            binding.cookieBusyRow.setVisibility(View.VISIBLE);
            binding.cookieBusyText.setText(busyMessage);
        } else {
            binding.cookieBusyRow.setVisibility(View.GONE);
            binding.cookieBusyText.setText("");
        }

        if (snapshot.configured) {
            binding.cookieValueConfig.setTextColor(ContextCompat.getColor(this, R.color.ink));
        } else {
            binding.cookieValueConfig.setTextColor(ContextCompat.getColor(this, R.color.ink_3));
        }
    }

    private void setBusy(boolean value, String message) {
        busy = value;
        busyMessage = message == null ? "" : message;
        render();
    }

    private void validateCurrent() {
        if (busy) {
            toast(R.string.cookie_validation_busy);
            return;
        }
        CookieSnapshot snapshot = repository().snapshot(selectedPlatform);
        if (!snapshot.configured) {
            toast(R.string.cookie_not_configured);
            return;
        }
        final PlatformType platform = selectedPlatform;
        setBusy(true, getString(platform == PlatformType.KUAISHOU
                ? R.string.kuaishou_cookie_validating : R.string.cookie_validating));
        CookieValidationService.StartResult start = AccountServices.get(this)
                .validationService().validate(platform, result -> runOnUiThread(() -> {
                    if (binding == null || isFinishing() || isDestroyed()) {
                        return;
                    }
                    busy = false;
                    busyMessage = "";
                    render();
                    if (result == null) {
                        return;
                    }
                    if (result.status == CookieStatus.NETWORK_UNAVAILABLE) {
                        toast(R.string.cookie_state_network_unavailable);
                    } else if (result.status == CookieStatus.INVALID) {
                        if (platform == PlatformType.KUAISHOU && !TextUtils.isEmpty(result.reason)) {
                            toast(result.reason);
                        } else {
                            toast(R.string.cookie_state_invalid);
                        }
                    } else if (result.status == CookieStatus.VALID) {
                        toast(platform == PlatformType.KUAISHOU
                                ? R.string.kuaishou_cookie_local_valid
                                : R.string.cookie_state_valid);
                    } else if (result.status == CookieStatus.FAILED_UNKNOWN) {
                        toast(R.string.cookie_state_failed_unknown);
                    }
                }));
        if (start == CookieValidationService.StartResult.BUSY) {
            setBusy(false, "");
            toast(R.string.cookie_validation_busy);
        } else if (start == CookieValidationService.StartResult.NOT_CONFIGURED) {
            setBusy(false, "");
            toast(R.string.cookie_not_configured);
        } else if (start != CookieValidationService.StartResult.STARTED) {
            setBusy(false, "");
            toast(R.string.cookie_state_failed_unknown);
        }
    }

    private void confirmClearCurrent() {
        if (busy) {
            return;
        }
        final PlatformType platform = selectedPlatform;
        final String name = platformName();
        if (!repository().snapshot(platform).configured) {
            return;
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.cookie_clear_title, name))
                .setMessage(getString(R.string.cookie_clear_message, name))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.cookie_clear_confirm,
                        (d, which) -> performClear(platform))
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setTextColor(ContextCompat.getColor(this, R.color.danger)));
        dialog.show();
    }

    private void performClear(PlatformType platform) {
        if (busy) {
            return;
        }
        AccountServices services = AccountServices.get(this);
        services.validationService().invalidate(platform);
        setBusy(true, getString(R.string.cookie_btn_clearing));
        services.accountStatusRepository().logout(platform, result -> runOnUiThread(() -> {
            if (binding == null || isFinishing() || isDestroyed()) {
                return;
            }
            busy = false;
            busyMessage = "";
            render();
            if (result.cleanupComplete) {
                toast(getString(R.string.cookie_cleared_current, platformName(platform)));
            } else {
                String name = platformName(platform);
                toast(getString(R.string.cookie_cleared_current, name) + "；"
                        + getString(R.string.login_logout_cleanup_incomplete,
                        result.cleanupStatus == null ? "UNKNOWN" : result.cleanupStatus.name()));
            }
        }));
    }

    private void showImportDialog() {
        if (busy) {
            return;
        }
        final PlatformType platform = selectedPlatform;
        final String name = platformName();
        DialogImportCookieBinding inputBinding = DialogImportCookieBinding.inflate(getLayoutInflater());
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.cookie_import_title, name))
                .setMessage(R.string.cookie_import_hint)
                .setView(inputBinding.getRoot())
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.cookie_import_next, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String raw = inputBinding.cookieImportInput.getText() == null ? ""
                            : inputBinding.cookieImportInput.getText().toString();
                    CookieInputValidation validation = repository().validateInput(platform, raw);
                    if (!validation.valid) {
                        inputBinding.cookieImportError.setText(validation.errorMessage);
                        inputBinding.cookieImportError.setVisibility(View.VISIBLE);
                        return;
                    }
                    String normalized = PlatformCookieRepository.normalizeCookie(raw);
                    inputBinding.cookieImportError.setVisibility(View.GONE);
                    dialog.dismiss();
                    showConfirmSave(platform, name, normalized, validation);
                }));
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private void showConfirmSave(PlatformType platform, String name, String normalizedCookie,
                                 CookieInputValidation validation) {
        if (busy) {
            return;
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.cookie_import_confirm_title, name))
                .setMessage(getString(R.string.cookie_import_confirm_message,
                        validation.maskedPreview))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.cookie_import_confirm_save, (d, which) -> {
                    if (busy) {
                        return;
                    }
                    PlatformCookieRepository.SaveResult saved =
                            repository().saveCookie(platform, normalizedCookie);
                    if (saved.success) {
                        AccountServices.get(this).validationService().invalidate(platform);
                        busy = false;
                        busyMessage = "";
                        render();
                        toast(getString(R.string.cookie_saved_unverified, name));
                    } else {
                        toast(TextUtils.isEmpty(saved.errorMessage)
                                ? getString(R.string.cookie_state_failed_unknown)
                                : saved.errorMessage);
                    }
                })
                .create();
        dialog.show();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private void toast(int resId) {
        toast(getString(resId));
    }
}