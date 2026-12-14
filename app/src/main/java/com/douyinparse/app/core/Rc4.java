package com.douyinparse.app.core;

/** RC4 加解密（抖音签名算法中的对称混淆）。 */
public final class Rc4 {

    private Rc4() {
    }

    public static byte[] crypt(byte[] key, byte[] data) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) {
            s[i] = i;
        }
        int j = 0;
        for (int i = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 0xFF;
            int tmp = s[i];
            s[i] = s[j];
            s[j] = tmp;
        }

        byte[] out = new byte[data.length];
        int i = 0;
        j = 0;
        for (int k = 0; k < data.length; k++) {
            i = (i + 1) & 0xFF;
            j = (j + s[i]) & 0xFF;
            int tmp = s[i];
            s[i] = s[j];
            s[j] = tmp;
            int t = (s[i] + s[j]) & 0xFF;
            out[k] = (byte) (data[k] ^ s[t]);
        }
        return out;
    }
}