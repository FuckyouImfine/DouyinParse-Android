package com.douyinparse.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.douyinparse.app.R;
import com.douyinparse.app.account.AccountSnapshot;
import com.douyinparse.app.account.CookieStatus;
import com.douyinparse.app.core.platform.PlatformType;
import com.google.android.material.button.MaterialButton;

/** 登录状态组件：展示单个平台账号、Cookie 语义状态和独立操作入口。 */
public class PlatformAccountCardView extends LinearLayout {

    public interface Listener {
        void onLogin(PlatformType platform);

        void onManageCookie(PlatformType platform);

        void onLogout(PlatformType platform);
    }

    private final ImageView avatar;
    private final TextView platformName;
    private final TextView accountName;
    private final StatusPillView statusPill;
    private final TextView detail;
    private final TextView cookiePreview;
    private final ProgressBar progress;
    private final TextView busyText;
    private final MaterialButton loginButton;
    private final MaterialButton cookieButton;
    private final MaterialButton logoutButton;

    private PlatformType platform = PlatformType.DOUYIN;

    public PlatformAccountCardView(Context context) {
        this(context, null);
    }

    public PlatformAccountCardView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.view_platform_account_card, this, true);
        avatar = findViewById(R.id.account_card_avatar);
        platformName = findViewById(R.id.account_card_platform);
        accountName = findViewById(R.id.account_card_name);
        statusPill = findViewById(R.id.account_card_status);
        detail = findViewById(R.id.account_card_detail);
        cookiePreview = findViewById(R.id.account_card_cookie_preview);
        progress = findViewById(R.id.account_card_progress);
        busyText = findViewById(R.id.account_card_busy_text);
        loginButton = findViewById(R.id.account_card_login);
        cookieButton = findViewById(R.id.account_card_cookie);
        logoutButton = findViewById(R.id.account_card_logout);
    }

    public void bind(AccountSnapshot snapshot, Listener listener) {
        if (snapshot == null) {
            return;
        }
        platform = snapshot.platform;
        int avatarRes;
        int loginEntryRes;
        if (platform == PlatformType.XHS) {
            avatarRes = R.drawable.platform_xhs;
            loginEntryRes = R.string.login_entry_xhs;
        } else if (platform == PlatformType.KUAISHOU) {
            avatarRes = R.drawable.platform_kuaishou;
            loginEntryRes = R.string.login_entry_kuaishou;
        } else {
            avatarRes = R.drawable.platform_douyin;
            loginEntryRes = R.string.login_entry_douyin;
        }
        avatar.setImageResource(avatarRes);
        avatar.setContentDescription(snapshot.platformName);
        platformName.setText(snapshot.platformName);
        accountName.setText(snapshot.accountName);
        statusPill.setStatus(snapshot.cookieStatus, snapshot.statusTitle);
        detail.setText(snapshot.statusDetail);
        if (snapshot.hasCookie && !snapshot.cookiePreview.isEmpty()) {
            cookiePreview.setText(snapshot.cookiePreview);
        } else {
            cookiePreview.setText(R.string.cookie_preview_empty);
        }
        loginButton.setText(snapshot.hasCookie ? R.string.login_relogin : loginEntryRes);
        logoutButton.setVisibility(snapshot.hasCookie ? View.VISIBLE : View.INVISIBLE);
        logoutButton.setEnabled(snapshot.hasCookie);
        loginButton.setOnClickListener(v -> {
            if (listener != null) {
                listener.onLogin(platform);
            }
        });
        cookieButton.setOnClickListener(v -> {
            if (listener != null) {
                listener.onManageCookie(platform);
            }
        });
        logoutButton.setOnClickListener(v -> {
            if (listener != null) {
                listener.onLogout(platform);
            }
        });
    }

    /** 防止快速点击产生重复请求：忙碌时禁用全部操作并显示加载状态。 */
    public void setBusy(boolean busy, String message) {
        loginButton.setEnabled(!busy);
        cookieButton.setEnabled(!busy);
        logoutButton.setEnabled(!busy);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (busy) {
            busyText.setText(message == null ? "" : message);
            busyText.setVisibility(message == null || message.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            busyText.setVisibility(View.GONE);
        }
    }
}