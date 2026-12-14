package com.douyinparse.app.core;

/** 单个清晰度选项。 */
public class Quality {
    public final String url;
    public final String ratio;
    public final int bitRate;
    public final String label;
    public final String gearName;

    public Quality(String url, String ratio, int bitRate, String label, String gearName) {
        this.url = url;
        this.ratio = ratio;
        this.bitRate = bitRate;
        this.label = label;
        this.gearName = gearName;
    }
}