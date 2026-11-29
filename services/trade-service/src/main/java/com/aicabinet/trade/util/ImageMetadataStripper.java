package com.aicabinet.trade.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.Locale;

/**
 * 上传图片时剥离 EXIF/GPS 等元数据，避免补货员位置等信息泄露。
 * 通过无元数据重编码实现。WA-055（2026-11-29）fail-closed：可解码类型解不出图像
 * （伪造/损坏内容）一律抛 {@link IllegalArgumentException} 由调用方转 400，
 * 不再「原样保留」宽容放行；仅 webp 等无 reader/writer 类型按拍板保留透传。
 */
public final class ImageMetadataStripper {
    private static final Logger log = LoggerFactory.getLogger(ImageMetadataStripper.class);

    /**
     * R15-L2：解压炸弹防线。5MB 的 JPEG 可声明 40000×40000 像素，{@code ImageIO.read}
     * 会按全尺寸分配 TYPE_INT_RGB（≈6.4GB）——单请求即可打爆 trade-service 堆。
     * 解码前先只读图片 header 探测尺寸（不解码像素），超限即拒。
     */
    static final int MAX_DIMENSION = 8000;
    static final long MAX_PIXELS = 32_000_000L;

    private ImageMetadataStripper() {
    }

    /**
     * @param bytes       原始图片字节
     * @param contentType MIME，如 image/jpeg
     * @return 去元数据后的字节
     * @throws OversizedImageException  图片声明尺寸超上限（调用方应转 400，不得静默放行）
     * @throws IllegalArgumentException 字节为空，或声明的是可解码图片类型却解不出图像
     *                                  （伪造/损坏内容，WA-055 fail-closed：调用方应转 400 拒收，
     *                                  不得「原样保留」进台账）
     */
    public static byte[] strip(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) {
            // 空字节没有任何真实图片可言，按伪造拒收（WA-055）
            throw new IllegalArgumentException("图片内容解码失败，请上传真实图片文件");
        }
        String format = formatName(contentType);
        if (format == null) {
            // WA-055 拍板（2026-11-29）：webp 等 JDK 无 reader/writer 的类型保留透传——
            // 真实 webp 是真图片，拒收会误伤（报「请上传真实图片」语义不成立）。
            // 该路径残留「声明 webp 的非图片字节」进台账的风险，由运营侧人工核对兜底。
            return bytes;
        }
        try {
            assertDecodableSize(bytes, format);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) {
                // 声明 image/jpeg 却解不出图（典型：纯文本/HTML 伪装）——fail-closed 拒收（WA-055）
                throw new IllegalArgumentException("图片内容解码失败，请上传真实图片文件");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length);
            if ("jpg".equals(format) || "jpeg".equals(format)) {
                // JPEG 无 alpha；重编码为无 EXIF/GPS 的标准 RGB
                writeJpeg(toRgb(image), out);
            } else if (!ImageIO.write(image, format, out)) {
                // PNG/GIF：ImageIO.write 默认不写 EXIF；保留原像素（含 alpha）
                return bytes;
            }
            byte[] cleaned = out.toByteArray();
            return cleaned.length > 0 ? cleaned : bytes;
        } catch (OversizedImageException e) {
            // 超限必须上抛：吞掉就走「原样返回」= 炸弹照收（R15-L2）
            throw e;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            // 解码/重编码过程异常同样 fail-closed（WA-055）：宁可 400 重传，不收脏文件
            log.warn("strip image metadata failed, reject upload: {}", e.toString());
            throw new IllegalArgumentException("图片内容解码失败，请上传真实图片文件");
        }
    }

    /** 图片声明尺寸超上限（调用方转 400 拒收）。 */
    public static final class OversizedImageException extends RuntimeException {
        public OversizedImageException(String message) {
            super(message);
        }
    }

    /** 只读 header 探测尺寸，不解码像素——防解压炸弹（R15-L2）。 */
    private static void assertDecodableSize(byte[] bytes, String format) throws Exception {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
        if (!readers.hasNext()) {
            return; // 无 reader 时后续 ImageIO.read 也会失败，走既有宽容路径
        }
        ImageReader reader = readers.next();
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(in);
            int w = reader.getWidth(0);
            int h = reader.getHeight(0);
            if (w > MAX_DIMENSION || h > MAX_DIMENSION || (long) w * h > MAX_PIXELS) {
                throw new OversizedImageException(
                        "图片尺寸 " + w + "x" + h + " 超出上限 " + MAX_DIMENSION + "px/" + MAX_PIXELS + "px");
            }
        } finally {
            reader.dispose();
        }
    }

    private static BufferedImage toRgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_RGB) {
            return src;
        }
        BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        rgb.createGraphics().drawImage(src, 0, 0, java.awt.Color.WHITE, null);
        return rgb;
    }

    private static void writeJpeg(BufferedImage image, ByteArrayOutputStream out) throws Exception {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            ImageIO.write(image, "jpg", out);
            return;
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(0.92f);
            }
            // IIOImage 不传 metadata → 无 EXIF/GPS
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    private static String formatName(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String type = contentType.trim().toLowerCase(Locale.ROOT);
        int semi = type.indexOf(';');
        if (semi > 0) {
            type = type.substring(0, semi).trim();
        }
        return switch (type) {
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/png" -> "png";
            case "image/gif" -> "gif";
            // WebP 标准 JDK ImageIO 通常无 writer，跳过以免损坏
            default -> null;
        };
    }
}
