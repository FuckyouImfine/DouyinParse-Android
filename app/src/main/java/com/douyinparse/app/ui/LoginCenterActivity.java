package com.douyinparse.app.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.douyinparse.app.R;
import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.account.AccountSnapshot;
import com.douyinparse.app.account.AccountStatusRepository;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.databinding.ActivityLoginCenterBinding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** 登录页面：抖音与小红书账号状态、登录入口、重新登录与独立退出。 */
public class LoginCenterActivity extends AppCompatActivity implements PlatformAccountCardView.Listener {

    private ActivityLoginCenterBinding binding;
    private ActivityResultLauncher<Intent> douyinLoginLauncher;
    private ActivityResultLauncher<Intent> xhsLoginLauncher;

    private PlatformType busyPlatform;
    private String busyMessage = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityLoginCenterBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        GlassBlur.applyToBackground(binding.loginCenterAurora, 22f);

        ViewCompat.setOnApplyWindowInsetsListener(binding.loginCenterShell, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        douyinLoginLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> onLoginResult(PlatformType.DOUYIN, result.getResultCode()));
        xhsLoginLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> onLoginResult(PlatformType.XHS, result.getResultCode()));

        binding.loginCenterToolbar.setNavigationOnClickListener(v -> finish());
        binding.loginCenterLoadingRow.setVisibility(View.VISIBLE);
        binding.getRoot().post(() -> {
            if (!isFinishing() && !isDestroyed()) {
                refreshCards();
            }
        });
        refreshCards();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (binding != null) {
            refreshCards();
        }
    }

    @Override
    public void onLogin(PlatformType platform) {
        if (busyPlatform != null) {
            return;
        }
        if (platform == PlatformType.DOUYIN) {
            douyinLoginLauncher.launch(new Intent(this, LoginWebActivity.class));
        } else if (platform == PlatformType.XHS) {
            xhsLoginLauncher.launch(new Intent(this, XhsLoginWebActivity.class));
        }
    }

    @Override
    public void onManageCookie(PlatformType platform) {
        if (busyPlatform != null) {
            return;
        }
        Intent intent = new Intent(this, CookieCenterActivity.class);
        intent.putExtra(CookieCenterActivity.EXTRA_PLATFORM, platform.id);
        startActivity(intent);
    }

    @Override
    public void onLogout(PlatformType platform) {
        if (busyPlatform != null) {
            return;
        }
        boolean xhs = platform == PlatformType.XHS;
        new MaterialAlertDialogBuilder(this)
                .setTitle(xhs ? R.string.login_logout_xhs_title : R.string.login_logout_douyin_title)
                .setMessage(xhs ? R.string.login_logout_xhs_message
                        : R.string.login_logout_douyin_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.login_logout_confirm,
                        (dialog, which) -> performLogout(platform))
                .show();
    }

    private void performLogout(PlatformType platform) {
        if (busyPlatform != null) {
            return;
        }
        busyPlatform = platform;
        busyMessage = getString(R.string.login_logout_cleaning,
                platform == PlatformType.XHS ? getString(R.string.platform_xhs)
                        : getString(R.string.platform_douyin));
        binding.loginCenterBanner.setVisibility(View.GONE);
        renderBusy();
        AccountServices.get(this).accountStatusRepository().logout(platform, result -> {
            runOnUiThread(() -> {
                if (binding == null || isFinishing() || isDestroyed()) {
                    return;
                }
                busyPlatform = null;
                busyMessage = "";
                renderBusy();
                refreshCards();
                if (result.cleanupComplete) {
                    toast(platform == PlatformType.XHS
                            ? R.string.login_logout_done_xhs
                            : R.string.login_logout_done_douyin);
                } else {
                    binding.loginCenterBanner.setText(getString(
                            R.string.login_logout_cleanup_incomplete,
                            result.cleanupStatus == null ? "UNKNOWN" : result.cleanupStatus.name()));
                    binding.loginCenterBanner.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void onLoginResult(PlatformType platform, int resultCode) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        refreshCards();
        if (resultCode == RESULT_OK) {
            toast(R.string.login_center_success);
        } else if (resultCode == RESULT_CANCELED) {
            // 用户主动返回视为取消，不弹出失败提示。
            refreshCards();
        }
    }

    @VisibleForTesting
    public void refreshStateForTest() {
        refreshCards();
    }

    private void refreshCards() {
        if (binding == null) {
            return;
        }
        AccountStatusRepository repository = AccountServices.get(this).accountStatusRepository();
        AccountSnapshot douyin = repository.snapshot(PlatformType.DOUYIN);
        AccountSnapshot xhs = repository.snapshot(PlatformType.XHS);
        binding.loginCenterCardDouyin.bind(douyin, this);
        binding.loginCenterCardXhs.bind(xhs, this);
        binding.loginCenterLoadingRow.setVisibility(View.GONE);
        renderBusy();
    }

    private void renderBusy() {
        if (binding == null) {
            return;
        }
        binding.loginCenterLoadingRow.setVisibility(busyPlatform == null ? View.GONE : View.VISIBLE);
        applyBusy(binding.loginCenterCardDouyin, PlatformType.DOUYIN);
        applyBusy(binding.loginCenterCardXhs, PlatformType.XHS);
    }

    private void applyBusy(PlatformAccountCardView card, PlatformType platform) {
        if (card == null) {
            return;
        }
        boolean busy = busyPlatform == platform;
        card.setBusy(busy, busy ? busyMessage : "");
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }
}