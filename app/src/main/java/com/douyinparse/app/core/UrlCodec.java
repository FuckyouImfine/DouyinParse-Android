package com.douyinparse.app.core;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * URL 编码工具，行为与 Python 的 urllib.parse.urlencode（quote_plus, safe=''）保持一致。
 * Java 自带 URLEncoder 会保留 '*'、编码 '~'，与 Python 不同，会导致签名不一致，因此自行实现。
 */
public final class UrlCodec {

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private UrlCodec() {
    }

    /** quote(s, safe='')，空格编码为 %20。 */
    public static String quote(String s) {
        return encode(s, false);
    }

    /** quote_plus(s, safe='')，空格编码为 '+'。 */
    public static String quotePlus(String s) {
        return encode(s, true);
    }

    private static String encode(String s, boolean spaceAsPlus) {
        if (s == null) {
            return "";
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (byte value : bytes) {
            int c = value & 0xFF;
            boolean unreserved = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~';
            if (unreserved) {
                sb.append((char) c);
            } else if (c == ' ' && spaceAsPlus) {
                sb.append('+');
            } else {
                sb.append('%').append(HEX[c >> 4]).append(HEX[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    /** 按插入顺序拼装查询串，等价于 Python 的 urlencode(dict)。 */
    public static String urlEncode(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(quotePlus(entry.getKey())).append('=').append(quotePlus(entry.getValue()));
        }
        return sb.toString();
    }
}