package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.douyinparse.app.ui.AuroraBackgroundView;
import com.douyinparse.app.ui.FloatingBottomNav;
import com.douyinparse.app.ui.GlassBlur;
import com.google.android.material.button.MaterialButton;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * UI v1.0 第一批：验证浅色主题 Token、选择器状态语义、公共组件与实体底部导航。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w430dp-h932dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DesignSystemTest {

    private static final int BRAND = Color.parseColor("#6252DB");
    private static final int BRAND_PRESSED = Color.parseColor("#5141C4");
    private static final int BRAND_CONTAINER = Color.parseColor("#EBE7FF");
    private static final int ON_BRAND = Color.parseColor("#FFFFFF");
    private static final int SURFACE = Color.parseColor("#FFFFFF");
    private static final int SURFACE_2 = Color.parseColor("#F0EEF5");
    private static final int SURFACE_3 = Color.parseColor("#E8E5F1");
    private static final int INK = Color.parseColor("#191821");
    private static final int INK_2 = Color.parseColor("#5E5B6B");
    private static final int LINE = Color.parseColor("#E7E4EE");
    private static final int OUTLINE = Color.parseColor("#D4D0DE");
    private static final int BG = Color.parseColor("#F5F4EF");
    private static final int DANGER = Color.parseColor("#BE222A");
    private static final int BRAND_DISABLED = Color.parseColor("#6B6252DB");
    private static final int ON_BRAND_DISABLED = Color.parseColor("#6BFFFFFF");
    private static final int INK_DISABLED = Color.parseColor("#6B191821");

    @Test
    public void lightColorAndDimensionTokensMatchDesignSystemV1() {
        Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();

        assertEquals(BG, context.getColor(R.color.bg));
        assertEquals(SURFACE, context.getColor(R.color.surface));
        assertEquals(SURFACE_2, context.getColor(R.color.surface_2));
        assertEquals(INK, context.getColor(R.color.ink));
        assertEquals(INK_2, context.getColor(R.color.ink_2));
        assertEquals(BRAND, context.getColor(R.color.brand));
        assertEquals(BRAND_CONTAINER, context.getColor(R.color.brand_container));
        assertEquals(DANGER, context.getColor(R.color.danger));

        float density = context.getResources().getDisplayMetrics().density;
        assertEquals(20f * density, context.getResources().getDimension(R.dimen.corner_card), 0.01f);
        assertEquals(16f * density, context.getResources().getDimension(R.dimen.corner_button), 0.01f);
        assertEquals(24f * density, context.getResources().getDimension(R.dimen.corner_dialog), 0.01f);
        assertEquals(28f * density, context.getResources().getDimension(R.dimen.corner_sheet), 0.01f);
        assertEquals(52f * density, context.getResources().getDimension(R.dimen.control_height_primary), 0.01f);
        assertEquals(48f * density, context.getResources().getDimension(R.dimen.touch_target_min), 0.01f);
        assertEquals(62f * density, context.getResources().getDimension(R.dimen.bottom_nav_height), 0.01f);
        assertEquals(25f * density, context.getResources().getDimension(R.dimen.bottom_nav_margin_bottom), 0.01f);
    }

    @Test
    public void stateSelectorsEncodeCheckedPressedAndDisabledSemantics() {
        Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();

        ColorStateList qchipBg = ContextCompat.getColorStateList(context, R.color.qchip_bg);
        assertEquals(SURFACE, qchipBg.getColorForState(
                new int[]{android.R.attr.state_enabled, android.R.attr.state_checked}, 0));
        assertEquals(Color.TRANSPARENT, qchipBg.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));

        ColorStateList qchipText = ContextCompat.getColorStateList(context, R.color.qchip_text);
        assertEquals(BRAND, qchipText.getColorForState(
                new int[]{android.R.attr.state_enabled, android.R.attr.state_checked}, 0));
        assertEquals(INK_2, qchipText.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));

        ColorStateList primaryBg = ContextCompat.getColorStateList(context, R.color.button_primary_bg);
        assertEquals(BRAND, primaryBg.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));
        assertEquals(BRAND_PRESSED, primaryBg.getColorForState(
                new int[]{android.R.attr.state_enabled, android.R.attr.state_pressed}, 0));
        assertEquals(BRAND_DISABLED, primaryBg.getColorForState(new int[]{}, 0));

        ColorStateList primaryText = ContextCompat.getColorStateList(context, R.color.button_primary_text);
        assertEquals(ON_BRAND, primaryText.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));
        assertEquals(ON_BRAND_DISABLED, primaryText.getColorForState(new int[]{}, 0));

        ColorStateList secondaryText = ContextCompat.getColorStateList(context, R.color.button_secondary_text);
        assertEquals(INK, secondaryText.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));
        assertEquals(INK_DISABLED, secondaryText.getColorForState(new int[]{}, 0));

        ColorStateList secondaryStroke = ContextCompat.getColorStateList(context, R.color.button_secondary_stroke);
        assertEquals(OUTLINE, secondaryStroke.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));
        assertEquals(LINE, secondaryStroke.getColorForState(new int[]{}, 0));

        ColorStateList navColor = ContextCompat.getColorStateList(context, R.color.nav_item_color);
        assertEquals(BRAND, navColor.getColorForState(
                new int[]{android.R.attr.state_enabled, android.R.attr.state_selected}, 0));
        assertEquals(INK_2, navColor.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));

        ColorStateList switchTrack = ContextCompat.getColorStateList(context, R.color.switch_track);
        assertEquals(BRAND, switchTrack.getColorForState(
                new int[]{android.R.attr.state_enabled, android.R.attr.state_checked}, 0));
        assertEquals(SURFACE_3, switchTrack.getColorForState(
                new int[]{android.R.attr.state_enabled}, 0));
    }

    @Test
    public void themeResolvesMaterialRolesAndNewSharedResources() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();

        assertEquals(BRAND, resolveColor(activity, com.google.android.material.R.attr.colorPrimary));
        assertEquals(ON_BRAND, resolveColor(activity, com.google.android.material.R.attr.colorOnPrimary));
        assertEquals(SURFACE, resolveColor(activity, com.google.android.material.R.attr.colorSurface));
        assertEquals(INK, resolveColor(activity, com.google.android.material.R.attr.colorOnSurface));
        assertEquals(SURFACE_2, resolveColor(activity, com.google.android.material.R.attr.colorSurfaceVariant));
        assertEquals(DANGER, resolveColor(activity, com.google.android.material.R.attr.colorError));
        assertEquals(BG, resolveColor(activity, android.R.attr.windowBackground));
        assertTrue(resolveBoolean(activity, android.R.attr.windowLightStatusBar));

        int[] drawables = {
                R.drawable.bg_card, R.drawable.bg_card_ripple, R.drawable.bg_panel_inset,
                R.drawable.bg_input_field, R.drawable.bg_input_field_error,
                R.drawable.bg_note_info, R.drawable.bg_note_success, R.drawable.bg_note_warn,
                R.drawable.bg_note_danger, R.drawable.bg_bottom_nav, R.drawable.bg_nav_item,
                R.drawable.bg_empty_icon, R.drawable.bg_error_icon, R.drawable.bg_loading_icon
        };
        for (int res : drawables) {
            assertNotNull("共享 drawable 应可加载: " + res, ContextCompat.getDrawable(activity, res));
        }

        String[] icons = {
                "ic_refresh", "ic_shield", "ic_lock", "ic_key", "ic_trash", "ic_wifi_off",
                "ic_alert_circle", "ic_alert_triangle", "ic_check_circle", "ic_info", "ic_clock",
                "ic_note", "ic_clipboard", "ic_folder", "ic_moon", "ic_settings", "ic_x"
        };
        for (String name : icons) {
            int id = activity.getResources().getIdentifier(name, "drawable", activity.getPackageName());
            assertTrue("语义图标应存在: " + name, id != 0);
            assertNotNull("语义图标应可加载: " + name, ContextCompat.getDrawable(activity, id));
        }
    }

    @Test
    public void materialButtonUsesDesignSystemDefaults() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        MaterialButton button = new MaterialButton(activity);
        assertEquals(activity.getResources().getDimensionPixelSize(R.dimen.control_height_primary),
                button.getMinHeight());
        assertNotNull(button.getBackgroundTintList());
        assertEquals(BRAND, button.getBackgroundTintList().getDefaultColor());
        assertEquals(ON_BRAND, button.getCurrentTextColor());
    }

    @Test
    public void floatingBottomNavIsSolidAccessibleAndStateDriven() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();

        View navView = activity.findViewById(R.id.bottom_nav);
        assertTrue("底部导航应使用实体 FloatingBottomNav", navView instanceof FloatingBottomNav);
        FloatingBottomNav nav = (FloatingBottomNav) navView;

        int height = activity.getResources().getDimensionPixelSize(R.dimen.bottom_nav_height);
        int marginH = activity.getResources().getDimensionPixelSize(
                R.dimen.bottom_nav_margin_horizontal);
        int marginBottom = activity.getResources().getDimensionPixelSize(
                R.dimen.bottom_nav_margin_bottom);
        assertEquals(height, nav.getLayoutParams().height);
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) nav.getLayoutParams();
        assertEquals(marginH, params.leftMargin);
        assertEquals(marginH, params.rightMargin);
        assertTrue("底部导航底部间距不得小于 25dp 设计值", params.bottomMargin >= marginBottom);
        assertTrue(nav.getBackground() instanceof StateListDrawable
                || nav.getBackground() != null);

        View parseItem = activity.findViewById(R.id.nav_parse);
        View historyItem = activity.findViewById(R.id.nav_history);
        View settingsItem = activity.findViewById(R.id.nav_settings);
        assertTrue("首项默认为选中状态", parseItem.isSelected());
        assertFalse(historyItem.isSelected());
        assertFalse(settingsItem.isSelected());
        assertEquals(BRAND, ((TextView) activity.findViewById(R.id.nav_parse_label))
                .getCurrentTextColor());
        assertEquals(INK_2, ((TextView) activity.findViewById(R.id.nav_history_label))
                .getCurrentTextColor());
        assertTrue("导航项背景应使用状态选择器", parseItem.getBackground() instanceof StateListDrawable);

        historyItem.performClick();
        idle();
        assertEquals(1, nav.getSelectedIndex());
        assertTrue(historyItem.isSelected());
        assertFalse(parseItem.isSelected());
        assertEquals(BRAND, ((TextView) activity.findViewById(R.id.nav_history_label))
                .getCurrentTextColor());
        assertEquals(INK_2, ((TextView) activity.findViewById(R.id.nav_parse_label))
                .getCurrentTextColor());

        GlassBlur.applyToBackground(navView, 16f);
        assertEquals("兼容空实现不得影响底部导航可见性", View.VISIBLE, navView.getVisibility());
    }

    @Test
    public void auroraBackgroundAndLegacyHeroDrawableAreSolidColors() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();

        AuroraBackgroundView background = new AuroraBackgroundView(activity);
        background.measure(View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY));
        background.layout(0, 0, 64, 64);
        Bitmap bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        background.draw(new Canvas(bitmap));
        assertEquals("AuroraBackgroundView 应绘制主题纯色背景", BG, bitmap.getPixel(32, 32));

        Drawable hero = ContextCompat.getDrawable(activity, R.drawable.bg_liquid_hero);
        assertNotNull(hero);
        hero.setBounds(0, 0, 80, 80);
        Bitmap heroBitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888);
        hero.draw(new Canvas(heroBitmap));
        assertEquals("旧 LiquidHero 资源应为实体 surface，而非渐变/玻璃", SURFACE,
                heroBitmap.getPixel(40, 40));
    }

    private static int resolveColor(Context context, int attr) {
        TypedValue value = new TypedValue();
        assertTrue("主题应可解析属性: " + attr, context.getTheme().resolveAttribute(attr, value, true));
        return value.data;
    }

    private static boolean resolveBoolean(Context context, int attr) {
        TypedValue value = new TypedValue();
        assertTrue(context.getTheme().resolveAttribute(attr, value, true));
        return value.data != 0;
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}