package com.douyinparse.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;

/**
 * UI v1.0 实体悬浮底部导航容器。
 *
 * <p>保留三 Tab（解析 / 历史 / 设置）结构与 Fragment 切换逻辑，仅负责选中索引与状态同步：
 * 选中项背景由 {@code bg_nav_item} 状态选择器在 140ms 内淡入品牌容器色，
 * 图标与文字由 {@code nav_item_color} 状态选择器同步为品牌色 / 次级文字色；
 * 不使用背景采样、RenderEffect、高斯模糊或半透明玻璃材质。</p>
 */
public class FloatingBottomNav extends LinearLayout {

    private int selectedIndex = 0;

    public FloatingBottomNav(Context context) {
        this(context, null);
    }

    public FloatingBottomNav(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FloatingBottomNav(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(HORIZONTAL);
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (index < 0 || index >= getChildCount()) {
            return;
        }
        selectedIndex = index;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            child.setSelected(i == index);
            if (!animate) {
                jumpDrawables(child);
            }
        }
        invalidate();
    }

    private void jumpDrawables(View view) {
        view.jumpDrawablesToCurrentState();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                jumpDrawables(group.getChildAt(i));
            }
        }
    }
}