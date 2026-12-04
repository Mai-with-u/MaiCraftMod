// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.InteractionRange;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * Simulated 的舵轮当一种机器：读当前目标转角、实际转角、角度上限（1～360）、握持状态与传动轴方向，
 * 用 {@code angle} 设置目标转角（当前上限范围内整数，设为 0 复位中立并停稳）、用 {@code angle_limit} 设置角度上限。
 * 地上和组装后的载具上都能调：若角色此刻离舵轮已在安全交互距离内，直接发原生数据包并等客户端同步，不走靠近步骤，
 * 船在行进中也能立刻调角或复位，坐在驾驶座上也不用离座；够不着时才走靠近后再调。
 */
final class SteeringWheelMachine implements MachineType, MachineSettings {

    /** 设置项键名：目标转角与角度上限。 */
    static final String SETTING_ANGLE = "angle";
    static final String SETTING_ANGLE_LIMIT = "angle_limit";
    /** 角度上限合法范围（度）。 */
    static final int MIN_LIMIT = 1;
    static final int MAX_LIMIT = 360;
    /** 发包后等客户端同步到目标值最多几刻（2 秒）；超时后交给上层读回核对，不再重发。 */
    static final int SYNC_TICKS = 40;

    private final SimulatedCompat compat;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪格方块；认方块由它回答。 */
    private final MachineKind machineKind;

    SteeringWheelMachine(SimulatedCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(StructureGeometry.STEERING_WHEEL, "舵轮", SimulatedCompat.MOD_ID,
                MachineRole.CONTROL, List.of(StructureGeometry.STEERING_WHEEL), services);
    }

    @Override public String id() {
        return machineKind.id();
    }

    @Override public String name() {
        return machineKind.name();
    }

    @Override public String modId() {
        return machineKind.modId();
    }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    @Override public MachineRole role() {
        return machineKind.role();
    }

    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        return List.of();
    }

    // 正在握持或偏离中立角视为运行中，中立停稳视为空闲；回报目标角度、当前角度、上限与输出方向。
    @Override public MachineState state(BlockPos at) {
        ClientLevel level = level();
        if (level == null || !level.isLoaded(at)) return MachineState.unknown("那一格没加载");
        SimulatedParts.WheelState state = compat.steeringWheelState(level, null, at);
        if (state == null) return MachineState.unknown("那一格读不到舵轮");
        boolean active = state.held() || Math.abs(state.targetAngle()) >= 0.5 || Math.abs(state.currentAngle()) >= 0.5;
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("目标角度", Math.round(state.targetAngle()));
        readings.put("当前角度", Math.round(state.currentAngle() * 10.0) / 10.0);
        readings.put("角度上限", state.angleLimit());
        readings.put("握持中", state.held());
        readings.put("传动轴方向", state.onFloor() ? "下" : "上");
        return new MachineState(active ? MachineState.Activity.RUNNING : MachineState.Activity.IDLE,
                null, null, List.of(), readings, "");
    }

    @Override public Optional<MachineSettings> settings() {
        return Optional.of(this);
    }

    @Override public List<MachineSetting> settings(BlockPos at) {
        return settingsOf(null, at);
    }

    @Override public List<MachineSetting> settingsOnStructure(String structureId, BlockPos at) {
        return settingsOf(structureId, at);
    }

    private List<MachineSetting> settingsOf(String structureId, BlockPos at) {
        ClientLevel level = level();
        SimulatedParts.WheelState state = level == null ? null : compat.steeringWheelState(level, structureId, at);
        if (state == null) return List.of();
        int limit = state.angleLimit();
        return List.of(
                new MachineSetting(SETTING_ANGLE, String.valueOf(Math.round(state.targetAngle())), List.of(),
                        "舵轮目标转角（当前范围 -" + limit + "～" + limit + " 的整数度，设为 0 复位中立并停稳）"),
                new MachineSetting(SETTING_ANGLE_LIMIT, String.valueOf(limit), List.of(),
                        "舵轮最大转角上限（1～360 的整数度）"));
    }

    @Override public Optional<Action> change(BlockPos at, String key, String value, Permissions permissions) {
        return change(null, at, key, value, permissions, services.approach());
    }

    @Override public Optional<Action> changeOnStructure(String structureId, BlockPos at, String key, String value,
            Permissions permissions, BringsPlayerClose reach) {
        return change(structureId, at, key, value, permissions, reach);
    }

    // 仅认 angle 与 angle_limit：参数非法直接以 INVALID_PARAMETER 失败，不退化成不支持。
    private Optional<Action> change(String structureId, BlockPos at, String key, String value, Permissions permissions,
            BringsPlayerClose reach) {
        if (SETTING_ANGLE.equals(key)) {
            Integer wanted = parseAngle(value);
            if (wanted == null) {
                return Optional.of(new Refused(Problem.of(Problem.Kind.INVALID_PARAMETER,
                        "舵轮的 angle 必须是整数度（不带空格、小数点或正号），收到「" + value + "」",
                        "把 angle 写成当前上限范围内的整数，例如 -90、0 或 45")));
            }
            // 先查此刻读到的上限，超限立刻拒掉；读不到时先卡在 ±360，到位后再按实际读取的上限核对。
            ClientLevel level = level();
            SimulatedParts.WheelState current = level == null ? null : compat.steeringWheelState(level, structureId, at);
            int limit = current != null ? current.angleLimit() : MAX_LIMIT;
            if (Math.abs(wanted) > limit) {
                return Optional.of(new Refused(Problem.of(Problem.Kind.INVALID_PARAMETER,
                        "舵轮的 angle 超出当前角度上限 ±" + limit + "°，收到「" + value + "」",
                        "改在 -" + limit + "～" + limit + " 范围内，或先用 angle_limit 调大角度上限")));
            }
            return Optional.of(adjustAngleAction(at.immutable(), wanted, permissions, reach,
                    new LiveSite(structureId, at.immutable())));
        }
        if (SETTING_ANGLE_LIMIT.equals(key)) {
            Integer wanted = parseAngleLimit(value);
            if (wanted == null) {
                return Optional.of(new Refused(Problem.of(Problem.Kind.INVALID_PARAMETER,
                        "舵轮的 angle_limit 必须是 1～360 的整数，收到「" + value + "」",
                        "把 angle_limit 写成 1～360 之间的整数，例如 90 或 180")));
            }
            return Optional.of(adjustLimitAction(at.immutable(), wanted, permissions, reach,
                    new LiveSite(structureId, at.immutable())));
        }
        return Optional.empty();
    }

    /** 构造调舵轮目标角的动作（测试可注入替身现场）。 */
    static Action adjustAngleAction(BlockPos at, int targetAngle, Permissions permissions, BringsPlayerClose reach,
            WheelSite site) {
        return new Adjust(at, false, targetAngle, permissions, reach, site);
    }

    /** 构造调舵轮角度上限的动作（测试可注入替身现场）。 */
    static Action adjustLimitAction(BlockPos at, int targetLimit, Permissions permissions, BringsPlayerClose reach,
            WheelSite site) {
        return new Adjust(at, true, targetLimit, permissions, reach, site);
    }

    /** 调舵轮时读写现场的最小接口，便于离线测试。 */
    interface WheelSite {
        boolean ready();
        Vec3 eye();
        double blockReach();
        Vec3 wheelCenter();
        SimulatedParts.WheelState readState();
        void writeAngle(float angle);
        void writeLimit(int limit);
    }

    private final class LiveSite implements WheelSite {
        private final String structureId;
        private final BlockPos at;

        LiveSite(String structureId, BlockPos at) {
            this.structureId = structureId;
            this.at = at;
        }

        @Override public boolean ready() {
            PlayerContext context = services.context().get();
            return context != null && context.level() != null && context.localPlayer() != null;
        }

        @Override public Vec3 eye() {
            return services.context().get().localPlayer().getEyePosition();
        }

        @Override public double blockReach() {
            return InteractionRange.blockReach(services.context().get().localPlayer());
        }

        @Override public Vec3 wheelCenter() {
            if (structureId == null) return Vec3.atCenterOf(at);
            PlayerContext context = services.context().get();
            Optional<SableStructures.Structure> ship = compat.structure(context.level(), context.localPlayer(), structureId);
            return ship.map(found -> found.pose().toWorld(Vec3.atCenterOf(at))).orElse(null);
        }

        @Override public SimulatedParts.WheelState readState() {
            return compat.steeringWheelState(services.context().get().level(), structureId, at);
        }

        @Override public void writeAngle(float angle) {
            // 配置单个目标角度时发 shouldStop=true，服务端立即更新目标角并释放握持，不会把舵轮卡在握持态。
            compat.steeringWheelSet(services.context().get().level(), structureId, at, angle, true);
        }

        @Override public void writeLimit(int limit) {
            compat.steeringWheelLimit(services.context().get().level(), structureId, at, limit);
        }
    }

    @Override public Optional<String> describeChange(String key, String before, String after) {
        if (SETTING_ANGLE.equals(key)) {
            if ("0".equals(after)) return Optional.of("舵轮已复位到 0°（原 " + before + "°）");
            return Optional.of("舵轮目标转角已调到 " + after + "°（原 " + before + "°）");
        }
        if (SETTING_ANGLE_LIMIT.equals(key)) {
            return Optional.of("舵轮角度上限已调到 ±" + after + "°（原 ±" + before + "°）");
        }
        return Optional.empty();
    }

    @Override public List<MachineState.Shown> output(BlockPos at) {
        return List.of();
    }

    /** 解析目标转角：仅接受规范整数（0 或 -?[1-9][0-9]*，无空格、无正号、无 -0、无前导零），确保与读回值一致。 */
    static Integer parseAngle(String value) {
        if (value == null || !value.matches("0|-?[1-9][0-9]*")) return null;
        try {
            int parsed = Integer.parseInt(value);
            return Math.abs(parsed) <= MAX_LIMIT ? parsed : null;
        } catch (NumberFormatException overflow) {
            return null;
        }
    }

    /** 解析角度上限：仅接受 1～360 的规范无符号整数字符串，确保与读回值一致。 */
    static Integer parseAngleLimit(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,2}")) return null;
        int parsed = Integer.parseInt(value);
        return parsed >= MIN_LIMIT && parsed <= MAX_LIMIT ? parsed : null;
    }

    private ClientLevel level() {
        PlayerContext context = services.context().get();
        return context == null ? null : context.level();
    }

    /**
     * 调整舵轮目标转角或角度上限：此刻在安全交互距离内直接发包并等客户端同步（船在动也不等停稳、坐着也不离座）；
     * 够不着才走靠近步骤到位后再发包。
     */
    private static final class Adjust implements Action {

        private final BlockPos at;
        private final boolean limitMode;
        private final int target;
        private final Permissions permissions;
        private final BringsPlayerClose reach;
        private final WheelSite site;

        private Action approaching;
        private boolean approached;
        private boolean sent;
        private int waited;

        Adjust(BlockPos at, boolean limitMode, int target, Permissions permissions, BringsPlayerClose reach, WheelSite site) {
            this.at = at;
            this.limitMode = limitMode;
            this.target = target;
            this.permissions = permissions;
            this.reach = reach;
            this.site = site;
        }

        @Override public ActionStatus tick(TickContext tick) {
            if (!site.ready()) {
                return ActionStatus.failed(Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，调不了舵轮"));
            }
            if (approaching != null) {
                ActionStatus status = approaching.tick(tick);
                if (status instanceof ActionStatus.Running) return status;
                approaching.close();
                approaching = null;
                if (status instanceof ActionStatus.Failed failed) return failed;
                return ActionStatus.progressed();
            }
            if (sent) {
                SimulatedParts.WheelState now = site.readState();
                boolean synced = now != null && (limitMode
                        ? now.angleLimit() == target
                        : Math.round(now.targetAngle()) == target && !now.held());
                return synced || ++waited >= SYNC_TICKS ? ActionStatus.done() : ActionStatus.running();
            }
            Vec3 center = site.wheelCenter();
            if (center == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "结构不见了，调不了舵轮"));
            }
            if (ThrottleLeverMachine.withinSafeReach(site.eye(), center, site.blockReach())) {
                SimulatedParts.WheelState current = site.readState();
                if (current == null) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "那一格不是舵轮了"));
                }
                if (!limitMode && Math.abs(target) > current.angleLimit()) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.INVALID_PARAMETER,
                            "舵轮的 angle 超出当前角度上限 ±" + current.angleLimit() + "°，收到「" + target + "」",
                            "改在 -" + current.angleLimit() + "～" + current.angleLimit() + " 范围内，或先调大 angle_limit"));
                }
                if (limitMode) site.writeLimit(target);
                else site.writeAngle(target);
                sent = true;
                return ActionStatus.progressed();
            }
            if (approached) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "走近后离舵轮还是太远，够不着"));
            }
            approached = true;
            approaching = reach.toward(ApproachTarget.ofBlock(at), permissions);
            if (approaching == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "走不到舵轮跟前"));
            }
            return ActionStatus.progressed();
        }

        @Override public void pause() {
            if (approaching != null) approaching.pause();
        }

        @Override public void close() {
            if (approaching != null) {
                approaching.close();
                approaching = null;
            }
        }

        @Override public Interruptibility interruptibility() {
            return approaching != null ? approaching.interruptibility() : Interruptibility.WORKING;
        }

        @Override public String describe() {
            return limitMode ? "把舵轮角度上限调到 ±" + target + "°" : "把舵轮转角调到 " + target + "°";
        }
    }
}
