// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.picture;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.Objects;

/**
 * 干净照片的编码与落盘：把 {@link CameraPicture} 编成不含任何标注的 JPEG，并原子写入本地截图目录。
 *
 * <p>先写临时文件再移动到正式文件名，避免同机宿主在刚收到结果时读到只写了一半的图片。
 */
public final class PhotoFiles {

    /** 干净截图的 JPEG 质量：画质清晰且单张通常在一两百 KB 内，适合本地预览与对外分享。 */
    static final float JPEG_QUALITY = 0.85f;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private PhotoFiles() {}

    /** 把一幅取到的画面编成干净无标注的 JPEG 字节。 */
    public static byte[] encodeJpeg(CameraPicture picture) {
        Objects.requireNonNull(picture, "picture");
        BufferedImage image = new BufferedImage(picture.width(), picture.height(), BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, picture.width(), picture.height(), picture.rgb(), 0, picture.width());
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("这台机器的 Java 没有 JPEG 编码器");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException failure) {
            throw new UncheckedIOException("照片编不成 JPEG", failure);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    /**
     * 把画面编成无标注 JPEG 并原子落盘到指定目录，返回保存后的绝对路径。
     *
     * @param directory 截图保存目录（不存在时自动创建）
     * @param picture   刚取到的游戏画面
     * @param takenAt   拍摄时刻，用于生成带毫秒的时间戳文件名
     */
    public static Path saveJpeg(Path directory, CameraPicture picture, Instant takenAt) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(picture, "picture");
        Objects.requireNonNull(takenAt, "takenAt");
        Files.createDirectories(directory);
        byte[] jpeg = encodeJpeg(picture);
        String stamp = FILE_TIME.format(takenAt.atZone(ZoneId.systemDefault()));
        Path target = uniqueTarget(directory, stamp);
        Path staging = directory.resolve(target.getFileName() + ".tmp");
        try {
            Files.write(staging, jpeg);
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target.toAbsolutePath().normalize();
        } catch (IOException failure) {
            Files.deleteIfExists(staging);
            throw failure;
        }
    }

    // 同一毫秒内连拍时顺延后缀编号，保证不覆盖已有照片。
    private static Path uniqueTarget(Path directory, String stamp) {
        Path first = directory.resolve("photo-" + stamp + ".jpg");
        if (!Files.exists(first)) return first;
        for (int index = 1; index < 1000; index++) {
            Path candidate = directory.resolve("photo-" + stamp + "-" + index + ".jpg");
            if (!Files.exists(candidate)) return candidate;
        }
        return directory.resolve("photo-" + stamp + "-" + System.nanoTime() + ".jpg");
    }
}
