// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.util.Optional;

import com.simibubi.create.AllTags.AllItemTags;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorInteractionHandler;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRidingHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.loading.FMLEnvironment;

import org.maiwithu.maicraft.compat.create.CreateChainRiding;

/**
 * 读机械动力挂锁链滑行的读取实现：挂乘状态与准星选中都是 Create 客户端处理器的公开静态字段
 * （挂在哪台、哪条连接），手里的东西能不能挂按 Create 自己的 chain_rideable 标签认。
 * 客户端字段集中到隔离类里，专用服务端按环境守卫短路，绝不触发客户端类加载。只翻译，不判断。
 */
public final class CreateChainRidingReads implements CreateChainRiding {

    @Override public boolean readable() {
        return FMLEnvironment.dist.isClient();
    }

    @Override public Optional<Hang> riding() {
        if (!FMLEnvironment.dist.isClient()) return Optional.empty();
        return ClientOnly.riding();
    }

    @Override public Optional<Hang> selected() {
        if (!FMLEnvironment.dist.isClient()) return Optional.empty();
        return ClientOnly.selected();
    }

    @Override public boolean holdsRideable(Player player) {
        return player != null && player.isHolding(AllItemTags.CHAIN_RIDEABLE::matches);
    }

    /** 仅客户端侧的锁链滑行状态：惰性隔离 Create 的客户端处理器，防止专用服务端触发类加载失败。 */
    private static final class ClientOnly {

        private static Optional<Hang> riding() {
            if (ChainConveyorRidingHandler.ridingChainConveyor == null) return Optional.empty();
            return Optional.of(new Hang(ChainConveyorRidingHandler.ridingChainConveyor.immutable(),
                    hangConnection(ChainConveyorRidingHandler.ridingConnection)));
        }

        private static Optional<Hang> selected() {
            if (ChainConveyorInteractionHandler.selectedLift == null) return Optional.empty();
            return Optional.of(new Hang(ChainConveyorInteractionHandler.selectedLift.immutable(),
                    hangConnection(ChainConveyorInteractionHandler.selectedConnection)));
        }

        // 挂在环上时 Create 的连接字段是 null，按没有连接翻。
        private static BlockPos hangConnection(BlockPos connection) {
            return connection == null ? null : connection.immutable();
        }
    }
}
