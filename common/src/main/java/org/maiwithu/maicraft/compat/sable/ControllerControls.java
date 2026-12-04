// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * 机械动力讲台遥控器（{@code create:lectern_controller}）与手持遥控器（{@code create:linked_controller}）
 * 在载具控制回路与操纵表里的命名、六键别名解析、规范化与有效距离判断（纯函数）。
 *
 * <p>命名约定：
 * <ul>
 *   <li>讲台遥控器：规范名写作 {@code 讲台:<x>,<y>,<z>:<键>}（相对结构稳定基准格的无空格局部偏移）；
 *       船上恰有 1 台讲台时也认单台简写 {@code 讲台:<键>}（及英文别名），统一归一化成带坐标规范名。</li>
 *   <li>手持遥控器：规范名写作 {@code 遥控器:<键>}（{@code 上/下/左/右/跳/潜行}，兼容前/后/跳跃与英文别名）。</li>
 * </ul>
 */
final class ControllerControls {

    /** 机械动力讲台遥控器方块 ID。 */
    static final String LECTERN_CONTROLLER = "create:lectern_controller";
    /** 机械动力手持无线遥控器物品 ID。 */
    static final String LINKED_CONTROLLER = "create:linked_controller";
    /** Create 服务端按键超时 30 刻，客户端原生每 5 刻重发一次按住保活。 */
    static final int KEEPALIVE_TICKS = 5;
    /** 选座时坐姿眼位距讲台中心的最大允许距离（格）：严格低于服务端默认 0.4 * 4.5 = 1.8 格并留余量。 */
    static final double LECTERN_SEAT_EYE_LIMIT = 1.65;
    /** 服务端讲台有效距离系数（0.4 * BLOCK_INTERACTION_RANGE）与客户端提前收手余量（格）。 */
    static final double LECTERN_REACH_FACTOR = 0.4;
    static final double LECTERN_REACH_MARGIN = 0.05;
    /** 坐在机械动力座位上时玩家眼睛相对座位格底面的高度估计（格）。 */
    static final double SEAT_EYE_HEIGHT = 1.15;
    /** 站立在甲板上时玩家眼睛相对脚底格面的高度（格）。 */
    static final double STANDING_EYE_HEIGHT = 1.62;

    /** 六键规范中文名，按 Create 遥控器按钮序号 0..5 排列。 */
    static final List<String> BUTTON_NAMES = List.of("上", "下", "左", "右", "跳", "潜行");

    /** 遥控器与讲台共用的六键别名表（小写匹配）。 */
    static final Map<String, Integer> BUTTONS = Map.ofEntries(
            Map.entry("上", 0), Map.entry("前", 0), Map.entry("up", 0), Map.entry("forward", 0),
            Map.entry("下", 1), Map.entry("后", 1), Map.entry("down", 1), Map.entry("back", 1),
            Map.entry("左", 2), Map.entry("left", 2),
            Map.entry("右", 3), Map.entry("right", 3),
            Map.entry("跳", 4), Map.entry("跳跃", 4), Map.entry("jump", 4),
            Map.entry("潜行", 5), Map.entry("sneak", 5));

    /**
     * 一路讲台或手持遥控器的按键绑定：讲台时 {@code lectern} 为地块坐标，手持遥控器时为 null。
     *
     * @param lectern 讲台地块坐标；手持遥控器为 null
     * @param button  按钮序号（0..5）
     */
    record Binding(BlockPos lectern, int button) {

        boolean isLectern() {
            return lectern != null;
        }
    }

    /**
     * 解析一条讲台或手持遥控器输入的结论。
     *
     * @param lectern   命中的讲台地块坐标；手持遥控器或未命中为 null
     * @param button    命中的按钮序号（0..5）；未命中为 -1
     * @param canonical 规范名；未命中为空串
     * @param problem   未命中的原因；命中为空串
     */
    record Resolution(BlockPos lectern, int button, String canonical, String problem) {

        boolean matched() {
            return button >= 0 && problem.isEmpty();
        }

        Binding toBinding() {
            return new Binding(lectern, button);
        }
    }

    private ControllerControls() {}

    /** 结构上的全部讲台遥控器，按地块坐标稳定排序。 */
    static List<BlockPos> sortedLecterns(StructureGeometry.Scan scan) {
        return scan.partsOf(StructureGeometry.LECTERN_CONTROLLER).stream()
                .sorted(ThrottleControls.POSITION_ORDER).toList();
    }

    /** 按钮序号对应的规范中文键名（越界回空串）。 */
    static String buttonName(int button) {
        return button >= 0 && button < BUTTON_NAMES.size() ? BUTTON_NAMES.get(button) : "";
    }

    /** 键名别名换成按钮序号（0..5），不认得返回 -1。 */
    static int buttonIndex(String raw) {
        if (raw == null) return -1;
        Integer found = BUTTONS.get(raw.trim().toLowerCase(Locale.ROOT));
        return found == null ? -1 : found;
    }

    /** 一台讲台某键的规范名：{@code 讲台:<x>,<y>,<z>:<键>}。 */
    static String lecternName(BlockPos lectern, BlockPos origin, int button) {
        BlockPos offset = lectern.subtract(origin);
        return "讲台:" + offset.getX() + "," + offset.getY() + "," + offset.getZ() + ":" + buttonName(button);
    }

    /** 手持遥控器某键的规范名：{@code 遥控器:<键>}。 */
    static String remoteName(int button) {
        return "遥控器:" + buttonName(button);
    }

    /** 坐姿眼位（地块坐标）：座位格底面中心向上 1.15 格。 */
    static Vec3 seatEye(BlockPos seat) {
        return new Vec3(seat.getX() + 0.5, seat.getY() + SEAT_EYE_HEIGHT, seat.getZ() + 0.5);
    }

    /** 站姿眼位（地块坐标）：甲板格脚底中心向上 1.62 格。 */
    static Vec3 standingEye(BlockPos deckLocal) {
        return new Vec3(deckLocal.getX() + 0.5, deckLocal.getY() + STANDING_EYE_HEIGHT, deckLocal.getZ() + 0.5);
    }

    /** 坐在这个座位上是否够得着讲台遥控器（坐姿眼位距讲台中心 <= 1.65 格，严于服务端 1.8 格踢出线）。 */
    static boolean seatCanReachLectern(BlockPos seat, BlockPos lectern) {
        return seatEye(seat).distanceTo(Vec3.atCenterOf(lectern)) <= LECTERN_SEAT_EYE_LIMIT;
    }

    /** 站在这个甲板格上是否够得着讲台遥控器（站姿眼位距讲台中心 <= 1.65 格）。 */
    static boolean standingCanReachLectern(BlockPos deckLocal, BlockPos lectern) {
        return standingEye(deckLocal).distanceTo(Vec3.atCenterOf(lectern)) <= LECTERN_SEAT_EYE_LIMIT;
    }

    /** 运行期核对角色眼睛是否仍在讲台有效交互范围内（严格小于 0.4 * blockReach - 0.05）。 */
    static boolean withinLecternRange(Vec3 eye, Vec3 lecternCenter, double blockReach) {
        double limit = lecternLimit(blockReach);
        return eye.distanceTo(lecternCenter) < limit;
    }

    /** 当前交互距离下的讲台运行期收手阈值（格）。 */
    static double lecternLimit(double blockReach) {
        return LECTERN_REACH_FACTOR * blockReach - LECTERN_REACH_MARGIN;
    }

    /** 这条输入是不是写给讲台遥控器的。 */
    static boolean addressedLectern(String control) {
        if (control == null) return false;
        String trimmed = control.trim();
        if (isLecternPrefix(trimmed)) return true;
        int colon = firstColon(trimmed);
        return colon >= 0 && isLecternPrefix(trimmed.substring(0, colon).trim());
    }

    /** 这条输入是不是写给手持遥控器的。 */
    static boolean addressedRemote(String control) {
        if (control == null) return false;
        String trimmed = control.trim();
        if (isRemotePrefix(trimmed)) return true;
        int colon = firstColon(trimmed);
        return colon >= 0 && isRemotePrefix(trimmed.substring(0, colon).trim());
    }

    /** 这条输入是不是写给讲台或手持遥控器之一的。 */
    static boolean addressed(String control) {
        return addressedLectern(control) || addressedRemote(control);
    }

    /** 解析一条讲台或手持遥控器输入。 */
    static Resolution resolve(String control, BlockPos origin, List<BlockPos> lecterns) {
        if (addressedLectern(control)) return resolveLectern(control, origin, lecterns);
        if (addressedRemote(control)) return resolveRemote(control);
        return new Resolution(null, -1, "", "不是讲台遥控器或手持遥控器的输入");
    }

    /**
     * 解析讲台遥控器输入：船上恰有 1 台讲台时支持简写 {@code 讲台:上}，多台需写 {@code 讲台:x,y,z:上}；
     * 命中时统一归一化成带坐标的规范名。
     */
    static Resolution resolveLectern(String control, BlockPos origin, List<BlockPos> lecterns) {
        if (!addressedLectern(control)) return new Resolution(null, -1, "", "不是讲台遥控器的输入");
        List<BlockPos> ordered = lecterns.stream().sorted(ThrottleControls.POSITION_ORDER).toList();
        if (ordered.isEmpty()) return new Resolution(null, -1, "", "这辆载具上没有讲台遥控器");
        List<String> coords = lecternSamples(ordered, origin);
        String trimmed = control.trim();
        int first = firstColon(trimmed);
        if (first < 0) {
            return new Resolution(null, -1, "", "讲台输入请写明键名（上、下、左、右、跳、潜行），例如 讲台:上；船上有："
                    + String.join("、", coords));
        }
        String rest = trimmed.substring(first + 1).trim();
        int second = firstColon(rest);
        if (second < 0) {
            int button = buttonIndex(rest);
            if (button < 0) {
                return new Resolution(null, -1, "", "认不出讲台的键「" + rest
                        + "」（写 上、下、左、右、跳、潜行，多台写 讲台:x,y,z:上）；船上有：" + String.join("、", coords));
            }
            if (ordered.size() == 1) {
                BlockPos only = ordered.getFirst();
                return new Resolution(only, button, lecternName(only, origin, button), "");
            }
            return new Resolution(null, -1, "", "船上有 " + ordered.size() + " 台讲台遥控器，请写明哪一台："
                    + String.join("、", coords));
        }
        BlockPos offset = parseOffset(rest.substring(0, second).trim());
        int button = buttonIndex(rest.substring(second + 1).trim());
        if (offset == null || button < 0) {
            return new Resolution(null, -1, "", "讲台坐标或键名写法不对（应写成 讲台:x,y,z:上，键写 上/下/左/右/跳/潜行）；船上有："
                    + String.join("、", coords));
        }
        BlockPos wanted = origin.offset(offset);
        if (ordered.contains(wanted)) return new Resolution(wanted, button, lecternName(wanted, origin, button), "");
        return new Resolution(null, -1, "", "局部坐标 " + offset.getX() + "," + offset.getY() + "," + offset.getZ()
                + " 没有讲台遥控器（船上有：" + String.join("、", coords) + "）");
    }

    /** 解析手持遥控器输入：{@code 遥控器:上} / {@code 遥控器:跳} 等，归一化成 {@code 遥控器:<规范中文键>}。 */
    static Resolution resolveRemote(String control) {
        if (!addressedRemote(control)) return new Resolution(null, -1, "", "不是手持遥控器的输入");
        String trimmed = control.trim();
        int first = firstColon(trimmed);
        if (first < 0) {
            return new Resolution(null, -1, "", "遥控器输入请写明键名（上、下、左、右、跳、潜行），例如 遥控器:上");
        }
        int button = buttonIndex(trimmed.substring(first + 1).trim());
        if (button < 0) {
            return new Resolution(null, -1, "", "认不出是遥控器的哪个键（上、下、左、右、跳、潜行）");
        }
        return new Resolution(null, button, remoteName(button), "");
    }

    /** 列出船上所有讲台的示例规范名（每台给一个“上”键示例，避免报错信息冗长）。 */
    private static List<String> lecternSamples(List<BlockPos> ordered, BlockPos origin) {
        List<String> list = new ArrayList<>(ordered.size());
        for (BlockPos pos : ordered) list.add(lecternName(pos, origin, 0));
        return list;
    }

    private static boolean isLecternPrefix(String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return lower.equals("讲台") || lower.equals("讲台遥控器")
                || lower.equals("lectern") || lower.equals("lectern_controller");
    }

    private static boolean isRemotePrefix(String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return lower.equals("遥控器") || lower.equals("无线遥控器")
                || lower.equals("remote") || lower.equals("linked_controller");
    }

    private static int firstColon(String text) {
        int half = text.indexOf(':');
        int full = text.indexOf('：');
        if (half < 0) return full;
        if (full < 0) return half;
        return Math.min(half, full);
    }

    private static BlockPos parseOffset(String text) {
        String[] parts = text.split("[,，]");
        if (parts.length != 3) return null;
        try {
            return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException wrong) {
            return null;
        }
    }
}
