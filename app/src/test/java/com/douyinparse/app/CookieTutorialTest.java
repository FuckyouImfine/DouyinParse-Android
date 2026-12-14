package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.widget.LinearLayout;

import com.douyinparse.app.ui.CookieTutorialActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CookieTutorialTest {

    @Test
    public void tutorialShowsAllStepsAndCanReturn() {
        ActivityController<CookieTutorialActivity> controller =
                Robolectric.buildActivity(CookieTutorialActivity.class).setup();
        CookieTutorialActivity activity = controller.get();

        LinearLayout steps = activity.findViewById(R.id.tutorial_steps);
        assertEquals("教程应有 7 个步骤", 7, steps.getChildCount());

        activity.findViewById(R.id.tutorial_action).performClick();
        assertTrue("点击去粘贴后应返回设置页", activity.isFinishing());
    }
}