package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import com.douyinparse.app.ui.ParseFragment;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class UnifiedPlatformUiTest {

    @Test
    public void singleInputAcceptsXhsAndShowsCookieMissingWithoutFakeResult() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("share",
                "https://www.xiaohongshu.com/explore/abc123"));

        activity.findViewById(R.id.btn_paste).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        TextView input = activity.findViewById(R.id.input_text);
        assertTrue("同一输入框应接受小红书链接",
                input.getText().toString().contains("xiaohongshu.com"));

        activity.findViewById(R.id.btn_parse).performClick();
        TextView error = activity.findViewById(R.id.error_text);
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline
                && !error.getText().toString().contains("小红书 Cookie 未配置")) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(20);
        }

        assertTrue("小红书 Cookie 缺失时必须明确提示，不得伪造解析结果",
                error.getText().toString().contains("小红书 Cookie 未配置"));
        assertEquals("不得展示伪造解析结果卡片", View.GONE,
                activity.findViewById(R.id.result_card).getVisibility());
        assertEquals("错误卡片应可见", View.VISIBLE,
                activity.findViewById(R.id.error_card).getVisibility());
    }

    @Test
    public void singleInputStillAcceptsDouyinShareLink() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("share",
                "https://v.douyin.com/iAbC123/"));
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        activity.findViewById(R.id.btn_paste).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((TextView) activity.findViewById(R.id.input_text)).getText().toString()
                .contains("v.douyin.com"));
    }
}