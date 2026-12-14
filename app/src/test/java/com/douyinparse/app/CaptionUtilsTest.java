package com.douyinparse.app;

import static org.junit.Assert.assertEquals;

import com.douyinparse.app.util.CaptionUtils;

import org.junit.Test;

/** 复制文案的 # 话题过滤规则。 */
public class CaptionUtilsTest {

    @Test
    public void removesHashtagsAndKeepsCaption() {
        assertEquals("性格测试",
                CaptionUtils.forCopy("性格测试 #人类幼崽 #萌娃日常 #宝宝有趣行为"));
    }

    @Test
    public void removesFullWidthHashAndCollapsesSpaces() {
        assertEquals("海边的日落也太治愈了",
                CaptionUtils.forCopy("  海边的日落也太治愈了   ＃旅行　#摄影  "));
    }

    @Test
    public void keepsFollowingPunctuation() {
        assertEquals("海边的日落，值得收藏",
                CaptionUtils.forCopy("海边的日落，#旅行，值得收藏"));
    }

    @Test
    public void returnsEmptyWhenOnlyHashtags() {
        assertEquals("", CaptionUtils.forCopy("#人类幼崽 #萌娃日常"));
    }

    @Test
    public void handlesNullAndLineBreaks() {
        assertEquals("", CaptionUtils.forCopy(null));
        assertEquals("第一行\n第二行", CaptionUtils.forCopy("第一行\n\n第二行"));
    }
}