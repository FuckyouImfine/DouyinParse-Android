package com.douyinparse.app;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.history.HistoryStore;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class HistoryStoreTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        HistoryStore.clear(context);
    }

    @Test
    public void keepsAtMostFiftyAndDeduplicates() {
        for (int i = 0; i < 55; i++) {
            HistoryStore.add(context, record("id" + i, 1000 + i));
        }
        List<HistoryRecord> items = HistoryStore.load(context);
        assertEquals(HistoryStore.MAX, items.size());
        assertEquals("最新一条应在最前", "id54", items.get(0).awemeId);

        HistoryStore.add(context, record("id30", 9999));
        items = HistoryStore.load(context);
        assertEquals("重复作品不新增", HistoryStore.MAX, items.size());
        assertEquals("重新解析后置顶", "id30", items.get(0).awemeId);
        assertEquals(9999, items.get(0).time);
    }

    private static HistoryRecord record(String id, long time) {
        HistoryRecord record = new HistoryRecord();
        record.awemeId = id;
        record.url = "https://www.douyin.com/video/" + id;
        record.title = "作品 " + id;
        record.author = "作者";
        record.coverUrl = "";
        record.type = "video";
        record.quality = "1080P";
        record.time = time;
        return record;
    }
}