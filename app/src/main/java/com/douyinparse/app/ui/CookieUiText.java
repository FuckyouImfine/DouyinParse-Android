package com.douyinparse.app.ui;

import android.content.Context;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.douyinparse.app.R;
import com.douyinparse.app.account.CookieStatus;

/** Cookie/登录状态文案统一映射，UI 只读快照，不自行推断有效。 */
public final class CookieUiText {

    private CookieUiText() {
    }

    public static String label(Context context, CookieStatus status) {
        if (status == null) {
            return context.getString(R.string.cookie_state_not_configured);
        }
        switch (status) {
            case NOT_CONFIGURED:
                return context.getString(R.string.cookie_state_not_configured);
            case UNVERIFIED:
                return context.getString(R.string.cookie_state_unverified);
            case VALID:
                return context.getString(R.string.cookie_state_valid);
            case INVALID:
                return context.getString(R.string.cookie_state_invalid);
            case NETWORK_UNAVAILABLE:
                return context.getString(R.string.cookie_state_network_unavailable);
            case FAILED_UNKNOWN:
            default:
                return context.getString(R.string.cookie_state_failed_unknown);
        }
    }

    public static int textColorRes(CookieStatus status) {
        if (status == null) {
            return R.color.warn;
        }
        switch (status) {
            case VALID:
                return R.color.success_quiet;
            case INVALID:
                return R.color.danger;
            case UNVERIFIED:
                return R.color.brand;
            case NETWORK_UNAVAILABLE:
            case FAILED_UNKNOWN:
                return R.color.warn;
            case NOT_CONFIGURED:
            default:
                return R.color.pill_neutral_text;
        }
    }

    public static int backgroundRes(CookieStatus status) {
        if (status == null) {
            return R.drawable.bg_pill_neutral;
        }
        switch (status) {
            case VALID:
                return R.drawable.bg_pill_ok;
            case INVALID:
                return R.drawable.bg_pill_danger;
            case UNVERIFIED:
                return R.drawable.bg_pill_brand;
            case NETWORK_UNAVAILABLE:
            case FAILED_UNKNOWN:
                return R.drawable.bg_pill_warn;
            case NOT_CONFIGURED:
            default:
                return R.drawable.bg_pill_neutral;
        }
    }

    public static void apply(TextView view, CookieStatus status) {
        if (view == null) {
            return;
        }
        view.setText(label(view.getContext(), status));
        view.setTextColor(ContextCompat.getColor(view.getContext(), textColorRes(status)));
        view.setBackgroundResource(backgroundRes(status));
    }

    public static void apply(TextView view, CookieStatus status, String overrideText) {
        apply(view, status);
        if (view != null && overrideText != null && !overrideText.isEmpty()) {
            view.setText(overrideText);
        }
    }

    public static String formatTime(long millis) {
        if (millis <= 0L) {
            return "";
        }
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm", java.util.Locale.CHINA);
        return fmt.format(new java.util.Date(millis));
    }
}