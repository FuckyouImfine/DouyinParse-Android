package com.douyinparse.app.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * 抖音 X-Bogus 签名算法（移植自本项目 xbogus.py）。
 * 计算流程：UA + URL 参数双重 MD5 → 时间戳/常量拼装 → RC4 → 自定义码表编码。
 */
public final class Xbogus {

    private static final String CHARSET =
            "Dkdpgh4ZKsQB80/Mfvw36XI1R25-WUAlEi7NLboqYTOPuzmFjJnryx9HVGcaStCe=";
    private static final byte[] UA_KEY = {0x00, 0x01, 0x0c};
    private static final int CT = 536919696;
    private static final int[] CHAR_MAP = new int[128];

    static {
        for (int i = 0; i < 10; i++) {
            CHAR_MAP['0' + i] = i;
        }
        for (int i = 0; i < 6; i++) {
            CHAR_MAP['a' + i] = 10 + i;
        }
    }

    private final String userAgent;

    public Xbogus(String userAgent) {
        this.userAgent = userAgent;
    }

    /** 返回 “原参数串&X-Bogus=xxx”。 */
    public String getSignedParams(String urlPath) {
        return getSignedParams(urlPath, System.currentTimeMillis() / 1000L);
    }

    public String getSignedParams(String urlPath, long timerSeconds) {
        return urlPath + "&X-Bogus=" + getValue(urlPath, timerSeconds);
    }

    public String getValue(String urlPath, long timerSeconds) {
        byte[] uaBytes = userAgent.getBytes(StandardCharsets.ISO_8859_1);
        byte[] rc4Encrypted = Rc4.crypt(UA_KEY, uaBytes);
        int[] array1 = md5StrToArray(md5Hex(Base64.getEncoder().encode(rc4Encrypted)));

        int[] array2 = md5StrToArray(md5Hex(md5StrToArrayBytes("d41d8cd98f00b204e9800998ecf8427e")));

        int[] urlPathArray = md5Encrypt(urlPath);

        long timer = timerSeconds;
        int[] payload = new int[19];
        payload[0] = 64;
        payload[1] = 0; // Python 中为浮点数 0.00390625，int() 后为 0
        payload[2] = 1;
        payload[3] = 12;
        payload[4] = urlPathArray[14];
        payload[5] = urlPathArray[15];
        payload[6] = array2[14];
        payload[7] = array2[15];
        payload[8] = array1[14];
        payload[9] = array1[15];
        payload[10] = (int) ((timer >> 24) & 255);
        payload[11] = (int) ((timer >> 16) & 255);
        payload[12] = (int) ((timer >> 8) & 255);
        payload[13] = (int) (timer & 255);
        payload[14] = (CT >> 24) & 255;
        payload[15] = (CT >> 16) & 255;
        payload[16] = (CT >> 8) & 255;
        payload[17] = CT & 255;

        int xor = 0;
        for (int i = 0; i < 18; i++) {
            xor ^= payload[i];
        }
        payload[18] = xor;

        byte[] plain = new byte[payload.length];
        for (int i = 0; i < payload.length; i++) {
            plain[i] = (byte) (payload[i] & 0xFF);
        }

        // 注意：Python 实现中 0x02/0xFF 前缀在 RC4 之后拼接，不参与加密
        byte[] encrypted = Rc4.crypt(new byte[]{(byte) 0xFF}, plain);
        byte[] garbled = new byte[encrypted.length + 2];
        garbled[0] = 2;
        garbled[1] = (byte) 0xFF;
        System.arraycopy(encrypted, 0, garbled, 2, encrypted.length);

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < garbled.length; i += 3) {
            int a1 = garbled[i] & 0xFF;
            int a2 = i + 1 < garbled.length ? garbled[i + 1] & 0xFF : 0;
            int a3 = i + 2 < garbled.length ? garbled[i + 2] & 0xFF : 0;
            int x = (a1 << 16) | (a2 << 8) | a3;
            sb.append(CHARSET.charAt((x >> 18) & 63));
            sb.append(CHARSET.charAt((x >> 12) & 63));
            sb.append(CHARSET.charAt((x >> 6) & 63));
            sb.append(CHARSET.charAt(x & 63));
        }
        return sb.toString();
    }

    private static int[] md5Encrypt(String urlPath) {
        String first = md5Hex(urlPath.getBytes(StandardCharsets.ISO_8859_1));
        String second = md5Hex(md5StrToArrayBytes(first));
        return md5StrToArray(second);
    }

    private static byte[] md5StrToArrayBytes(String md5Str) {
        if (md5Str.length() > 32) {
            byte[] out = new byte[md5Str.length()];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) (md5Str.charAt(i) & 0xFF);
            }
            return out;
        }
        byte[] out = new byte[md5Str.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int high = CHAR_MAP[md5Str.charAt(i * 2) & 0x7F];
            int low = CHAR_MAP[md5Str.charAt(i * 2 + 1) & 0x7F];
            out[i] = (byte) ((high << 4) | low);
        }
        return out;
    }

    private static int[] md5StrToArray(String md5Str) {
        byte[] bytes = md5StrToArrayBytes(md5Str);
        int[] out = new int[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            out[i] = bytes[i] & 0xFF;
        }
        return out;
    }

    private static String md5Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(32);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 不可用", e);
        }
    }
}