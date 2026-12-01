// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.picture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import javax.imageio.ImageIO;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 干净照片编码与落盘测试：验证无标注 JPEG 可正确解码，且同毫秒连拍会自动顺延文件名避免覆盖。
 */
class PhotoFilesTest {

    @TempDir
    Path tempDir;

    @Test
    void encodesAndSavesCleanJpegAtomicallyWithoutOverwriting() throws IOException {
        int[] rgb = new int[64 * 36];
        for (int i = 0; i < rgb.length; i++) {
            rgb[i] = 0x336699;
        }
        CameraPicture picture = new CameraPicture(64, 36, rgb, 0, 64, 0,
                new Quaternionf(), new Matrix4f().identity(), true, false);
        Instant now = Instant.parse("2026-12-01T12:00:00.123Z");

        Path first = PhotoFiles.saveJpeg(tempDir, picture, now);
        Path second = PhotoFiles.saveJpeg(tempDir, picture, now);

        assertTrue(Files.isRegularFile(first));
        assertTrue(Files.isRegularFile(second));
        assertNotEquals(first, second);
        assertTrue(first.getFileName().toString().endsWith(".jpg"));
        assertTrue(Files.size(first) > 100);

        BufferedImage decoded = ImageIO.read(first.toFile());
        assertEquals(64, decoded.getWidth());
        assertEquals(36, decoded.getHeight());
    }
}
