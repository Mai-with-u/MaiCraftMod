// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * 油门拉杆在载具控制回路与操纵表里的命名、解析和红石传导范围（纯函数）。
 * 规范名统一写作 {@code 油门:<x>,<y>,<z>}（相对结构稳定基准格的无空格局部偏移），
 * 单台时也认简写 {@code 油门} / {@code 油门拉杆} / {@code throttle}。
 */
final class ThrottleControls {

    /** 局部坐标稳定排序：同艘载具每次扫描得到的拉杆顺序一致。 */
    static final Comparator<BlockPos> POSITION_ORDER = Comparator.comparingInt((BlockPos pos) -> pos.getX())
            .thenComparingInt(pos -> pos.getY())
            .thenComparingInt(pos -> pos.getZ());

    /**
     * 解析一条油门拉杆输入的结论：命中某台拉杆时给地块坐标与规范名，落不下来时给原因。
     *
     * @param pos       命中的油门拉杆地块坐标；未命中为 null
     * @param canonical 规范名（{@code 油门:x,y,z}）；未命中为空串
     * @param problem   未命中的原因；命中为空串
     */
    record Resolution(BlockPos pos, String canonical, String problem) {

        boolean matched() {
            return pos != null;
        }
    }

    private ThrottleControls() {}

    /**
     * 结构稳定基准格：优先按坐标排序后的第一个物理组装器，没有组装器时退回地块中心。
     * 与结构位姿无关，拆回前同一艘结构上每次读出的拉杆规范名保持稳定。
     */
    static BlockPos origin(SableStructures.Structure ship, StructureGeometry.Scan scan) {
        return scan.assemblers().stream().min(POSITION_ORDER).orElse(ship.plotCenter()).immutable();
    }

    /** 结构上的全部油门拉杆，按地块坐标稳定排序。 */
    static List<BlockPos> sortedThrottles(StructureGeometry.Scan scan) {
        return scan.partsOf(StructureGeometry.THROTTLE_LEVER).stream().sorted(POSITION_ORDER).toList();
    }

    /** 油门拉杆的规范名：{@code 油门:<x>,<y>,<z>}，相对结构基准格且不含空格。 */
    static String name(BlockPos throttle, BlockPos origin) {
        BlockPos offset = throttle.subtract(origin);
        return "油门:" + offset.getX() + "," + offset.getY() + "," + offset.getZ();
    }

    /** 是否为不带坐标的单台油门拉杆简写（油门 / 油门拉杆 / throttle）。 */
    static boolean shorthand(String control) {
        if (control == null) return false;
        String trimmed = control.trim().toLowerCase(Locale.ROOT);
        return trimmed.equals("油门") || trimmed.equals("油门拉杆") || trimmed.equals("throttle");
    }

    /** 这条输入是不是写给油门拉杆的：认单台简写与带冒号坐标写法（全半角冒号与空格容错）。 */
    static boolean addressed(String control) {
        if (control == null) return false;
        if (shorthand(control)) return true;
        int colon = colon(control);
        if (colon < 0) return false;
        String device = control.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        return device.equals("油门") || device.equals("油门拉杆") || device.equals("throttle");
    }

    /** 解析带冒号写法中的局部偏移坐标；格式不对或不是带坐标写法时返回 null。 */
    static BlockPos offsetOf(String control) {
        if (control == null) return null;
        int colon = colon(control);
        if (colon < 0) return null;
        String device = control.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        if (!device.equals("油门") && !device.equals("油门拉杆") && !device.equals("throttle")) return null;
        String rest = control.substring(colon + 1).trim();
        String[] parts = rest.split("[,，]");
        if (parts.length != 3) return null;
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            int z = Integer.parseInt(parts[2].trim());
            return new BlockPos(x, y, z);
        } catch (NumberFormatException bad) {
            return null;
        }
    }

    /**
     * 把一条油门输入落到结构上具体的那台拉杆：带坐标按局部偏移匹配，无坐标简写仅在船上恰有 1 台时生效，
     * 多台或找不到时列出船上实际的规范名名单。
     */
    static Resolution resolve(String control, BlockPos origin, List<BlockPos> throttles) {
        if (!addressed(control)) return new Resolution(null, "", "不是油门拉杆的输入");
        List<BlockPos> ordered = throttles.stream().sorted(POSITION_ORDER).toList();
        if (ordered.isEmpty()) return new Resolution(null, "", "这辆载具上没有油门拉杆");
        List<String> names = ordered.stream().map(cell -> name(cell, origin)).toList();
        if (shorthand(control)) {
            if (ordered.size() == 1) {
                BlockPos only = ordered.getFirst();
                return new Resolution(only, name(only, origin), "");
            }
            return new Resolution(null, "", "船上有 " + ordered.size() + " 台油门拉杆，请写明哪一台："
                    + String.join("、", names));
        }
        BlockPos offset = offsetOf(control);
        if (offset == null) {
            return new Resolution(null, "", "油门拉杆坐标写法不对（应写成 油门:x,y,z），船上有："
                    + String.join("、", names));
        }
        BlockPos wanted = origin.offset(offset);
        if (ordered.contains(wanted)) return new Resolution(wanted, name(wanted, origin), "");
        return new Resolution(null, "", "局部坐标 " + offset.getX() + "," + offset.getY() + "," + offset.getZ()
                + " 没有油门拉杆（船上有：" + String.join("、", names) + "）");
    }

    /**
     * 油门拉杆附着在哪一侧的方块上：贴地板朝下、贴天花板朝上、贴墙朝水平朝向的反面。
     * 拉杆会向这个附着方块强充能，附着方块若是红石导体会把同强度信号继续传给其余五个邻格。
     */
    static Direction attachedDirection(BlockState state) {
        if (state == null || !state.hasProperty(BlockStateProperties.ATTACH_FACE)) return null;
        AttachFace face = state.getValue(BlockStateProperties.ATTACH_FACE);
        return switch (face) {
            case FLOOR -> Direction.DOWN;
            case CEILING -> Direction.UP;
            case WALL -> state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    ? state.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite() : null;
        };
    }

    /**
     * 一台油门拉杆输出红石能直接驱动到的全部格子：自身 6 个邻格，加上附着方块（若为实心红石导体）的其余 5 个邻格。
     */
    static List<BlockPos> poweredCells(BlockPos lever, BlockState leverState, Function<BlockPos, BlockState> readBlock) {
        Set<BlockPos> cells = new LinkedHashSet<>();
        for (Direction side : Direction.values()) {
            cells.add(lever.relative(side));
        }
        Direction toward = attachedDirection(leverState);
        if (toward != null) {
            BlockPos attached = lever.relative(toward);
            BlockState attachedState = readBlock.apply(attached);
            if (attachedState != null && !attachedState.isAir()
                    && attachedState.isRedstoneConductor(EmptyBlockGetter.INSTANCE, attached)) {
                for (Direction side : Direction.values()) {
                    BlockPos next = attached.relative(side);
                    if (!next.equals(lever)) cells.add(next);
                }
            }
        }
        return new ArrayList<>(cells);
    }

    private static int colon(String control) {
        int half = control.indexOf(':');
        int full = control.indexOf('：');
        if (half < 0) return full;
        if (full < 0) return half;
        return Math.min(half, full);
    }
}
