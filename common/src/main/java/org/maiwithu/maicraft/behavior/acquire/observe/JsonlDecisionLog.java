// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.function.Supplier;

import com.google.gson.Gson;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 按存档与角色分开的 JSONL 决策日志：只在显式开了目录时创建，每条决策一行，写不进去只记警告。
 * 目录结构是 {@code <根目录>/<存档编号>/<角色>/decisions.jsonl}，默认不写任何文件，也不上传。
 */
final class JsonlDecisionLog implements DecisionLog {

    private static final Logger LOG = LoggerFactory.getLogger(JsonlDecisionLog.class);
    private static final Gson GSON = new Gson();

    private final Path directory;
    private final Supplier<String> character;

    JsonlDecisionLog(Path root, String worldKey, Supplier<String> character) {
        this.directory = root.resolve(safe(worldKey));
        this.character = character;
    }

    @Override public synchronized DecisionTrace begin(ItemRequest request, int carriedAtStart) {
        return new DecisionTrace(this, UUID.randomUUID().toString(), request, carriedAtStart);
    }

    synchronized void record(DecisionRecord record) {
        Path file = directory.resolve(character.get()).resolve("decisions.jsonl");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(DecisionJson.write(record)) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException failed) {
            LOG.warn("[决策记录] 写不进 {}：{}", file, failed.toString());
        }
    }

    // 路径按存档编号与角色分开；只留文件系统安全的字符，不把名字拼进上一层。
    private static String safe(String value) {
        String cleaned = value == null ? "" : value.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.isEmpty()) cleaned = "unknown";
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }
}
