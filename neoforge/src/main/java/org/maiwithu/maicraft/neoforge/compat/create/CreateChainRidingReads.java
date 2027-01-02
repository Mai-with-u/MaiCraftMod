// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

import com.simibubi.create.AllTags.AllItemTags;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorInteractionHandler;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRidingHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.compat.create.CreateChainRiding;

/**
 * 读机械动力挂锁链滑行的读取实现：挂乘状态与准星选中都是 Create 客户端处理器的公开静态字段
 * （挂在哪台、哪条连接），手里的东西能不能挂按 Create 自己的 chain_rideable 标签认。
 * 客户端字段集中到隔离类里，专用服务端按环境守卫短路，绝不触发客户端类加载。只翻译，不判断。
 */
public final class CreateChainRidingReads implements CreateChainRiding {

    private static final Logger LOG = LoggerFactory.getLogger(CreateChainRidingReads.class);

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

    @Override public void refreshSelectionCache(List<BlockPos> conveyors) {
        if (!FMLEnvironment.dist.isClient()) return;
        ClientOnly.refreshSelectionCache(conveyors);
    }

    /** 仅客户端侧的锁链滑行状态：惰性隔离 Create 的客户端处理器，防止专用服务端触发类加载失败。 */
    private static final class ClientOnly {

        /**
         * Create 传动轮重建锁链形状的 private 方法（一次打开访问，之后复用）：它内部补算连线几何、
         * 重建形状并把本台条目写回选中缓存。反射的理由：实例装的懒惰刻优化压掉了 Create 自己的
         * 刷新调用（lazyTick），选中缓存长期过期，挂索等待期必须主动续期准星才选得到；
         * 方法名登记在机器联动模组事实清单的挂乘读法段。
         */
        private static final Method UPDATE_CHAIN_SHAPES = chainShapesMethod();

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

        // 逐台取客户端世界里传动轮的方块实体，反射重建它的锁链形状；世界没进、区块没加载的台跳过。
        private static void refreshSelectionCache(List<BlockPos> conveyors) {
            Level level = CreateClientOnly.currentLevel();
            if (level == null) return;
            for (BlockPos pos : conveyors) {
                if (level.isLoaded(pos) && level.getBlockEntity(pos) instanceof ChainConveyorBlockEntity conveyor) {
                    refreshChainShapes(conveyor);
                }
            }
        }

        // Create 自己写选中缓存的路径就是这一个 private 方法（客户端判断在它内部），调它不会改世界。
        private static void refreshChainShapes(ChainConveyorBlockEntity conveyor) {
            if (UPDATE_CHAIN_SHAPES == null) return;
            try {
                UPDATE_CHAIN_SHAPES.invoke(conveyor);
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException failure) {
                LOG.debug("续期 Create 锁链选中缓存出错，这一台这一次跳过", failure);
            }
        }

        // 取 Create 的 private 方法并打开访问；取不到（装的版本和实测过的不一样）时刷新整个不生效，
        // 选中照旧走 Create 自己的刷新节奏。
        private static Method chainShapesMethod() {
            try {
                Method method = ChainConveyorBlockEntity.class.getDeclaredMethod("updateChainShapes");
                if (!method.trySetAccessible()) {
                    LOG.warn("机械动力的方法 ChainConveyorBlockEntity.updateChainShapes 打不开，选中缓存续不了期");
                    return null;
                }
                return method;
            } catch (NoSuchMethodException | RuntimeException missing) {
                LOG.warn("机械动力的方法 ChainConveyorBlockEntity.updateChainShapes 找不到"
                        + "（装的版本和实测过的不一样），选中缓存续不了期");
                return null;
            }
        }

        // 挂在环上时 Create 的连接字段是 null，按没有连接翻。
        private static BlockPos hangConnection(BlockPos connection) {
            return connection == null ? null : connection.immutable();
        }
    }
}
