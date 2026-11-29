// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * 舵轮在载具控制回路与操纵表里的命名、解析、符号换算和两类出路回路追踪（纯函数）。
 * 每台舵轮拆成左、右两路输入，规范名统一写作 {@code 舵轮:<x>,<y>,<z>:左} 与 {@code 舵轮:<x>,<y>,<z>:右}
 * （相对结构稳定基准格的无空格局部偏移）；船上恰有 1 台舵轮时也认单台简写 {@code 舵轮:左} 与 {@code 舵轮:右}。
 *
 * <p>舵轮的两类出路：
 * <ul>
 *   <li>两侧比较器模拟红石输出：{@code ComparatorBlockMixin} 传入的比较器朝向是“从比较器指向舵轮”（即 {@code outDir.getOpposite()}），
 *       结合朝东/朝南正负角符号反转后，右打舵触发比较器 {@code FACING == facing.getClockWise()}（物理位置在 {@code facing.getCounterClockWise()} 侧，
 *       即面向舵轮时的右手侧），左打舵触发比较器 {@code FACING == facing.getCounterClockWise()}（物理位置在 {@code facing.getClockWise()} 侧，
 *       即面向舵轮时的左手侧）；背面（{@code facing.getOpposite()}）比较器仅输出握持信号，不参与转向。</li>
 *   <li>底部或顶部传动轴旋转输出（{@code on_floor=true} 朝下、{@code false} 朝上），左右两路共用这条机械传动链路。</li>
 * </ul>
 */
final class SteeringWheelControls {

    /** 比较器方块 ID：用于读取舵轮两侧的模拟红石信号。 */
    static final String COMPARATOR = "minecraft:comparator";

    /** 机械动力常见机械传动中继方块：舵轮底/顶传动轴追踪两跳时可穿过一格传动件找到下游执行件。 */
    private static final Set<String> SHAFT_RELAYS = Set.of(
            "create:shaft", "create:cogwheel", "create:large_cogwheel",
            "create:andesite_encased_shaft", "create:brass_encased_shaft",
            "create:andesite_encased_cogwheel", "create:brass_encased_cogwheel",
            "create:andesite_encased_large_cogwheel", "create:brass_encased_large_cogwheel",
            "create:gearbox", "create:vertical_gearbox",
            "create:encased_chain_drive", "create:adjustable_chain_gearshift",
            "create:clutch", "create:gearshift", "create:sequenced_gearshift");

    /** 舵轮左右打舵方向：左对应玩家视角逆时针打舵，右对应顺时针打舵。 */
    enum Side {
        LEFT("左"),
        RIGHT("右");

        private final String label;

        Side(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    /**
     * 解析一条舵轮输入的结论：命中某台舵轮的左/右一路时给地块坐标、方向与规范名，落不下来时给原因。
     *
     * @param pos       命中的舵轮地块坐标；未命中为 null
     * @param side      左或右；未命中为 null
     * @param canonical 规范名（{@code 舵轮:x,y,z:左} 或 {@code 舵轮:x,y,z:右}）；未命中为空串
     * @param problem   未命中的原因；命中为空串
     */
    record Resolution(BlockPos pos, Side side, String canonical, String problem) {

        boolean matched() {
            return pos != null && side != null;
        }
    }

    /**
     * 一路舵轮输入（左或右）经两跳回路追踪到的静态接线与执行件。
     *
     * @param hasComparator  是否从对应侧向比较器连到了执行件或无线红石链路
     * @param hasShaft       是否从底部/顶部传动轴连到了执行件
     * @param hasTransmitter 比较器侧是否连到了机械动力无线红石发射端
     * @param frequencies    去重后的无线红石频率列表
     * @param receivers      命中的结构上同频收端数量
     * @param actuators      去重后的执行件（地块坐标 → 方块 ID）
     */
    record Circuit(boolean hasComparator, boolean hasShaft, boolean hasTransmitter,
                   Set<String> frequencies, int receivers, Map<BlockPos, String> actuators) {

        Circuit {
            frequencies = Set.copyOf(frequencies);
            actuators = Map.copyOf(actuators);
        }

        /** 静态接线描述：只写比较器、传动轴与频率物品对，绝不混入动态转角。 */
        String staticWiring() {
            List<String> parts = new ArrayList<>();
            if (hasComparator) parts.add("比较器红石");
            if (hasShaft) parts.add("传动轴");
            parts.addAll(frequencies);
            return parts.isEmpty() ? "未接回路" : String.join("；", parts);
        }
    }

    private SteeringWheelControls() {}

    /** 结构上的全部舵轮，按地块坐标稳定排序。 */
    static List<BlockPos> sortedWheels(StructureGeometry.Scan scan) {
        return scan.partsOf(StructureGeometry.STEERING_WHEEL).stream().sorted(ThrottleControls.POSITION_ORDER).toList();
    }

    /** 一台舵轮一路输入的规范名：{@code 舵轮:<x>,<y>,<z>:左} 或 {@code 舵轮:<x>,<y>,<z>:右}。 */
    static String name(BlockPos wheel, BlockPos origin, Side side) {
        BlockPos offset = wheel.subtract(origin);
        return "舵轮:" + offset.getX() + "," + offset.getY() + "," + offset.getZ() + ":" + side.label();
    }

    /**
     * 舵轮向“右”打舵时原生目标角（{@code targetAngleToUpdate}）的符号：
     * 朝北与朝西为正（+1），朝东与朝南为负（-1），与舵轮方块实体的方向换算及比较器符号反转完全一致。
     */
    static int rightSign(Direction facing) {
        return facing == Direction.NORTH || facing == Direction.WEST ? 1 : -1;
    }

    /**
     * 按舵轮朝向、角度上限、打舵侧与幅度（0～1）算出原生目标转角（度）。
     * 右侧朝 {@code +rightSign} 转动，左侧朝 {@code -rightSign} 转动。
     */
    static float targetAngleFor(Direction facing, int angleLimit, Side side, double magnitude) {
        double clamped = Math.max(0.0, Math.min(1.0, magnitude));
        int sign = side == Side.RIGHT ? rightSign(facing) : -rightSign(facing);
        return (float) (sign * angleLimit * clamped);
    }

    /**
     * 按有符号转向指令（-1～+1，正为右打舵、负为左打舵）算出原生目标转角（度）。
     */
    static float targetAngleForTurn(Direction facing, int angleLimit, double turn) {
        double clamped = Math.max(-1.0, Math.min(1.0, turn));
        return (float) (rightSign(facing) * angleLimit * clamped);
    }

    /** 舵轮该路打舵在原生目标角上的正负符号文字（供回路说明展示）。 */
    static String angleDirectionLabel(Direction facing, Side side) {
        int sign = side == Side.RIGHT ? rightSign(facing) : -rightSign(facing);
        return sign > 0 ? "正角" : "负角";
    }

    /** 从方块状态读 {@code on_floor} 属性；缺属性时按贴地板（true）处理。 */
    static boolean onFloor(BlockState state) {
        if (state == null) return true;
        for (Property<?> property : state.getProperties()) {
            if (property.getName().equals("on_floor") && property instanceof BooleanProperty flag) {
                return state.getValue(flag);
            }
        }
        return true;
    }

    /** 从方块状态读水平朝向；缺属性时默认朝北。 */
    static Direction facing(BlockState state) {
        if (state != null && state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        }
        return Direction.NORTH;
    }

    /** 这条输入是不是写给舵轮的（含单台简写与带坐标写法，支持全半角冒号）。 */
    static boolean addressed(String control) {
        if (control == null) return false;
        String trimmed = control.trim();
        if (isDevicePrefix(trimmed)) return true;
        int colon = firstColon(trimmed);
        if (colon < 0) return false;
        return isDevicePrefix(trimmed.substring(0, colon).trim());
    }

    /**
     * 解析舵轮输入：支持单台简写（{@code 舵轮:左} / {@code 舵轮:右} / {@code wheel:left} 等）
     * 与带坐标写法（{@code 舵轮:x,y,z:左} / {@code 舵轮:x,y,z:右}）。
     */
    static Resolution resolve(String control, BlockPos origin, List<BlockPos> wheels) {
        if (!addressed(control)) return new Resolution(null, null, "", "不是舵轮的输入");
        List<BlockPos> ordered = wheels.stream().sorted(ThrottleControls.POSITION_ORDER).toList();
        if (ordered.isEmpty()) return new Resolution(null, null, "", "这辆载具上没有舵轮");
        List<String> allNames = allCanonicalNames(ordered, origin);
        String trimmed = control.trim();
        int first = firstColon(trimmed);
        if (first < 0) {
            return new Resolution(null, null, "", "舵轮输入请写明方向（左或右），例如 舵轮:左、舵轮:右，船上有："
                    + String.join("、", allNames));
        }
        String rest = trimmed.substring(first + 1).trim();
        int second = firstColon(rest);
        if (second < 0) {
            // 单台简写：仅带方向（舵轮:左 / 舵轮:右）。
            Side side = parseSide(rest);
            if (side == null) {
                return new Resolution(null, null, "", "舵轮写法不对（应写成 舵轮:左、舵轮:右 或 舵轮:x,y,z:左），船上有："
                        + String.join("、", allNames));
            }
            if (ordered.size() == 1) {
                BlockPos only = ordered.getFirst();
                return new Resolution(only, side, name(only, origin, side), "");
            }
            return new Resolution(null, null, "", "船上有 " + ordered.size() + " 台舵轮，请写明哪一台："
                    + String.join("、", allNames));
        }
        // 带坐标完整写法：舵轮:x,y,z:左 / 舵轮:x,y,z:右。
        BlockPos offset = parseOffset(rest.substring(0, second).trim());
        Side side = parseSide(rest.substring(second + 1).trim());
        if (offset == null || side == null) {
            return new Resolution(null, null, "", "舵轮坐标或方向写法不对（应写成 舵轮:x,y,z:左 或 舵轮:x,y,z:右），船上有："
                    + String.join("、", allNames));
        }
        BlockPos wanted = origin.offset(offset);
        if (ordered.contains(wanted)) return new Resolution(wanted, side, name(wanted, origin, side), "");
        return new Resolution(null, null, "", "局部坐标 " + offset.getX() + "," + offset.getY() + "," + offset.getZ()
                + " 没有舵轮（船上有：" + String.join("、", allNames) + "）");
    }

    /**
     * 追踪一台舵轮某一侧（左或右）的两跳控制回路：
     * 1) 对应侧向比较器输出（比较器 {@code FACING} 指向舵轮，因此右打舵对应物理侧 {@code facing.getCounterClockWise()}、
     *    左打舵对应物理侧 {@code facing.getClockWise()}），
     *    支持紧邻比较器或隔一格实心导体的比较器，追踪比较器输出格及其强充能导体邻格里的执行件与无线红石发射端 → 同频收端六邻格执行件；
     * 2) 底部/顶部（按 {@code on_floor}）传动轴旋转输出，沿轴口与一格机械传动件追踪 2 跳内的执行件。
     */
    static Circuit traceCircuit(BlockPos wheel, BlockState wheelState, Side side, List<BlockPos> receivers,
            Function<BlockPos, BlockState> readBlock, Function<BlockPos, String> readBlockId,
            BiFunction<BlockPos, List<BlockPos>, SimulatedParts.LinkMatch> redstoneLinkReceivers) {
        Direction face = facing(wheelState);
        boolean floor = onFloor(wheelState);
        Map<BlockPos, String> actuators = new LinkedHashMap<>();
        Set<String> frequencies = new LinkedHashSet<>();
        Set<BlockPos> matchedReceivers = new LinkedHashSet<>();

        // 出路一：侧向比较器模拟红石输出（区分左右两路）。
        // 比较器 FACING 指向舵轮（= outDir.getOpposite()）：右打舵触发 FACING==face.getClockWise() -> 物理格在 face.getCounterClockWise()（面向舵轮的右手侧）；
        // 左打舵触发 FACING==face.getCounterClockWise() -> 物理格在 face.getClockWise()（面向舵轮的左手侧）。
        Direction outDir = side == Side.RIGHT ? face.getCounterClockWise() : face.getClockWise();
        boolean[] comparatorFlags = traceComparatorSide(wheel, outDir, receivers, readBlock, readBlockId,
                redstoneLinkReceivers, actuators, frequencies, matchedReceivers);

        // 出路二：底面或顶面传动轴输出（左右两路共用）。
        Direction shaftDir = floor ? Direction.DOWN : Direction.UP;
        boolean hasShaft = traceShaftSide(wheel, shaftDir, readBlockId, actuators);

        return new Circuit(comparatorFlags[0], hasShaft, comparatorFlags[1], frequencies, matchedReceivers.size(), actuators);
    }

    // 追踪舵轮单侧的比较器输出两跳：紧邻比较器或隔一格实心方块后的比较器 → 输出格（与强充能导体邻格）的执行件与无线红石链路。
    private static boolean[] traceComparatorSide(BlockPos wheel, Direction outDir, List<BlockPos> receivers,
            Function<BlockPos, BlockState> readBlock, Function<BlockPos, String> readBlockId,
            BiFunction<BlockPos, List<BlockPos>, SimulatedParts.LinkMatch> redstoneLinkReceivers,
            Map<BlockPos, String> actuators, Set<String> frequencies, Set<BlockPos> matchedReceivers) {
        BlockPos comparatorPos = findReadingComparator(wheel, outDir, readBlock, readBlockId);
        if (comparatorPos == null) return new boolean[]{false, false};
        boolean hasComparator = false;
        boolean hasTransmitter = false;
        BlockPos outputCell = comparatorPos.relative(outDir);
        Set<BlockPos> signalTargets = new LinkedHashSet<>();
        signalTargets.add(outputCell);
        BlockState outState = readBlock.apply(outputCell);
        if (outState != null && !outState.isAir()
                && outState.isRedstoneConductor(EmptyBlockGetter.INSTANCE, outputCell)) {
            for (Direction dir : Direction.values()) {
                BlockPos neighbor = outputCell.relative(dir);
                if (!neighbor.equals(comparatorPos) && !neighbor.equals(wheel)) signalTargets.add(neighbor);
            }
        }
        for (BlockPos target : signalTargets) {
            String id = readBlockId.apply(target);
            if (id == null) continue;
            if (VehicleParts.actuator(id)) {
                actuators.putIfAbsent(target.immutable(), id);
                hasComparator = true;
            }
            if (VehicleReading.REDSTONE_LINK.equals(id)) {
                SimulatedParts.LinkMatch match = redstoneLinkReceivers.apply(target, receivers);
                if (match != null) {
                    hasComparator = true;
                    hasTransmitter = true;
                    frequencies.add(match.first() + " + " + match.second());
                    matchedReceivers.addAll(match.receivers());
                }
            }
        }
        for (BlockPos receiver : matchedReceivers) {
            for (Direction dir : Direction.values()) {
                BlockPos neighbor = receiver.relative(dir);
                String id = readBlockId.apply(neighbor);
                if (id != null && VehicleParts.actuator(id)) {
                    actuators.putIfAbsent(neighbor.immutable(), id);
                }
            }
        }
        return new boolean[]{hasComparator, hasTransmitter};
    }

    // 找紧邻该侧或隔一格实心导体、且输入端朝向舵轮（FACING == outDir.getOpposite()）的比较器。
    private static BlockPos findReadingComparator(BlockPos wheel, Direction outDir,
            Function<BlockPos, BlockState> readBlock, Function<BlockPos, String> readBlockId) {
        BlockPos direct = wheel.relative(outDir);
        if (isReadingComparator(direct, outDir, readBlock, readBlockId)) return direct;
        BlockState bridge = readBlock.apply(direct);
        if (bridge != null && !bridge.isAir() && bridge.isRedstoneConductor(EmptyBlockGetter.INSTANCE, direct)) {
            BlockPos beyond = direct.relative(outDir);
            if (isReadingComparator(beyond, outDir, readBlock, readBlockId)) return beyond;
        }
        return null;
    }

    // 原版比较器的 HORIZONTAL_FACING 指向读取输入的背面，因此读舵轮的比较器应朝向 outDir.getOpposite()。
    private static boolean isReadingComparator(BlockPos pos, Direction outDir,
            Function<BlockPos, BlockState> readBlock, Function<BlockPos, String> readBlockId) {
        if (!COMPARATOR.equals(readBlockId.apply(pos))) return false;
        BlockState state = readBlock.apply(pos);
        if (state == null || !state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return true;
        return state.getValue(BlockStateProperties.HORIZONTAL_FACING) == outDir.getOpposite();
    }

    // 追踪舵轮底面或顶面传动轴输出（最多 2 跳）：先看轴口第一格，若是机械传动件再看它周围 5 个邻格里的执行件。
    private static boolean traceShaftSide(BlockPos wheel, Direction shaftDir, Function<BlockPos, String> readBlockId,
            Map<BlockPos, String> actuators) {
        BlockPos first = wheel.relative(shaftDir);
        String firstId = readBlockId.apply(first);
        if (firstId == null) return false;
        boolean found = false;
        if (VehicleParts.actuator(firstId)) {
            actuators.putIfAbsent(first.immutable(), firstId);
            found = true;
        }
        if (SHAFT_RELAYS.contains(firstId)) {
            for (Direction dir : Direction.values()) {
                BlockPos second = first.relative(dir);
                if (second.equals(wheel)) continue;
                String secondId = readBlockId.apply(second);
                if (secondId != null && VehicleParts.actuator(secondId)) {
                    actuators.putIfAbsent(second.immutable(), secondId);
                    found = true;
                }
            }
        }
        return found;
    }

    /** 解析左/右方向名（中文 左/右 与英文 left/right 均认）。 */
    static Side parseSide(String raw) {
        if (raw == null) return null;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "左", "left" -> Side.LEFT;
            case "右", "right" -> Side.RIGHT;
            default -> null;
        };
    }

    /** 列出船上所有舵轮的全部规范名（每台先左后右）。 */
    static List<String> allCanonicalNames(List<BlockPos> orderedWheels, BlockPos origin) {
        List<String> names = new ArrayList<>(orderedWheels.size() * 2);
        for (BlockPos wheel : orderedWheels) {
            names.add(name(wheel, origin, Side.LEFT));
            names.add(name(wheel, origin, Side.RIGHT));
        }
        return names;
    }

    private static boolean isDevicePrefix(String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return lower.equals("舵轮") || lower.equals("steering_wheel") || lower.equals("wheel");
    }

    private static BlockPos parseOffset(String text) {
        String[] parts = text.split("[,，]");
        if (parts.length != 3) return null;
        try {
            return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException bad) {
            return null;
        }
    }

    private static int firstColon(String text) {
        int half = text.indexOf(':');
        int full = text.indexOf('：');
        if (half < 0) return full;
        if (full < 0) return half;
        return Math.min(half, full);
    }
}
