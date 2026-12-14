package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.graphics.Bitmap;

import com.douyinparse.app.util.QrCodec;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class QrCodecTest {

    private static final String CONTENT = "https://v.douyin.com/test-qr/?hide_nav_bar=1";

    @Test
    public void renderThenDecodeReturnsSameContent() {
        Bitmap bitmap = QrCodec.render(CONTENT, 640);
        assertNotNull("应能生成二维码", bitmap);
        assertEquals("重新生成后应能解出原内容", CONTENT, QrCodec.decode(bitmap));
    }

    @Test
    public void decodeAcceptsScaledQrImage() {
        Bitmap bitmap = QrCodec.render(CONTENT, 512);
        assertNotNull(bitmap);
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, 232, 232, true);
        assertEquals(CONTENT, QrCodec.decode(scaled));
    }

    @Test
    public void invalidInputReturnsNull() {
        assertNull(QrCodec.decode(null));
        assertNull(QrCodec.render("", 640));
        assertNull(QrCodec.render(null, 640));
    }
}