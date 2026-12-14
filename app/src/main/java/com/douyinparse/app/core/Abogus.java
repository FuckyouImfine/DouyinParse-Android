package com.douyinparse.app.core;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 抖音 A-Bogus 签名算法（移植自本项目 abogus.py，算法参考 Douyin_TikTok_Download_API）。
 * 计算流程：随机串 + SM3 双重摘要 + RC4 + 自定义码表编码。
 */
public final class Abogus {

    /** 自定义码表 s4 */
    private static final String CHARSET_S4 =
            "Dkdpgh2ZmsQB80/MfvV36XI1R45-WUAlEixNLwoqYTOPuzKFjJnry79HbGcaStCe";
    private static final String END_STRING = "cus";
    /** 与浏览器 User-Agent 绑定的特征码（沿用 Python 项目内置值） */
    private static final int[] UA_CODE = {
            76, 98, 15, 131, 97, 245, 224, 133, 122, 199,
            241, 166, 79, 34, 90, 191, 128, 126, 122, 98,
            66, 11, 14, 40, 49, 110, 110, 173, 67, 96, 138, 252
    };
    private static final String DEFAULT_BROWSER =
            "1536|742|1536|864|0|0|0|0|1536|864|1536|864|1536|742|24|24|MacIntel";

    private final String browser;
    private final int browserLen;
    private final int[] browserCode;

    public Abogus() {
        this(DEFAULT_BROWSER);
    }

    public Abogus(String browser) {
        this.browser = browser;
        this.browserLen = browser.length();
        this.browserCode = new int[browserLen];
        for (int i = 0; i < browserLen; i++) {
            this.browserCode[i] = browser.charAt(i) & 0xFF;
        }
    }

    public String getValue(String urlParams) {
        return getValue(urlParams, "GET", 0L, 0L, null);
    }

    /**
     * @param urlParams 已 urlencode 的参数串
     * @param method    HTTP 方法
     * @param startTime 起始毫秒时间戳，0 表示当前时间
     * @param endTime   结束毫秒时间戳，0 表示起始时间 + 4~8ms
     * @param randoms   三个随机数（测试时固定），null 表示随机生成
     */
    public String getValue(String urlParams, String method, long startTime, long endTime, double[] randoms) {
        byte[] part1 = generateString1(randoms);
        byte[] part2 = generateString2(urlParams, method, startTime, endTime);
        byte[] combined = new byte[part1.length + part2.length];
        System.arraycopy(part1, 0, combined, 0, part1.length);
        System.arraycopy(part2, 0, combined, part1.length, part2.length);
        return encode(combined, CHARSET_S4);
    }

    // ---- 字符串 1：三段随机特征 ----

    private byte[] generateString1(double[] randoms) {
        double[] r = randoms != null && randoms.length >= 3 ? randoms : new double[]{
                ThreadLocalRandom.current().nextDouble() * 10000,
                ThreadLocalRandom.current().nextDouble() * 10000,
                ThreadLocalRandom.current().nextDouble() * 10000
        };
        int[] a = list1(r[0]);
        int[] b = list2(r[1]);
        int[] c = list3(r[2]);
        byte[] out = new byte[12];
        int p = 0;
        for (int v : a) {
            out[p++] = (byte) (v & 0xFF);
        }
        for (int v : b) {
            out[p++] = (byte) (v & 0xFF);
        }
        for (int v : c) {
            out[p++] = (byte) (v & 0xFF);
        }
        return out;
    }

    private static int[] list1(double randomNum) {
        return randomList(randomNum, 170, 85, 1, 2, 5, 45 & 170);
    }

    private static int[] list2(double randomNum) {
        return randomList(randomNum, 170, 85, 1, 0, 0, 0);
    }

    private static int[] list3(double randomNum) {
        return randomList(randomNum, 170, 85, 1, 0, 5, 0);
    }

    private static int[] randomList(double r, int b, int c, int d, int e, int f, int g) {
        int v1 = ((int) r) & 0xFF;
        int v2 = ((int) r) >> 8;
        return new int[]{
                (v1 & b) | d,
                (v1 & c) | e,
                (v2 & b) | f,
                (v2 & c) | g
        };
    }

    // ---- 字符串 2：时间戳 + SM3 摘要 + RC4 ----

    private byte[] generateString2(String urlParams, String method, long startTime, long endTime) {
        int[] a = list4List(urlParams, method, startTime, endTime);
        int check = 0;
        for (int v : a) {
            check ^= v;
        }
        byte[] data = new byte[a.length + browserCode.length + 1];
        int p = 0;
        for (int v : a) {
            data[p++] = (byte) (v & 0xFF);
        }
        for (int v : browserCode) {
            data[p++] = (byte) (v & 0xFF);
        }
        data[p] = (byte) (check & 0xFF);
        return Rc4.crypt(new byte[]{'y'}, data);
    }

    private int[] list4List(String urlParams, String method, long startTime, long endTime) {
        long start = startTime != 0 ? startTime : System.currentTimeMillis();
        long end = endTime != 0 ? endTime : start + ThreadLocalRandom.current().nextInt(4, 9);
        int[] paramsArr = generateParamsCode(urlParams);
        int[] methodArr = generateMethodCode(method);
        return list4(
                (int) ((end >> 24) & 255), paramsArr[21], UA_CODE[23],
                (int) ((end >> 16) & 255), paramsArr[22], UA_CODE[24],
                (int) ((end >> 8) & 255), (int) (end & 255),
                (int) ((start >> 24) & 255), (int) ((start >> 16) & 255),
                (int) ((start >> 8) & 255), (int) (start & 255),
                methodArr[21], methodArr[22],
                (int) ((end >>> 32) & 0xFF), (int) ((start >>> 32) & 0xFF),
                browserLen
        );
    }

    private static int[] list4(int a, int b, int c, int d, int e, int f, int g, int h, int i, int j,
                               int k, int m, int n, int o, int p, int q, int r) {
        return new int[]{
                44, a, 0, 0, 0, 0, 24, b, n, 0, c, d, 0, 0, 0, 1, 0, 239,
                e, o, f, g, 0, 0, 0, 0, h, 0, 0, 14, i, j, 0, k, m, 3, p, 1,
                q, 1, r, 0, 0, 0
        };
    }

    private static int[] generateMethodCode(String method) {
        return sm3ToArray(sm3ToArray(method + END_STRING));
    }

    private static int[] generateParamsCode(String params) {
        return sm3ToArray(sm3ToArray(params + END_STRING));
    }

    private static int[] sm3ToArray(String data) {
        return digestToArray(Sm3.digest(data.getBytes(StandardCharsets.UTF_8)));
    }

    private static int[] sm3ToArray(int[] data) {
        byte[] bytes = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            bytes[i] = (byte) (data[i] & 0xFF);
        }
        return sm3ToArray(bytes);
    }

    private static int[] sm3ToArray(byte[] data) {
        return digestToArray(Sm3.digest(data));
    }

    private static int[] digestToArray(byte[] digest) {
        int[] out = new int[digest.length];
        for (int i = 0; i < digest.length; i++) {
            out[i] = digest[i] & 0xFF;
        }
        return out;
    }

    // ---- 自定义 Base64 编码 ----

    private static String encode(byte[] data, String charset) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (int i = 0; i < data.length; i += 3) {
            int remaining = data.length - i;
            int b0 = data[i] & 0xFF;
            if (remaining >= 3) {
                int n = (b0 << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
                sb.append(charset.charAt((n >> 18) & 63));
                sb.append(charset.charAt((n >> 12) & 63));
                sb.append(charset.charAt((n >> 6) & 63));
                sb.append(charset.charAt(n & 63));
            } else if (remaining == 2) {
                int n = (b0 << 16) | ((data[i + 1] & 0xFF) << 8);
                sb.append(charset.charAt((n >> 18) & 63));
                sb.append(charset.charAt((n >> 12) & 63));
                sb.append(charset.charAt((n >> 6) & 63));
            } else {
                int n = b0 << 16;
                sb.append(charset.charAt((n >> 18) & 63));
                sb.append(charset.charAt((n >> 12) & 63));
            }
        }
        int padding = (4 - sb.length() % 4) % 4;
        for (int i = 0; i < padding; i++) {
            sb.append('=');
        }
        return sb.toString();
    }
}