// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Stream;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.compat.ae2.machine.Ae2MachineReads;
import org.maiwithu.maicraft.compat.ae2.part.Ae2PartControl;
import org.maiwithu.maicraft.compat.ae2.tool.Ae2ToolReads;

/**
 * 验证应用能源2（AE2）双端上下文化包装与客户端类加载隔离：
 * 确认未绑定角色时退回无参入口、显式传入角色/世界时直达双端重载，
 * 且除客户端隔离类外全模块不引用任何 Minecraft 或 AE2 客户端专属类。
 */
class Ae2DualSideRoutingTest {

    @Test
    void 显式传入角色与世界时直达双端重载() {
        List<String> calls = new ArrayList<>();
        Ae2MachineReads machineDelegate = new Ae2MachineReads() {
            @Override public boolean sendSetPriority(int priority) {
                calls.add("fallbackPriority:" + priority);
                return true;
            }

            @Override public boolean sendSetPriority(Player player, int priority) {
                calls.add("playerPriority:" + priority);
                return true;
            }

            @Override public boolean sendCpuCancel(Player player) {
                calls.add("playerCpuCancel");
                return true;
            }
        };
        Ae2PartControl partDelegate = new Ae2PartControl() {
            @Override public Optional<AABB> partBox(Level level, BlockPos host, Direction side) { return Optional.empty(); }
            @Override public Optional<ClientPartReading> readClientPart(Level level, BlockPos host, Direction side) {
                return Optional.empty();
            }
            @Override public Optional<OpenMenuSnapshot> readOpenMenu() { return Optional.empty(); }
            @Override public boolean selectKeyType(String keyType, boolean enabled) {
                calls.add("fallbackKeyType:" + keyType);
                return true;
            }
            @Override public boolean selectKeyType(Player player, String keyType, boolean enabled) {
                calls.add("playerKeyType:" + keyType + ":" + enabled);
                return true;
            }
            @Override public boolean setCellWorkbenchFuzzy(String fuzzyMode) { return false; }
            @Override public Optional<ItemStack> filterStackOf(String targetId) { return Optional.empty(); }
            @Override public Optional<String> p2pAttunementOf(ItemStack stack) { return Optional.empty(); }
            @Override public boolean isTransferableCell(ItemStack stack) { return false; }
            @Override public boolean isMemoryCard(ItemStack stack) { return false; }
            @Override public Optional<String> memoryCardP2pType(ItemStack stack) { return Optional.empty(); }
            @Override public OptionalInt memoryCardP2pFrequency(ItemStack stack) { return OptionalInt.empty(); }
            @Override public boolean isMenuType(AbstractContainerMenu menu, String menuTypeId) { return false; }
            @Override public boolean isFluidContainerFor(ItemStack stack, String fluidId) { return false; }
        };
        Ae2ToolReads toolDelegate = new Ae2ToolReads() {
            @Override public Optional<BlockPos> closestMeteorite(BlockPos playerPos) {
                calls.add("fallbackCompass:" + playerPos.getX());
                return Optional.empty();
            }

            @Override public Optional<BlockPos> closestMeteorite(Level level, BlockPos playerPos) {
                calls.add("levelCompass:" + playerPos.getX());
                return Optional.of(new BlockPos(16, 64, 32));
            }
        };

        Ae2MachineReads boundMachine = Ae2ContextBindings.bindMachineReads(machineDelegate, () -> null);
        Ae2PartControl boundPart = Ae2ContextBindings.bindPartControl(partDelegate, () -> null);
        Ae2ToolReads boundTool = Ae2ContextBindings.bindToolReads(toolDelegate, () -> null);

        // 无上下文时无参入口保持回退；显式调用双端重载直接走带角色/世界参数的路径。
        assertTrue(boundMachine.sendSetPriority(7));
        assertTrue(boundMachine.sendSetPriority(null, 9));
        assertTrue(boundMachine.sendCpuCancel(null));
        assertTrue(boundPart.selectKeyType("item", true));
        assertTrue(boundPart.selectKeyType(null, "fluid", false));
        assertTrue(boundTool.closestMeteorite(new BlockPos(3, 64, 0)).isEmpty());
        assertEquals(Optional.of(new BlockPos(16, 64, 32)),
                boundTool.closestMeteorite(null, new BlockPos(5, 64, 0)));
        assertEquals(List.of("fallbackPriority:7", "playerPriority:9", "playerCpuCancel",
                "fallbackKeyType:item", "playerKeyType:fluid:false",
                "fallbackCompass:3", "levelCompass:5"), calls);
    }

    @Test
    void 公共与服务端可读路径不泄漏客户端类导入() throws IOException {
        assertNoClientImports(Path.of("src/main/java/org/maiwithu/maicraft/compat/ae2"), Set.of());
        assertNoClientImports(Path.of("../neoforge/src/main/java/org/maiwithu/maicraft/neoforge/compat/ae2"),
                Set.of("AppliedEnergisticsClientOnly.java"));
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
                assertFalse(text.contains("import appeng.client."),
                        file.getFileName() + " 不得直接导入 appeng.client.*");
                assertFalse(text.contains("Minecraft.getInstance"),
                        file.getFileName() + " 不得直接调用 Minecraft.getInstance");
            }
        }
    }
}
