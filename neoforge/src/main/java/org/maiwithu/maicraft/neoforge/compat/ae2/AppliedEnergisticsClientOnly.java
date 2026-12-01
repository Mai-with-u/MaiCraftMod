// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import appeng.api.stacks.AEItemKey;
import appeng.client.gui.me.common.PendingCraftingJobs;
import appeng.client.gui.me.patternaccess.PatternContainerRecord;
import appeng.client.gui.me.patternaccess.PatternSlot;
import appeng.hooks.CompassManager;
import appeng.menu.implementations.PatternAccessTermMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.ChunkPos;

import org.maiwithu.maicraft.compat.ae2.machine.Ae2MachineReads;

/**
 * AE2 仅客户端路径的惰性隔离类：集中封装对 {@code Minecraft.getInstance()}、
 * 客户端合成作业追踪表 {@code PendingCraftingJobs}、样板管理终端客户端槽位 {@code PatternSlot}
 * 与客户端陨石罗盘缓存 {@code CompassManager} 的访问，保证专用服务端 JVM 零客户端类加载。
 */
final class AppliedEnergisticsClientOnly {

    private AppliedEnergisticsClientOnly() {}

    /** 读取客户端当前本地玩家，未进世界时返回 null。 */
    static Player currentPlayer() {
        return Minecraft.getInstance().player;
    }

    /** 查询客户端缓存里该物品是否仍有角色发起且未结束的自动合成作业。 */
    static boolean hasPendingCraftingJob(AEItemKey key) {
        return key != null && PendingCraftingJobs.hasPendingJob(key);
    }

    /** 仅在客户端读取样板管理终端里当前可见的公开 PatternSlot 对应的样板容器记录。 */
    static List<Ae2MachineReads.VisiblePatternContainer> readPatternAccessContainers(PatternAccessTermMenu menu) {
        Map<Long, Ae2MachineReads.VisiblePatternContainer> seen = new LinkedHashMap<>();
        for (Slot slot : menu.slots) {
            if (!(slot instanceof PatternSlot patternSlot)) continue;
            PatternContainerRecord rec = patternSlot.getMachineInv();
            if (rec == null || seen.containsKey(rec.getServerId())) continue;
            int total = rec.getInventory().size();
            int occupied = 0;
            for (int i = 0; i < total; i++) {
                if (!rec.getInventory().getStackInSlot(i).isEmpty()) occupied++;
            }
            String groupName = rec.getGroup() == null || rec.getGroup().name() == null
                    ? "" : rec.getGroup().name().getString();
            seen.put(rec.getServerId(), new Ae2MachineReads.VisiblePatternContainer(
                    rec.getServerId(), groupName, total, occupied));
        }
        return List.copyOf(seen.values());
    }

    /** 客户端向 AE2 陨石罗盘缓存发起预取并读最近陨石坐标。 */
    static Optional<BlockPos> closestMeteorite(BlockPos playerPos) {
        if (playerPos == null) return Optional.empty();
        return Optional.ofNullable(CompassManager.INSTANCE.getClosestMeteorite(new ChunkPos(playerPos), true));
    }
}
