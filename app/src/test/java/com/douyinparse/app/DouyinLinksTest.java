package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.douyinparse.app.util.DouyinLinks;

import org.junit.Test;

public class DouyinLinksTest {

    @Test
    public void extractsShortLinkFromShareText() {
        String shareText = "7.43 复制打开抖音，看看【猫猫摄影师的作品】 "
                + "https://v.douyin.com/iAbC123/ 复制此链接";

        assertEquals("https://v.douyin.com/iAbC123/", DouyinLinks.extract(shareText));
    }

    @Test
    public void extractsBareLinkAndTrimsChinesePunctuation() {
        assertEquals("v.douyin.com/iAbC123/",
                DouyinLinks.extract("链接是 v.douyin.com/iAbC123/，快去看"));
    }

    @Test
    public void extractsFullWebUrl() {
        String url = "https://www.douyin.com/video/7300000000000000000?"
                + "previous_page=web_code_link";

        assertEquals(url, DouyinLinks.extract("前缀 " + url + " 后缀"));
    }

    @Test
    public void ignoresNonDouyinUrls() {
        assertNull(DouyinLinks.extract("https://github.com/example/project"));
        assertNull(DouyinLinks.extract("普通文本，没有链接"));
        assertNull(DouyinLinks.extract(""));
    }
}
