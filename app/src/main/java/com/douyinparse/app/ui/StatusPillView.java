package com.douyinparse.app.ui;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;

import com.douyinparse.app.account.CookieStatus;

/** 可复用状态胶囊组件：统一渲染 Cookie 语义状态与配色。 */
public class StatusPillView extends AppCompatTextView {

    public StatusPillView(Context context) {
        this(context, null);
    }

    public StatusPillView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setGravity(android.view.Gravity.CENTER);
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f);
        setTypeface(getTypeface(), android.graphics.Typeface.BOLD);
        setSingleLine(true);
        setPadding(dp(10), 0, dp(10), 0);
    }

    public void setStatus(CookieStatus status) {
        CookieUiText.apply(this, status);
    }

    public void setStatus(CookieStatus status, String overrideText) {
        CookieUiText.apply(this, status, overrideText);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}