// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight;
import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight.Opening;
import org.maiwithu.maicraft.game.menu.EndPoemScreen;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.EndExitPortal;

/**
 * 跨维度现场的生产读取实现：每刻从角色上下文读维度与脚下，找门交给找活门，
 * 扫黑曜石与末地门框架交给方块扫描服务，出口门按出口门那一份游戏事实读；只读不写，
 * 只有终末之诗交给游戏接口层关掉。
 * 启动时建一份交给跨维度任务；替身测试不经过它。
 */
public final class ClientDimensionWorld implements DimensionWorldView {

    private final Supplier<PlayerContext> context;
    private final PortalFinder portals;
    private final List<NetherPortalSight> sights;
    private final BlockScanService scans;
    /** 登记过扫描目标的世界与方块种类：换目标或换世界时重新登记。 */
    private Level registeredLevel;
    private Block registeredBlock;

    public ClientDimensionWorld(Supplier<PlayerContext> context, PortalFinder portals, BlockScanService scans) {
        this(context, portals, scans, List.of());
    }

    public ClientDimensionWorld(Supplier<PlayerContext> context, PortalFinder portals, BlockScanService scans,
            List<NetherPortalSight> sights) {
        this.sights = List.copyOf(sights);
        this.context = context;
        this.portals = portals;
        this.scans = scans;
    }

    @Override
    public String currentDimension() {
        PlayerContext current = context.get();
        return current == null || current.gameLevel() == null
                ? null : current.gameLevel().dimension().location().toString();
    }

    @Override
    public BlockPos feet() {
        PlayerContext current = context.get();
        return current == null || current.gameLevel() == null
                ? null : current.player().blockPosition();
    }

    @Override
    public PortalFinder.Round scanPortals(Block portalBlock, int searchDistance, Set<Long> attemptedCells) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            return new PortalFinder.Round(List.of(), true);
        }
        var vanilla = portals.scan(portalBlock, searchDistance, attemptedCells);
        if (portalBlock != Blocks.NETHER_PORTAL || sights.isEmpty()) return vanilla;
        BlockPos feet = current.player().blockPosition();
        return PortalCrossing.merge(vanilla, doors(feet, searchDistance), feet, searchDistance, attemptedCells);
    }

    private List<Opening> seen(BlockPos cell, int radius) {
        PlayerContext now = context.get();
        if (sights.isEmpty() || now == null || now.player() == null) return List.of();
        return sights.stream().flatMap(sight -> sight.look(now.player(), cell, radius).stream()).toList();
    }

    private List<Opening> doors(BlockPos cell, int radius) {
        return PortalCrossing.usable(seen(cell, radius), currentDimension());
    }

    @Override
    public Optional<Direction.Axis> crossingAxis(BlockPos cell) {
        return doors(cell, 1).stream().filter(door -> door.cells().contains(cell)).map(Opening::normal).findFirst();
    }

    @Override
    public boolean generating(NetherPortalFrame frame) {
        return PortalCrossing.generating(frame, seen(frame.origin(), Math.max(frame.width(), frame.height())));
    }

    @Override
    public boolean active(NetherPortalFrame frame) {
        return DimensionWorldView.super.active(frame) || doors(frame.origin(), 1).stream()
                .anyMatch(door -> door.cells().containsAll(frame.interior()));
    }

    @Override
    public boolean held(String itemId) {
        PlayerContext now = context.get();
        return now != null && now.player() != null && itemId.equals(BuiltInRegistries.ITEM
                .getKey(now.player().getMainHandItem().getItem()).toString());
    }

    @Override
    public boolean portalAlive(Block portalBlock, BlockPos cell) {
        PlayerContext current = context.get();
        return current != null && current.gameLevel() != null
                && (PortalFinder.alive(current.gameLevel(), cell, portalBlock)
                || portalBlock == Blocks.NETHER_PORTAL && crossingAxis(cell).isPresent());
    }

    @Override
    public boolean touchesPortal(Block portalBlock, Set<Long> portalCells) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) return false;
        BlockPos feet = current.player().blockPosition();
        // 即使要继续向前穿过门面，半个身子进门时也不能中途停下来做别的事。
        return (portalCells.contains(feet.asLong()) && portalAlive(portalBlock, feet))
                || (portalCells.contains(feet.above().asLong()) && portalAlive(portalBlock, feet.above()));
    }

    @Override
    public boolean landingLoaded() {
        PlayerContext now = context.get();
        return now != null && now.gameLevel() != null && now.player() != null
                && now.gameLevel().isLoaded(now.player().blockPosition());
    }

    @Override
    public boolean portalCooling() {
        PlayerContext now = context.get();
        return now != null && now.player() != null && now.player().isOnPortalCooldown();
    }

    @Override
    public Optional<BlockPos> stepAsideCell() {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            return Optional.empty();
        }
        // 出发地的坐标在另一维度没有意义，离门只看脚下这边的门。
        BlockPos from = current.player().blockPosition();
        var position = current.player().position();
        // 过门的下一刻人可能已经在门格边缘或走出一格，按最近的实际门面判断落脚侧。
        var side = doors(from, 2).stream()
                .flatMap(door -> door.cells().stream()
                        .filter(cell -> cell.distSqr(from) <= 2)
                        .map(cell -> PortalCrossing.toward(cell, door.normal(), position)))
                .min(Comparator.comparingDouble(door -> door.entrance().distSqr(from)));
        return WalksIntoPortal.stepAsideCell(current.gameLevel(), from, side);
    }

    @Override
    public Optional<BlockState> stateAt(BlockPos cell) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null || !current.gameLevel().isLoaded(cell)) {
            return Optional.empty();
        }
        return Optional.of(current.gameLevel().getBlockState(cell));
    }

    @Override
    public boolean carries(String itemId) {
        PlayerContext current = context.get();
        if (current == null || current.backpack() == null) {
            return false;
        }
        return current.backpack().stacks().stream().anyMatch(stack -> itemId.equals(stack.itemId()));
    }

    @Override
    public List<BackpackStack> carriedStacks() {
        PlayerContext current = context.get();
        if (current == null || current.backpack() == null) {
            return List.of();
        }
        return List.copyOf(current.backpack().stacks());
    }

    @Override
    public EndExitPortal.Sighting exitPortal() {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            // 不在世界里：看不见门，按没加载答，不冒充"没亮"。
            return new EndExitPortal.Sighting(new BlockPos(EndExitPortal.CENTER_X, 0, EndExitPortal.CENTER_Z),
                    false, false);
        }
        return EndExitPortal.look(current.gameLevel(), EndExitPortal.CENTER_X, EndExitPortal.CENTER_Z);
    }

    @Override
    public boolean endPoemShowing() {
        // 仅客户端世界存在终末之诗界面，专用服不触发客户端界面类加载。
        return isClientWorld() && EndPoemScreen.showing();
    }

    @Override
    public void closeEndPoem() {
        if (isClientWorld()) {
            EndPoemScreen.close();
        }
    }

    private boolean isClientWorld() {
        PlayerContext current = context.get();
        return current != null && current.gameLevel() != null && current.gameLevel().isClientSide;
    }

    @Override
    public Scan scanBlocks(Block target, int searchDistance, int want) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            return new Scan(List.of(), true);
        }
        Level level = current.gameLevel();
        ensureRegistered(level, target);
        BlockPos center = current.player().blockPosition();
        var found = scans.query(level, center, Set.of(target), want,
                Math.max(1, (searchDistance + 15) / 16), 200, Set.of(), false);
        return new Scan(List.copyOf(found.hits()), found.complete());
    }

    private void ensureRegistered(Level level, Block target) {
        if (registeredLevel == level && registeredBlock == target) {
            return;
        }
        if (registeredLevel != null && registeredBlock != null) {
            scans.unregister(registeredLevel, Set.of(registeredBlock));
        }
        scans.register(level, Set.of(target));
        registeredLevel = level;
        registeredBlock = target;
    }
}
