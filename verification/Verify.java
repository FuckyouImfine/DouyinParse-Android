import com.douyinparse.app.core.Abogus;
import com.douyinparse.app.core.Sm3;
import com.douyinparse.app.core.UrlCodec;
import com.douyinparse.app.core.Xbogus;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 与 Python 端 vectors.json 对齐的离线校验程序（不打包进 APK）。
 */
public class Verify {

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";

    public static void main(String[] args) {
        // 1) SM3 已知向量
        check("sm3(abc)", Sm3.hex(Sm3.digest("abc".getBytes(StandardCharsets.UTF_8))),
                "66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0");
        check("sm3(抖音 a_bogus)", Sm3.hex(Sm3.digest("抖音 a_bogus".getBytes(StandardCharsets.UTF_8))),
                "ca2e25883efb5fa9f331785ce916fb25d9af7d09a3b099216f64f210d11610e7");

        // 2) 与 Python 相同的参数顺序
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put("device_platform", "webapp");
        params.put("aid", "6383");
        params.put("channel", "channel_pc_web");
        params.put("pc_client_type", "1");
        params.put("version_code", "190500");
        params.put("version_name", "19.5.0");
        params.put("cookie_enabled", "true");
        params.put("browser_language", "zh-CN");
        params.put("browser_platform", "Win32");
        params.put("browser_name", "Edge");
        params.put("browser_online", "true");
        params.put("engine_name", "Blink");
        params.put("os_name", "Windows");
        params.put("os_version", "10");
        params.put("platform", "PC");
        params.put("screen_width", "1920");
        params.put("screen_height", "1080");
        params.put("aweme_id", "7345492945006595379");

        String paramStr = UrlCodec.urlEncode(params);
        check("param_str", paramStr, EXPECTED_PARAM_STR);

        // 3) A-Bogus 固定随机数/时间戳
        Abogus abogus = new Abogus();
        String a1 = abogus.getValue(paramStr, "GET", 1700000000000L, 1700000000005L,
                new double[]{1234.5678, 2345.6789, 3456.7891});
        check("a_bogus #1", a1, EXPECTED_A1);
        String a2 = abogus.getValue(paramStr, "GET", 1700000000000L, 1700000000009L,
                new double[]{9999.1234, 1.5, 8765.4321});
        check("a_bogus #2", a2, EXPECTED_A2);

        // 4) X-Bogus 固定时间戳
        Xbogus xbogus = new Xbogus(UA);
        check("x_bogus #1", xbogus.getValue(paramStr, 1700000000L), EXPECTED_X1);
        check("x_bogus #2", xbogus.getValue(paramStr, 1700000001L), EXPECTED_X2);
        check("x_bogus signed", xbogus.getSignedParams(paramStr, 1700000000L),
                paramStr + "&X-Bogus=" + EXPECTED_X1);

        // 5) URL 编码与 Python quote_plus 一致
        check("urlencode special", UrlCodec.quotePlus("a b/~*中"), "a+b%2F~%2A%E4%B8%AD");
        check("quote a_bogus", UrlCodec.quote("ab+/="), "ab%2B%2F%3D");
    }

    private static final String EXPECTED_PARAM_STR =
            "device_platform=webapp&aid=6383&channel=channel_pc_web&pc_client_type=1&version_code=190500"
                    + "&version_name=19.5.0&cookie_enabled=true&browser_language=zh-CN&browser_platform=Win32"
                    + "&browser_name=Edge&browser_online=true&engine_name=Blink&os_name=Windows&os_version=10"
                    + "&platform=PC&screen_width=1920&screen_height=1080&aweme_id=7345492945006595379";

    private static final String EXPECTED_A1 =
            "E7mhBdLkdD2kDDyh56KLfY3q6AuVYmQI0SVkMD2f3-DOqL39HMYh9exoIBGvXY8jwG/-IeEjy4hbT3ohrQ2y0Hwf9W0L/25ksDSkKl5Q5xSSs1X9eghgJ04qmkt5SMx2RvB-rOXmqhZHKRbp09oHmhK4b1dzFgf3qJLzOj==";
    private static final String EXPECTED_A2 =
            "djWqBfgkDDDThVWD56KLfY3q6AuVYmQI0SVkMD2f3-DOqL39HMYs9exoIBGvXY8jwG/-IeEjy4hbT3ohrQ2y0Hwf9W0L/25ksDSkKl5Q5xSSs1X9eghgJ04qmkt5SMx2RvB-rOXmqhZHKRbp09oHmhK4b1dzFgf3qJLzTj==";
    private static final String EXPECTED_X1 = "DFSzswVYgn0ANapNtmWx-e9WX7jS";
    private static final String EXPECTED_X2 = "DFSzswVYgn0ANapNtmWx-F9WX7jt";

    private static void check(String name, String actual, String expected) {
        boolean ok = Objects.equals(actual, expected);
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name);
        if (!ok) {
            System.out.println("   expected: " + expected);
            System.out.println("   actual  : " + actual);
        }
    }
}