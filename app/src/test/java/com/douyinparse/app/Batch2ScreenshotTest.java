package com.douyinparse.app;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** UI v1.0 第二批：解析首页浅色主要状态实际实现截图（Robolectric NATIVE 渲染，非设计稿）。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w430dp-h932dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Batch2ScreenshotTest {

    @Test
    public void captureLightParseStates() throws Exception {
        Batch2ScreenshotRenderer.renderAll("batch2-light");
    }
}