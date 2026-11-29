package com.aicabinet.trade.util;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageMetadataStripperTest {

    @Test
    void strip_jpeg_removesApp1ExifMarker() throws Exception {
        BufferedImage image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.ORANGE);
        g.fillRect(0, 0, 8, 8);
        g.dispose();

        ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", rawOut);
        byte[] plainJpeg = rawOut.toByteArray();

        // 手工注入 APP1 (Exif) 段：SOI + APP1 + 其余
        byte[] withExif = injectFakeExifApp1(plainJpeg);
        assertTrue(containsApp1(withExif), "fixture must contain APP1");

        byte[] cleaned = ImageMetadataStripper.strip(withExif, "image/jpeg");
        assertNotNull(cleaned);
        assertTrue(cleaned.length > 2);
        assertFalse(containsApp1(cleaned), "stripped JPEG must not contain APP1/Exif");
    }

    @Test
    void strip_unknownType_returnsOriginal() {
        byte[] original = new byte[] {1, 2, 3, 4};
        byte[] out = ImageMetadataStripper.strip(original, "image/webp");
        assertTrue(out == original);
    }

    // ── WA-055：解码失败 fail-closed，不再「原样保留」宽容放行 ────────────────

    /** 伪造 image/jpeg 的纯文本字节必须拒收（此前会被原样保留进台账）。 */
    @Test
    void strip_fakeJpegTextBytes_rejected() {
        byte[] fake = "this is definitely not a jpeg image payload".getBytes(StandardCharsets.UTF_8);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ImageMetadataStripper.strip(fake, "image/jpeg"));
        assertTrue(ex.getMessage().contains("图片内容解码失败"),
                "文案应引导上传真实图片: " + ex.getMessage());
    }

    /** 空字节同样 fail-closed：0 字节的「图片」不存在。 */
    @Test
    void strip_emptyBytes_rejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ImageMetadataStripper.strip(new byte[0], "image/png"));
    }

    /** 成功路径不变：真实小 PNG 照常处理（可再解码、非空）。 */
    @Test
    void strip_realPng_stillProcessed() throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 4, 4);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));

        byte[] cleaned = ImageMetadataStripper.strip(out.toByteArray(), "image/png");

        assertNotNull(cleaned);
        assertTrue(cleaned.length > 0);
        assertNotNull(ImageIO.read(new java.io.ByteArrayInputStream(cleaned)),
                "剥离后的 PNG 必须仍可正常解码");
    }

    /** 真实 webp 场景按拍板保留透传（JDK 无 reader/writer，拒收会误伤真图片）。 */
    @Test
    void strip_webpClaimed_bytesPassThroughUnchanged() {
        byte[] original = new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0};
        byte[] out = ImageMetadataStripper.strip(original, "image/webp");
        assertTrue(out == original);
    }

    /** R15-L2：超限尺寸（不解码像素，仅 header 声明即可）必须抛 OversizedImageException 拒收。 */
    @Test
    void strip_oversizedImage_rejected() throws Exception {
        // 8001×2 = 内存仅 KB 级，但宽度超 MAX_DIMENSION(8000)——等价于「5MB 声明 4 万像素宽」的炸弹形态
        BufferedImage wide = new BufferedImage(ImageMetadataStripper.MAX_DIMENSION + 1, 2,
                BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(wide, "jpg", out));
        org.junit.jupiter.api.Assertions.assertThrows(
                ImageMetadataStripper.OversizedImageException.class,
                () -> ImageMetadataStripper.strip(out.toByteArray(), "image/jpeg"));
    }

    /** R15-L2 反向：上限内的正常图片照常处理（不受防线误伤）。 */
    @Test
    void strip_withinLimit_stillProcessed() throws Exception {
        BufferedImage ok = new BufferedImage(ImageMetadataStripper.MAX_DIMENSION, 2,
                BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(ok, "jpg", out));
        byte[] cleaned = ImageMetadataStripper.strip(out.toByteArray(), "image/jpeg");
        assertNotNull(cleaned);
        assertTrue(cleaned.length > 2);
    }

    /** 在 SOI 后插入最小 APP1 段（非合法 Exif，仅用于标记检测）。 */
    private static byte[] injectFakeExifApp1(byte[] jpeg) {
        // JPEG SOI = FF D8；APP1 = FF E1 + length(2) + payload
        byte[] app1 = new byte[] {
                (byte) 0xFF, (byte) 0xE1,
                0x00, 0x10,
                'E', 'x', 'i', 'f', 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0
        };
        byte[] out = new byte[2 + app1.length + (jpeg.length - 2)];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xD8;
        System.arraycopy(app1, 0, out, 2, app1.length);
        System.arraycopy(jpeg, 2, out, 2 + app1.length, jpeg.length - 2);
        return out;
    }

    private static boolean containsApp1(byte[] jpeg) {
        for (int i = 0; i < jpeg.length - 1; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xE1) {
                return true;
            }
        }
        return false;
    }
}
