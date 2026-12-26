// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.view;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.perception.SceneSelf;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 世界记忆观察回包里 contents 的原版 ID 短名写法：裸写省字符（容器记录的物品清单是回包大头），
 * 模组 ID 保留前缀，同一份回包里撞名回全名；contents 以外的字段不动。
 */
class WorldMemoryViewContentsTest {

    private static final Instant NOW = Instant.parse("2026-12-25T05:00:00Z");
    private static final String OVERWORLD = "minecraft:overworld";

    @TempDir
    Path temp;

    private SceneSelf selfAtOrigin() {
        return new SceneSelf(0.5, 64, 0.5, 180f, "北", 20f, 18, 300, 300, null, List.of(), List.of(), true, false);
    }

    private WorldMemory memoryIn(String storeName) {
        return new WorldMemory(new DocumentStore(temp.resolve(storeName)), "a".repeat(64));
    }

    @Test
    void 容器contents的原版ID裸写_模组ID保留前缀_其余字段不动() {
        WorldMemory memory = memoryIn("short.sqlite");
        memory.rememberContainerOpened(new WorldPosition(2, 64, 0, OVERWORLD), "minecraft:chest",
                List.of("minecraft:iron_ingot", "create:gearbox"), NOW);

        JsonObject view = WorldMemoryView.of(memory, selfAtOrigin(), OVERWORLD, null, null, null,
                ignored -> { }, null, List.of());

        JsonObject record = view.getAsJsonArray("records").get(0).getAsJsonObject();
        JsonArray contents = record.getAsJsonArray("contents");
        assertEquals("iron_ingot", contents.get(0).getAsString(), "原版物品 ID 裸写不带 minecraft: 前缀");
        assertEquals("create:gearbox", contents.get(1).getAsString(), "模组 ID 的前缀是语义，保留");
        assertEquals("minecraft:chest", record.get("block").getAsString(), "block 字段不在短名化范围，保留全名");
    }

    @Test
    void 同一份回包里模组撞了同名时原版那条保留全名() {
        WorldMemory memory = memoryIn("clash.sqlite");
        memory.rememberContainerOpened(new WorldPosition(1, 64, 0, OVERWORLD), "minecraft:chest",
                List.of("minecraft:iron_ingot"), NOW);
        memory.rememberContainerOpened(new WorldPosition(30, 64, 0, OVERWORLD), "minecraft:barrel",
                List.of("mymod:iron_ingot"), NOW);

        JsonObject view = WorldMemoryView.of(memory, selfAtOrigin(), OVERWORLD, null, null, null,
                ignored -> { }, null, List.of());

        List<String> allContents = contentsOf(view);
        assertTrue(allContents.contains("minecraft:iron_ingot"), "撞了名的原版 ID 保留全名");
        assertTrue(allContents.contains("mymod:iron_ingot"), "模组 ID 照旧全名");
        assertFalse(allContents.contains("iron_ingot"), "两种写法混在一份里会读错，不裸写");
    }

    // 把回包里每条记录的 contents 摊平成一个清单。
    private static List<String> contentsOf(JsonObject view) {
        List<String> ids = new ArrayList<>();
        for (JsonElement record : view.getAsJsonArray("records")) {
            JsonArray contents = record.getAsJsonObject().getAsJsonArray("contents");
            if (contents == null) continue;
            for (JsonElement id : contents) {
                ids.add(id.getAsString());
            }
        }
        return ids;
    }
}
