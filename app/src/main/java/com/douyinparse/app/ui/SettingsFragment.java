package com.douyinparse.app.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.fragment.app.Fragment;

import com.douyinparse.app.BuildConfig;
import com.douyinparse.app.R;
import com.douyinparse.app.account.AccountServices;
import com.douyinparse.app.account.AccountSnapshot;
import com.douyinparse.app.account.AccountStatusRepository;
import com.douyinparse.app.account.CookieStatus;
import com.douyinparse.app.account.CookieValidationService;
import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.databinding.FragmentSettingsBinding;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * 设置页（V2.0 浅色统一风格）：
 * - 账号与登录、平台状态、Cookie 管理合并为一张账号卡片；
 * - 保存位置按媒体类型展示，双平台共用；已移除深色模式入口；
 * - Cookie 状态全部来自 AccountServices 业务层，不直接读取或修改 Cookie 存储。
 */
public class SettingsFragment extends Fragment {

    /** 兼容既有测试的注入接口：委托给统一 CookieValidationService。 */
    public interface CookieValidator {
        DouyinApi.SelfProfile validate(String cookie) throws Exception;
    }

    private FragmentSettingsBinding b;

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
        ScreenInsets.appendBottomInset(b.settingsScroll);

        b.aboutVersion.setText(BuildConfig.VERSION_NAME);
        b.switchAutoClip.setChecked(Prefs.isAutoClipboard(requireContext()));
        b.switchAutoClip.setOnCheckedChangeListener((button, checked) ->
                Prefs.setAutoClipboard(requireContext(), checked));

        b.settingsRowLoginCenter.setOnClickListener(v ->
                startActivity(new Intent(requireContext(), LoginCenterActivity.class)));
        b.settingsRowCookieDouyin.setOnClickListener(v ->
                openCookieCenter(PlatformType.DOUYIN));
        b.settingsRowCookieXhs.setOnClickListener(v ->
                openCookieCenter(PlatformType.XHS));
        b.settingsRowCookieKuaishou.setOnClickListener(v ->
                openCookieCenter(PlatformType.KUAISHOU));
        b.settingsRowCookieCenter.setOnClickListener(v ->
                startActivity(new Intent(requireContext(), CookieCenterActivity.class)));
        b.rowCookieTutorial.setOnClickListener(v ->
                startActivity(new Intent(requireContext(), CookieTutorialActivity.class)));
        b.rowDisclaimer.setOnClickListener(v -> new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_disclaimer_title)
                .setMessage(R.string.settings_disclaimer)
                .setPositiveButton(R.string.close, null)
                .show());

        render();
    }

    private void openCookieCenter(PlatformType platform) {
        Intent intent = new Intent(requireContext(), CookieCenterActivity.class);
        intent.putExtra(CookieCenterActivity.EXTRA_PLATFORM, platform.id);
        startActivity(intent);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (b != null) {
            render();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && b != null) {
            render();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        b = null;
    }

    /** 测试时替换抖音检测探针，避免 Robolectric 访问真实接口。 */
    @VisibleForTesting
    public void setCookieValidatorForTest(CookieValidator validator) {
        if (!isAdded()) {
            return;
        }
        AccountServices.get(requireContext()).validationService().setProbeForTest(
                PlatformType.DOUYIN, (platform, cookie) -> {
                    if (validator == null) {
                        return CookieValidationService.ProbeResult.invalid("测试校验器为空");
                    }
                    DouyinApi.SelfProfile profile = validator.validate(cookie);
                    if (profile == null) {
                        return CookieValidationService.ProbeResult.invalid("测试校验返回失效");
                    }
                    return CookieValidationService.ProbeResult.valid(profile.nickname,
                            profile.avatarUrl);
                });
    }

    private void render() {
        if (b == null) {
            return;
        }
        AccountStatusRepository repository = AccountServices.get(requireContext())
                .accountStatusRepository();
        AccountSnapshot douyin = repository.snapshot(PlatformType.DOUYIN);
        AccountSnapshot xhs = repository.snapshot(PlatformType.XHS);
        AccountSnapshot kuaishou = repository.snapshot(PlatformType.KUAISHOU);

        b.cookieStatus.setStatus(douyin.cookieStatus);
        b.cookiePreview.setText(douyin.hasCookie && !douyin.cookiePreview.isEmpty()
                ? douyin.cookiePreview : getString(R.string.cookie_preview_empty));
        b.xhsCookieStatus.setStatus(xhs.cookieStatus);
        b.xhsCookiePreview.setText(xhs.hasCookie && !xhs.cookiePreview.isEmpty()
                ? xhs.cookiePreview : getString(R.string.cookie_preview_empty));
        String ksStatusOverride = "";
        if (kuaishou.cookieStatus == CookieStatus.VALID) {
            ksStatusOverride = getString(R.string.kuaishou_cookie_status_local_valid);
        } else if (kuaishou.cookieStatus == CookieStatus.INVALID) {
            ksStatusOverride = getString(R.string.kuaishou_cookie_status_invalid);
        }
        b.kuaishouCookieStatus.setStatus(kuaishou.cookieStatus, ksStatusOverride);
        b.kuaishouCookiePreview.setText(kuaishou.hasCookie && !kuaishou.cookiePreview.isEmpty()
                ? kuaishou.cookiePreview : getString(R.string.cookie_preview_empty));
    }
}