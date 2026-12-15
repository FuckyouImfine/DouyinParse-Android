package com.douyinparse.app.core;

import java.util.ArrayList;
import java.util.List;

/** 图集（含 Live 图）数据。 */
public class Album {
    /** 下载地址：普通图集为图片，Live 图集为实况视频或动图地址。 */
    public final List<String> urls = new ArrayList<>();

    /** 页面展示和全屏预览使用的静态封面地址，与 {@link #urls} 按索引对齐。 */
    public final List<String> coverUrls = new ArrayList<>();

    /** true 表示 {@link #urls} 中包含 Live 图对应的视频地址。 */
    public boolean live;

    public int count() {
        return urls.size();
    }

    /** 网格和全屏预览使用的地址。 */
    public List<String> displayUrls() {
        return coverUrls.isEmpty() ? urls : coverUrls;
    }

    /**
     * 返回预览位置对应的实况视频地址。
     * 普通图片、封面/视频数量不一致或封面本身就是视频时返回 null，避免重复下载。
     */
    public String liveVideoPairAt(int index, String previewUrl) {
        if (!live || index < 0 || index >= urls.size()) {
            return null;
        }
        List<String> images = displayUrls();
        if (images.size() != urls.size() || index >= images.size()) {
            return null;
        }
        String imageUrl = images.get(index);
        if (previewUrl != null && !sameMedia(imageUrl, previewUrl)) {
            return null;
        }
        String videoUrl = urls.get(index);
        if (sameMedia(imageUrl, videoUrl)) {
            return null;
        }
        return videoUrl;
    }

    private static boolean sameMedia(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        if (first.equals(second)) {
            return true;
        }
        return pathKey(first).equals(pathKey(second));
    }

    private static String pathKey(String url) {
        int query = url.indexOf('?');
        return query >= 0 ? url.substring(0, query) : url;
    }
}
