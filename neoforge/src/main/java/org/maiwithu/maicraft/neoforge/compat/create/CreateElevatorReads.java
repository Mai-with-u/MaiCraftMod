// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.ContraptionWorld;
import com.simibubi.create.content.contraptions.actors.contraptionControls.ContraptionControlsBlock;
import com.simibubi.create.content.contraptions.elevator.ElevatorColumn;
import com.simibubi.create.content.contraptions.elevator.ElevatorColumn.ColumnCoords;
import com.simibubi.create.content.contraptions.elevator.ElevatorContraption;
import com.simibubi.create.content.contraptions.elevator.ElevatorFloorListPacket;
import com.simibubi.create.content.contraptions.elevator.ElevatorTargetFloorPacket;
import net.createmod.catnip.data.Couple;
import net.createmod.catnip.data.IntAttached;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.maiwithu.maicraft.compat.create.CreateElevators;

/**
 * 读机械动力电梯的读写实现：轿厢实体上的电梯装置（楼层名表、到站、目标层、触点那一列、触点偏移），
 * 轿厢里哪几格有地板能站、装置控制器在哪（按装置的本地→世界换算），角色是不是在轿厢里；
 * 要楼层表、选层在客户端发 Create 原生包，在服务端直调 Create 服务端处理逻辑。只翻译，不判断。
 */
public final class CreateElevatorReads implements CreateElevators {

    /** 复用每个电梯装置的不可变局部可站地板格与控制器格，避免每刻全量遍历轿厢方块碰撞形状。 */
    private final Map<ElevatorContraption, ElevatorLayout> layouts = new WeakHashMap<>();

    private record ElevatorLayout(int blockCount, int feetY, List<BlockPos> localStandCells,
            List<BlockPos> localControls) {}

    @Override public List<Elevator> elevators(Level level, Player viewer, AABB region) {
        List<Elevator> found = new ArrayList<>();
        for (AbstractContraptionEntity entity : level.getEntitiesOfClass(AbstractContraptionEntity.class, region,
                Entity::isAlive)) {
            if (entity.getContraption() instanceof ElevatorContraption elevator) {
                found.add(read(level, entity, elevator, viewer));
            }
        }
        return found;
    }

    @Override public Optional<Elevator> elevator(Level level, Player viewer, int entityId) {
        if (level.getEntity(entityId) instanceof AbstractContraptionEntity entity && entity.isAlive()
                && entity.getContraption() instanceof ElevatorContraption elevator) {
            return Optional.of(read(level, entity, elevator, viewer));
        }
        return Optional.empty();
    }

    @Override public void requestFloors(int entityId) {
        requestFloors(null, entityId);
    }

    // 服务端直接从电梯井列刷新楼层表，不向可能没有网络连接的假人发送客户端包；客户端照原协议发包请求同步。
    @Override public void requestFloors(Player player, int entityId) {
        Player resolved = CreatePackets.resolvePlayer(player);
        if (resolved instanceof ServerPlayer serverPlayer) {
            Entity entity = serverPlayer.serverLevel().getEntity(entityId);
            if (entity instanceof AbstractContraptionEntity ace
                    && ace.getContraption() instanceof ElevatorContraption elevator) {
                ElevatorColumn column = ElevatorColumn.get(serverPlayer.serverLevel(), elevator.getGlobalColumn());
                if (column != null) {
                    elevator.namesList = column.compileNamesList();
                }
            }
            return;
        }
        CreatePackets.dispatch(player, new ElevatorFloorListPacket.RequestFloorList(entityId));
    }

    @Override public void selectFloor(int entityId, int contactY) {
        selectFloor(null, entityId, contactY);
    }

    @Override public void selectFloor(Player player, int entityId, int contactY) {
        CreatePackets.dispatch(player, new ElevatorTargetFloorPacket(entityId, contactY));
    }

    private Elevator read(Level level, AbstractContraptionEntity entity, ElevatorContraption elevator, Player viewer) {
        ElevatorLayout layout = layoutOf(elevator);
        List<BlockPos> controls = new ArrayList<>(layout.localControls().size());
        for (BlockPos local : layout.localControls()) controls.add(world(entity, local));
        List<BlockPos> standCells = new ArrayList<>(layout.localStandCells().size());
        for (BlockPos cell : layout.localStandCells()) {
            standCells.add(BlockPos.containing(entity.toGlobalVector(Vec3.atBottomCenterOf(cell).add(0, 0.01, 0), 1)));
        }
        int offset = elevator.getContactYOffset();
        ColumnCoords column = elevator.getGlobalColumn();
        List<IntAttached<Couple<String>>> rawNames = elevator.namesList;
        // 服务端上刚生成的轿厢尚未经历 10 刻同步周期时，直接向电梯井列取实时楼层表。
        if (!level.isClientSide && rawNames.isEmpty()) {
            ElevatorColumn liveColumn = ElevatorColumn.get(level, column);
            if (liveColumn != null) rawNames = liveColumn.compileNamesList();
        }
        List<Floor> floors = new ArrayList<>();
        for (IntAttached<Couple<String>> named : rawNames) {
            int contactY = named.getFirst();
            Couple<String> names = named.getSecond();
            floors.add(new Floor(contactY, contactY - offset + layout.feetY(), text(names.getFirst()), text(names.getSecond())));
        }
        floors.sort(Comparator.comparingInt(Floor::contactY));
        int currentY = Mth.floor(0.5 + entity.getY()) + offset;
        int targetY = level.isClientSide ? elevator.clientYTarget
                : Optional.ofNullable(elevator.getCurrentTargetY(level)).orElse(currentY);
        boolean carries = viewer != null && (entity.hasPassenger(viewer) || entity.collidingEntities.containsKey(viewer));
        return new Elevator(entity.getId(), "create:" + entity.getStringUUID(), floors,
                currentY, targetY, elevator.arrived,
                entity.getBoundingBox(), List.copyOf(standCells), List.copyOf(controls), column.x(), column.z(), carries);
    }

    private ElevatorLayout layoutOf(ElevatorContraption elevator) {
        Map<BlockPos, StructureBlockInfo> blocks = elevator.getBlocks();
        int blockCount = blocks.size();
        ElevatorLayout cached = layouts.get(elevator);
        if (cached != null && cached.blockCount() == blockCount) return cached;
        // 轿厢地板：上表面是整格高的方块，上面两格没有碰撞；人站在它上面一格。
        List<BlockPos> localFeet = new ArrayList<>();
        List<BlockPos> localControls = new ArrayList<>();
        var view = elevator.getContraptionWorld();
        for (Map.Entry<BlockPos, StructureBlockInfo> entry : blocks.entrySet()) {
            BlockPos local = entry.getKey();
            if (entry.getValue().state().getBlock() instanceof ContraptionControlsBlock) localControls.add(local.immutable());
            VoxelShape shape = entry.getValue().state().getCollisionShape(view, local);
            if (shape.isEmpty() || shape.max(Direction.Axis.Y) < 1.0) continue;
            if (blocks(blocks, view, local.above()) || blocks(blocks, view, local.above(2))) continue;
            localFeet.add(local.above().immutable());
        }
        int feetY = localFeet.stream().mapToInt(BlockPos::getY).min().orElse(1);
        List<BlockPos> localStandCells = localFeet.stream().filter(cell -> cell.getY() == feetY).toList();
        ElevatorLayout built = new ElevatorLayout(blockCount, feetY, List.copyOf(localStandCells),
                List.copyOf(localControls));
        layouts.put(elevator, built);
        return built;
    }

    // 这一格（装置本地坐标）有没有挡人的碰撞。
    private static boolean blocks(Map<BlockPos, StructureBlockInfo> blocks, ContraptionWorld view, BlockPos local) {
        StructureBlockInfo info = blocks.get(local);
        return info != null && !info.state().getCollisionShape(view, local).isEmpty();
    }

    private static BlockPos world(AbstractContraptionEntity entity, BlockPos local) {
        return BlockPos.containing(entity.toGlobalVector(Vec3.atCenterOf(local), 1));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }
}
