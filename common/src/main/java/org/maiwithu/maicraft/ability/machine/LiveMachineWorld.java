// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.Objects;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.engine.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.game.player.ClientBackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;

/**
 * 机器现场视图的生产读取实现：角色在哪、一格是什么、地上躺着什么，都从当刻的角色上下文读。
 * 不在世界里、上下文过期、格子没加载都如实给空，不猜。盲扫去透视读方块看得见结论表。
 */
final class LiveMachineWorld implements MachineWorldView {

    private final Supplier<PlayerContext> context;

    private final List<NetworkStorage> storage;

    private final BlockVisibilityTable blockSight;

    LiveMachineWorld(Supplier<PlayerContext> context, List<NetworkStorage> storage, BlockVisibilityTable blockSight) {
        this.context = Objects.requireNonNull(context, "context");
        this.storage = List.copyOf(storage);
        this.blockSight = Objects.requireNonNull(blockSight, "blockSight");
    }

    @Override public List<NetworkStorage.RememberedNetwork> rememberedNetworks() {
        return storage.stream().flatMap(source -> source.rememberedNetworks().stream()).toList();
    }

    @Override public Optional<Spot> playerSpot() {
        PlayerContext current = context.get();
        if (current == null || current.player() == null || current.gameLevel() == null) {
            return Optional.empty();
        }
        return Optional.of(new Spot(current.player().blockPosition(),
                current.gameLevel().dimension().location().toString()));
    }

    @Override public Optional<BlockState> stateAt(BlockPos at) {
        PlayerContext current = context.get();
        // 客户端世界的 hasChunkAt 永远答“加载着”，没加载的格读出来是空气、地表落在世界最底层；按区块真加载没加载判。
        if (current == null || current.gameLevel() == null || !current.gameLevel().isLoaded(at)) {
            return Optional.empty();
        }
        return Optional.of(current.gameLevel().getBlockState(at));
    }

    // 按世界可见尺（360° 视线无方块遮挡）检查这一格方块是否可见，用于机器盲扫去透视；读方块看得见结论表。
    @Override public boolean blockVisible(BlockPos at) {
        PlayerContext current = context.get();
        return current != null && current.player() != null && blockSight.visible(current.player(), at);
    }

    // 数这一块地上要的那种掉落物：客户端看得见的掉落物实体就是玩家眼里躺着的东西，没加载的区块里一件也不算。
    @Override public int itemsOnGround(AABB area, String itemId) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null || !current.gameLevel().isLoaded(BlockPos.containing(area.getCenter()))) {
            return 0;
        }
        return current.gameLevel().getEntitiesOfClass(ItemEntity.class, area,
                        drop -> drop.isAlive() && BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).toString().equals(itemId))
                .stream().mapToInt(drop -> drop.getItem().getCount()).sum();
    }

    // 清点身上（主背包加副手）匹配原料的件数：复用全仓统一的清点规则，物品 ID、标签与药水瓶种类按同一把尺子数。
    @Override public int carriedCount(WantedItem wanted) {
        PlayerContext current = context.get();
        if (current == null || current.player() == null) {
            return 0;
        }
        return CarriedItems.matching(new ClientBackpackView(current.player()),
                LiveCarryReads.offhand(context), wanted, LiveCarryReads.itemTags());
    }
}
