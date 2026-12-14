package com.douyinparse.app.core;

/**
 * SM3 国密哈希（纯 Java 实现，与 Python gmssl 的 sm3_hash 输出一致）。
 */
public final class Sm3 {

    private static final int[] IV = {
            0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600,
            0xA96F30BC, 0x163138AA, 0xE38DEE4D, 0xB0FB0E4E
    };

    private Sm3() {
    }

    public static byte[] digest(byte[] message) {
        byte[] msg = message == null ? new byte[0] : message;
        int len = msg.length;
        int blockCount = ((len + 8) >>> 6) + 1;
        byte[] buf = new byte[blockCount * 64];
        System.arraycopy(msg, 0, buf, 0, len);
        buf[len] = (byte) 0x80;
        long bitLen = (long) len * 8L;
        for (int i = 0; i < 8; i++) {
            buf[buf.length - 1 - i] = (byte) (bitLen >>> (8 * i));
        }

        int[] v = IV.clone();
        int[] w = new int[68];
        int[] w1 = new int[64];

        for (int b = 0; b < blockCount; b++) {
            int off = b * 64;
            for (int j = 0; j < 16; j++) {
                int p = off + 4 * j;
                w[j] = ((buf[p] & 0xFF) << 24) | ((buf[p + 1] & 0xFF) << 16)
                        | ((buf[p + 2] & 0xFF) << 8) | (buf[p + 3] & 0xFF);
            }
            for (int j = 16; j < 68; j++) {
                w[j] = p1(w[j - 16] ^ w[j - 9] ^ rotl(w[j - 3], 15))
                        ^ rotl(w[j - 13], 7) ^ w[j - 6];
            }
            for (int j = 0; j < 64; j++) {
                w1[j] = w[j] ^ w[j + 4];
            }

            int a = v[0], bb = v[1], c = v[2], d = v[3];
            int e = v[4], f = v[5], g = v[6], h = v[7];

            for (int j = 0; j < 64; j++) {
                int t = j < 16 ? 0x79CC4519 : 0x7A879D8A;
                int ss1 = rotl(rotl(a, 12) + e + rotl(t, j % 32), 7);
                int ss2 = ss1 ^ rotl(a, 12);
                int tt1 = ff(a, bb, c, j) + d + ss2 + w1[j];
                int tt2 = gg(e, f, g, j) + h + ss1 + w[j];

                d = c;
                c = rotl(bb, 9);
                bb = a;
                a = tt1;
                h = g;
                g = rotl(f, 19);
                f = e;
                e = p0(tt2);
            }

            v[0] ^= a;
            v[1] ^= bb;
            v[2] ^= c;
            v[3] ^= d;
            v[4] ^= e;
            v[5] ^= f;
            v[6] ^= g;
            v[7] ^= h;
        }

        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            out[4 * i] = (byte) (v[i] >>> 24);
            out[4 * i + 1] = (byte) (v[i] >>> 16);
            out[4 * i + 2] = (byte) (v[i] >>> 8);
            out[4 * i + 3] = (byte) v[i];
        }
        return out;
    }

    /** 十六进制小写摘要，便于与 Python 端比对。 */
    public static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static int rotl(int x, int n) {
        return (x << n) | (x >>> (32 - n));
    }

    private static int ff(int x, int y, int z, int j) {
        return j < 16 ? (x ^ y ^ z) : ((x & y) | (x & z) | (y & z));
    }

    private static int gg(int x, int y, int z, int j) {
        return j < 16 ? (x ^ y ^ z) : ((x & y) | (~x & z));
    }

    private static int p0(int x) {
        return x ^ rotl(x, 9) ^ rotl(x, 17);
    }

    private static int p1(int x) {
        return x ^ rotl(x, 15) ^ rotl(x, 23);
    }
}