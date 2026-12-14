package com.douyinparse.app.core;

import java.util.ArrayList;
import java.util.List;

/** 图集（含 Live 图）数据。 */
public class Album {
    public final List<String> urls = new ArrayList<>();
    /** true 表示这些是 Live 图对应的视频地址 */
    public boolean live;

    public int count() {
        return urls.size();
    }
}