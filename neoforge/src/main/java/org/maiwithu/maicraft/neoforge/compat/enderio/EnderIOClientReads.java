// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.enderio;

import java.util.Arrays;
import java.util.Optional;

import com.enderio.enderio.content.machines.alloy.AlloySmelterBlockEntity;
import com.enderio.enderio.content.machines.alloy.AlloySmelterMenu;
import com.enderio.enderio.content.machines.alloy.AlloySmelterMode;
import com.enderio.enderio.foundation.block.MachineBlock;
import com.enderio.enderio.foundation.block.ProgressMachineBlock;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.compat.enderio.EnderIOReads;

/**
 * EnderIO 合金炉的客户端读写实现：站外读方块 POWERED 与朝向，开着界面读模式、进度与电容；
 * 切模式经菜单的模式同步槽回传服务端。只翻译，不判断。
 */
public final class EnderIOClientReads implements EnderIOReads {

    @Override public Optional<AlloySmelterView> alloySmelterAt(Level level, BlockPos at) {
        if (!(level.getBlockEntity(at) instanceof AlloySmelterBlockEntity blockEntity)) return Optional.empty();
        var state = blockEntity.getBlockState();
        // 站外面能看的就这两样：方块 POWERED 是服务端按在不在干活翻的，与机器工作判据一个口径。
        return Optional.of(new AlloySmelterView(state.getValue(ProgressMachineBlock.POWERED),
                state.getValue(MachineBlock.FACING)));
    }

    @Override public Optional<AlloySmelterMenuView> openAlloySmelterMenu(Player player) {
        if (!(player.containerMenu instanceof AlloySmelterMenu menu)) return Optional.empty();
        // 开着界面才有：进度与模式在菜单的同步槽里，电容装没装问菜单背后的方块实体。
        return Optional.of(new AlloySmelterMenuView(menu.getMode().getSerializedName(),
                menu.getCraftingProgress(), menu.isCapacitorInstalled()));
    }

    @Override public boolean sendMode(Player player, String mode) {
        if (!(player.containerMenu instanceof AlloySmelterMenu menu)) return false;
        Optional<AlloySmelterMode> target = Arrays.stream(AlloySmelterMode.values())
                .filter(candidate -> candidate.getSerializedName().equals(mode))
                .findFirst();
        if (target.isEmpty()) return false;
        // 写进菜单的模式同步槽：客户端改动经 EnderIO 自己的同步包回传，服务端改完即生效并重找配方。
        menu.setMode(target.get());
        return true;
    }

    @Override public String toString() {
        return "EnderIOClientReads";
    }
}
