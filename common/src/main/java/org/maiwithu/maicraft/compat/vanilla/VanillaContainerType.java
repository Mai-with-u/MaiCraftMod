// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.vanilla;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.take.MenuOutputLook;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 原版带界面的存取容器：漏斗、木桶、投掷器、发射器。都是纯存放格子的方块实体，不加工东西，
 * 里面有什么只在界面里，不开界面读不到；投料与取物都点开界面搬（漏斗、投掷器、发射器的界面布局原版内建认得）。
 * 自动流向写进进出口与说明：漏斗不断把物品送进朝向的容器、从上方吸进物品（通电会暂停）；投掷器与发射器
 * 被红石触发时朝朝向那一面投出或发射。取物照熔炉的"点开界面搬进背包"同一套动作。
 */
final class VanillaContainerType implements MachineType, MachineFeeding {

    private final MachineCatalogEntry kind;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪些方块；认方块与取世界由它回答。 */
    private final MachineKind machineKind;

    VanillaContainerType(MachineCatalogEntry kind, PlayerServices services) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(kind.id(), kind.name(), VanillaMachineCatalog.MOD_ID,
                kind.role(), kind.blocks(), services);
    }

    @Override public String id() { return machineKind.id(); }

    @Override public String name() { return machineKind.name(); }

    @Override public String modId() { return machineKind.modId(); }

    @Override public MachineRole role() { return machineKind.role(); }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    // 进出口按每种容器自己的自动流向：漏斗上方吸进、朝向送出；投掷器与发射器只有触发时的朝向出口；木桶没有自动流向。
    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        List<ExchangePoint> points = new ArrayList<>();
        if (isHopper()) {
            points.add(new ExchangePoint(at, Direction.UP, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.INPUT,
                    "上方容器的物品会被吸进漏斗；角色自己投料点开界面放"));
            points.add(new ExchangePoint(at, facingOf(state), ExchangePoint.Medium.ITEM, ExchangePoint.Flow.OUTPUT,
                    "漏斗会自动把物品送进朝向那一面的容器；角色自己取货点开界面拿"));
            return List.copyOf(points);
        }
        if (isDispenser() || isDropper()) {
            points.add(new ExchangePoint(at, facingOf(state), ExchangePoint.Medium.ITEM, ExchangePoint.Flow.OUTPUT,
                    "被红石触发时从这一面" + (isDispenser() ? "发射或使用物品" : "投出一格物品")
                            + "；角色自己取放点开界面"));
        }
        points.add(new ExchangePoint(at, null, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.BOTH,
                "没有自动流向的存放格：打开界面放取"));
        return List.copyOf(points);
    }

    // 运行状态：容器不加工东西，始终按停着算；里面有什么、有几个只在界面里，不开界面读不到，如实说明不猜。
    // 漏斗与投掷器、发射器的通电暂停/触发状态客户端同步得到，作为读数透出。
    @Override public MachineState state(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return MachineState.unknown("角色现在不在世界里，读不到" + kind.name());
        BlockState state = level.getBlockState(at);
        if (!covers(state)) return MachineState.unknown("这一格读不到" + kind.name() + "（没加载，或已经不是" + kind.name() + "）");
        Map<String, Object> readings = new LinkedHashMap<>();
        String note = "里面有什么要点开界面看" + (isHopper()
                ? "；漏斗没通电就一直在流动：朝向的容器收得下就一件件送出去，上方有容器或掉落物就吸进来，通电时暂停"
                : isDispenser() || isDropper() ? "；被红石触发时才朝朝向那一面动作" : "");
        Direction facing = facingOf(state);
        if (facing != null && !isBarrel()) readings.put("facing", facing.getSerializedName());
        if (state.hasProperty(BlockStateProperties.TRIGGERED)) {
            readings.put("triggered", state.getValue(BlockStateProperties.TRIGGERED));
        }
        if (state.hasProperty(BlockStateProperties.ENABLED)) {
            readings.put("enabled", state.getValue(BlockStateProperties.ENABLED));
        }
        return new MachineState(MachineState.Activity.IDLE, null, null, List.of(),
                Map.copyOf(readings), note);
    }

    // 里面的物品只在界面里，站在外面读不到；machine_take 点开界面把点名的那样东西搬进背包。
    @Override public List<MachineState.Shown> output(BlockPos at) {
        return List.of();
    }

    @Override public boolean outputVisible(BlockPos at) {
        return false;
    }

    @Override public Optional<MachineFeeding> feeding() { return Optional.of(this); }

    // 投料：点开界面快速移动过去，容器侧收得下的格游戏自己安排。
    @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
        return Optional.of(new MenuFeed(services, kind.name(), at, kind.id(),
                item.item(), item.count(), permissions, null));
    }

    // 取物：点开界面把点名的那样东西搬进背包，收了几件按背包前后清点。
    @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
        return Optional.of(new MenuOutputLook(itemId, true,
                new ClientMenuOpening(at, permissions, services.menuLayouts(), services.approach(),
                        services.interactions(), services.context()),
                services.context()));
    }

    private boolean isHopper() {
        return kind.id().equals("minecraft:hopper");
    }

    private boolean isDispenser() {
        return kind.id().equals("minecraft:dispenser");
    }

    private boolean isDropper() {
        return kind.id().equals("minecraft:dropper");
    }

    private boolean isBarrel() {
        return kind.id().equals("minecraft:barrel");
    }

    // 朝向：漏斗的朝向不含向上（专用属性），投掷器与发射器六面都有；读不到属性给空。
    private Direction facingOf(BlockState state) {
        if (state.hasProperty(BlockStateProperties.FACING_HOPPER)) {
            return state.getValue(BlockStateProperties.FACING_HOPPER);
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            return state.getValue(BlockStateProperties.FACING);
        }
        return null;
    }
}
