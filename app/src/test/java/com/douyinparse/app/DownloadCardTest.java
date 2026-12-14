package com.douyinparse.app;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.FrameLayout;

import com.douyinparse.app.MainActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloadCardTest {

    @Test
    public void progressIndicatorHasMeasurableHeight() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        FrameLayout parent = new FrameLayout(activity);
        View item = LayoutInflater.from(activity)
                .inflate(R.layout.item_download_task, parent, false);
        item.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        item.layout(0, 0, item.getMeasuredWidth(), item.getMeasuredHeight());

        ProgressBar progress = item.findViewById(R.id.download_item_progress);
        assertTrue("progress height=" + progress.getHeight()
                        + " width=" + progress.getWidth()
                        + " visibility=" + progress.getVisibility(),
                progress.getHeight() > 0 && progress.getWidth() > 0);
    }

    @Test
    public void downloadSheetHasTaskListAndActions() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        View sheet = LayoutInflater.from(activity)
                .inflate(R.layout.dialog_download_tasks, new FrameLayout(activity), false);

        assertNotNull("下载弹层应包含任务列表", sheet.findViewById(R.id.download_list));
        assertNotNull("下载弹层应包含完成数", sheet.findViewById(R.id.download_summary));
        assertNotNull("下载弹层应包含清除按钮", sheet.findViewById(R.id.download_clear));
        assertNotNull("下载弹层应包含收起按钮", sheet.findViewById(R.id.download_close));
    }
}