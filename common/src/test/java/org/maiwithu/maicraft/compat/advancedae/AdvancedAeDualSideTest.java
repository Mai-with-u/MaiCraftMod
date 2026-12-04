// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import org.junit.jupiter.api.Test;

/**
 * 验证高级 AE（AdvancedAE）双端读写接口与客户端类加载隔离：
 * 确认带角色参数的双端重载可被服务端直调实现覆写并向下回退，
 * 同时确认 common 零客户端引用且 neoforge 仅在隔离类中引用客户端 GUI 与单机实例。
 */
class AdvancedAeDualSideTest {

    @Test
    void 带角色参数的双端重载默认回退并允许服务端覆写() {
        List<String> calls = new ArrayList<>();
        AdvancedAeReads delegateOnly = new AdvancedAeReads() {
            @Override public Optional<ChamberView> chamberAt(Level level, BlockPos at) {
                return Optional.empty();
            }

            @Override public List<Integer> menuSlotsOf(String semanticId) {
                calls.add("slots:" + semanticId);
                return List.of(3);
            }

            @Override public Optional<ChamberMenuView> openChamberMenu() {
                calls.add("chamberMenu");
                return Optional.empty();
            }

            @Override public Optional<Set<String>> openOutputDirections() {
                calls.add("outputDirs");
                return Optional.of(Set.of("top"));
            }

            @Override public boolean sendAutoExportToggle() {
                calls.add("autoExport");
                return true;
            }

            @Override public boolean sendClearFluidIn() {
                calls.add("clearIn");
                return true;
            }

            @Override public boolean sendClearFluidOut() {
                calls.add("clearOut");
                return true;
            }

            @Override public boolean sendOpenOutputDirection() {
                calls.add("openOutDir");
                return true;
            }

            @Override public boolean sendToggleOutputSide(String relativeSide) {
                calls.add("toggle:" + relativeSide);
                return true;
            }

            @Override public boolean sendReturnToParentMenu() {
                calls.add("returnParent");
                return true;
            }
        };

        Player noPlayer = null;
        assertEquals(List.of(3), delegateOnly.menuSlotsOf(noPlayer, "MACHINE_INPUT"));
        assertTrue(delegateOnly.openChamberMenu(noPlayer).isEmpty());
        assertEquals(Optional.of(Set.of("top")), delegateOnly.openOutputDirections(noPlayer));
        assertTrue(delegateOnly.sendAutoExportToggle(noPlayer));
        assertTrue(delegateOnly.sendClearFluidIn(noPlayer));
        assertTrue(delegateOnly.sendClearFluidOut(noPlayer));
        assertTrue(delegateOnly.sendOpenOutputDirection(noPlayer));
        assertTrue(delegateOnly.sendToggleOutputSide(noPlayer, "left"));
        assertTrue(delegateOnly.sendReturnToParentMenu(noPlayer));
        assertEquals(List.of("slots:MACHINE_INPUT", "chamberMenu", "outputDirs", "autoExport",
                "clearIn", "clearOut", "openOutDir", "toggle:left", "returnParent"), calls);
    }

    @Test
    void 公共与服务端可读路径不泄漏客户端类导入() throws IOException {
        // 公共目录完全不出现任何客户端导入；NeoForge 目录仅允许 AdvancedAeClientOnly 持有客户端 GUI 与 Minecraft 单例。
        assertNoClientImports(Path.of("src/main/java/org/maiwithu/maicraft/compat/advancedae"), Set.of());
        assertNoClientImports(Path.of("../neoforge/src/main/java/org/maiwithu/maicraft/neoforge/compat/advancedae"),
                Set.of("AdvancedAeClientOnly.java"));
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
