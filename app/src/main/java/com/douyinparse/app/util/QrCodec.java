package com.douyinparse.app.util;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * 二维码解码与重绘。
 *
 * <p>抖音网页返回的二维码是一张 512×512 的 data:image 图片。网页只负责提供二维码内容，
 * App 用 ZXing 解出内容后重新绘制成清晰的大图，避免直接放大网页图片发虚。
 */
public final class QrCodec {

    public static final int DEFAULT_SIZE = 640;
    private static final int MARGIN = 4;
    private static final int QR_FOREGROUND = Color.rgb(11, 11, 15);
    private static final int QR_BACKGROUND = Color.WHITE;

    private QrCodec() {
    }

    /**
     * 解码二维码图片，失败返回 null。透明背景先铺白，避免透明像素被当成黑色。
     */
    public static String decode(Bitmap bitmap) {
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return null;
        }
        Bitmap source = bitmap;
        if (bitmap.hasAlpha()) {
            source = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(source);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(bitmap, 0, 0, null);
        }

        int width = source.getWidth();
        int height = source.getHeight();
        int[] pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");

        try {
            LuminanceSource luminance = new RGBLuminanceSource(width, height, pixels);
            BinaryBitmap binary = new BinaryBitmap(new HybridBinarizer(luminance));
            Result result = new MultiFormatReader().decode(binary, hints);
            String text = result.getText();
            return text == null || text.trim().isEmpty() ? null : text;
        } catch (Exception e) {
            return null;
        } finally {
            if (source != bitmap) {
                source.recycle();
            }
        }
    }

    /**
     * 把二维码内容重新绘制成指定边长的清晰二维码。
     */
    public static Bitmap render(String content, int size) {
        if (content == null || content.trim().isEmpty() || size <= 0) {
            return null;
        }
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.MARGIN, MARGIN);
            BitMatrix matrix = new QRCodeWriter().encode(
                    content, BarcodeFormat.QR_CODE, size, size, hints);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                int offset = y * width;
                for (int x = 0; x < width; x++) {
                    pixels[offset + x] = matrix.get(x, y) ? QR_FOREGROUND : QR_BACKGROUND;
                }
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    public static Bitmap render(String content) {
        return render(content, DEFAULT_SIZE);
    }
}