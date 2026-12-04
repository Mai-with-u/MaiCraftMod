// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import net.minecraft.world.entity.player.Player;

import org.junit.jupiter.api.Test;

/**
 * 验证 AE2 扩展（ExtendedAE）双端读写接口与客户端类加载隔离：
 * 确认所有带角色参数的双端菜单读与动作派发重载可安全回退及覆写，
 * 同时确认公共模块零客户端类依赖，NeoForge 仅在客户端隔离类中触碰本地玩家。
 */
class ExtendedAeDualSideTest {

    @Test
    void 菜单与发包双端重载默认回退到无参入口() {
        List<String> calls = new ArrayList<>();
        ExtendedAeReads reads = new ExtendedAeReads() {
            @Override public boolean isMenuOpen() {
                calls.add("isMenuOpen");
                return true;
            }

            @Override public List<Integer> enabledSlotsOf(String semanticId) {
                calls.add("enabled:" + semanticId);
                return List.of(1, 2);
            }

            @Override public List<Integer> allSlotsOf(String semanticId) {
                calls.add("all:" + semanticId);
                return List.of(1, 2, 3);
            }

            @Override public boolean sendConfigButton(String settingName, boolean backwards) {
                calls.add("cfg:" + settingName + ":" + backwards);
                return true;
            }

            @Override public boolean sendGenericAction(String action, Object... args) {
                calls.add("act:" + action + ":" + args.length);
                return true;
            }

            @Override public boolean sendUpdatePage(int page) {
                calls.add("page:" + page);
                return true;
            }

            @Override public boolean sendEmptyItemToTank(int tankSlotIndex) {
                calls.add("tank:" + tankSlotIndex);
                return true;
            }
        };

        Player noPlayer = null;
        assertTrue(reads.isMenuOpen(noPlayer));
        assertEquals(List.of(1, 2), reads.enabledSlotsOf(noPlayer, "MACHINE_INPUT"));
        assertEquals(List.of(1, 2, 3), reads.allSlotsOf(noPlayer, "MACHINE_INPUT"));
        assertTrue(reads.sendConfigButton(noPlayer, "AUTO_EXPORT", false));
        assertTrue(reads.sendGenericAction(noPlayer, "set_stack_size", 64));
        assertTrue(reads.sendUpdatePage(noPlayer, 2));
        assertTrue(reads.sendEmptyItemToTank(noPlayer, 4));
        assertEquals(List.of("isMenuOpen", "enabled:MACHINE_INPUT", "all:MACHINE_INPUT",
                "cfg:AUTO_EXPORT:false", "act:set_stack_size:1", "page:2", "tank:4"), calls);
    }

    @Test
    void 公共与服务端可读路径不泄漏客户端类导入() throws IOException {
        assertNoClientImports(Path.of("src/main/java/org/maiwithu/maicraft/compat/extendedae"), Set.of());
        assertNoClientImports(Path.of("../neoforge/src/main/java/org/maiwithu/maicraft/neoforge/compat/extendedae"),
                Set.of("ExtendedAeClientOnly.java"));
    }

    private static void assertNoClientImports(Path root, Set<String> allowedClientOnlyFiles) throws IOException {
        assertTrue(Files.isDirectory(root), "缺少源码目录：" + root);
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> files = walk.filter(path -> path.toString().endsWith(".java")).toList();
            assertFalse(files.isEmpty(), "目录下未找到 Java 源文件：" + root);
            for (Path file : files) {
                if (allowedClientOnlyFiles.contains(file.getFileName().toString())) continue;
                String text = Files.readString(file);
                assertFalse(text.contains("import net.minecraft.client."),
                        file.getFileName() + " 不得直接导入 net.minecraft.client.*");
                assertFalse(text.contains("Minecraft.getInstance"),
                        file.getFileName() + " 不得直接调用 Minecraft.getInstance");
            }
        }
    }
}
