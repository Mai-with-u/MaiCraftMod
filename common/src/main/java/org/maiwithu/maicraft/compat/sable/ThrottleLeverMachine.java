// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineSettings;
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
 * Simulated 的油门拉杆当一种机器：读当前红石输出档位（0～15）与反转方向，用 {@code signal} 设置项调整输出档位。
 * 地上和组装后的载具上都能调：若角色此刻离拉杆已在安全交互距离内，直接发原生信号包并等客户端同步，不走靠近步骤，
 * 船在行进中也能立刻收油或推杆，坐在驾驶座上也不用离座；够不着时才走靠近后再拨。
 */
final class ThrottleLeverMachine implements MachineType, MachineSettings {

    /** 设置项键名：红石输出档位。 */
    static final String SETTING_SIGNAL = "signal";
    /** 红石输出档位范围。 */
    static final int MIN_SIGNAL = 0;
    static final int MAX_SIGNAL = 15;
    /** 发包后等客户端同步到目标档位最多几刻（2 秒）；超时后交给上层读回核对，不再重发。 */
    static final int SYNC_TICKS = 40;
    /** 相对角色方块交互距离的安全放宽余量（服务端校验 reach + 1.0，客户端按 reach + 0.5 留足安全边距）。 */
    static final double SERVER_REACH_MARGIN = 0.5;

    private final SimulatedCompat compat;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪格方块；认方块由它回答。 */
    private final MachineKind machineKind;

    ThrottleLeverMachine(SimulatedCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(StructureGeometry.THROTTLE_LEVER, "油门拉杆", SimulatedCompat.MOD_ID,
                MachineRole.CONTROL, List.of(StructureGeometry.THROTTLE_LEVER), services);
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

    // 输出大于 0 视为运行中、0 视为空闲；同时回报当前输出档位与是否反转方向。
    @Override public MachineState state(BlockPos at) {
        ClientLevel level = level();
        if (level == null || !level.isLoaded(at)) return MachineState.unknown("那一格没加载");
        Integer output = compat.throttleState(level, null, at);
        if (output == null) return MachineState.unknown("那一格读不到油门拉杆");
        boolean flipped = inverted(level.getBlockState(at));
        return new MachineState(output > 0 ? MachineState.Activity.RUNNING : MachineState.Activity.IDLE,
                null, null, List.of(), Map.of("输出档位", output, "方向反转", flipped), "");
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
        Integer output = level == null ? null : compat.throttleState(level, structureId, at);
        if (output == null) return List.of();
        return List.of(new MachineSetting(SETTING_SIGNAL, String.valueOf(output), List.of(),
                "红石输出档位（0～15 的整数，0 关闭、15 满档）"));
    }

    @Override public Optional<Action> change(BlockPos at, String key, String value, Permissions permissions) {
        return change(null, at, key, value, permissions, services.approach());
    }

    @Override public Optional<Action> changeOnStructure(String structureId, BlockPos at, String key, String value,
            Permissions permissions, BringsPlayerClose reach) {
        return change(structureId, at, key, value, permissions, reach);
    }

    // 只认 signal：参数非法时直接返回以 INVALID_PARAMETER 失败的动作，不退化成不支持；合法时按此刻距离决定直发还是先靠近。
    private Optional<Action> change(String structureId, BlockPos at, String key, String value, Permissions permissions,
            BringsPlayerClose reach) {
        if (!SETTING_SIGNAL.equals(key)) return Optional.empty();
        Integer wanted = parseSignal(value);
        if (wanted == null) {
            return Optional.of(new Refused(Problem.of(Problem.Kind.INVALID_PARAMETER,
                    "油门拉杆的 signal 必须是 0～15 的整数，收到「" + value + "」",
                    "把 signal 写成 0～15 之间的整数，例如 0（关闭）或 15（满档）")));
        }
        return Optional.of(adjustAction(at.immutable(), wanted, permissions, reach, new LiveSite(structureId, at.immutable())));
    }

    /** 构造拨动油门拉杆的动作（测试可注入替身现场，离线验行进中直发与超距先靠近）。 */
    static Action adjustAction(BlockPos at, int target, Permissions permissions, BringsPlayerClose reach, LeverSite site) {
        return new Adjust(at, target, permissions, reach, site);
    }

    /** 拨动油门拉杆时读取与写入现场的最小接口，便于离线测试。 */
    interface LeverSite {
        boolean ready();
        Vec3 eye();
        double blockReach();
        Vec3 leverCenter();
        Integer readSignal();
        void writeSignal(int signal);
    }

    private final class LiveSite implements LeverSite {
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

        @Override public Vec3 leverCenter() {
            if (structureId == null) return Vec3.atCenterOf(at);
            PlayerContext context = services.context().get();
            Optional<SableStructures.Structure> ship = compat.structure(context.level(), context.localPlayer(), structureId);
            return ship.map(found -> found.pose().toWorld(Vec3.atCenterOf(at))).orElse(null);
        }

        @Override public Integer readSignal() {
            return compat.throttleState(services.context().get().level(), structureId, at);
        }

        @Override public void writeSignal(int signal) {
            compat.throttleSet(services.context().get().level(), structureId, at, signal);
        }
    }

    @Override public Optional<String> describeChange(String key, String before, String after) {
        if (!SETTING_SIGNAL.equals(key)) return Optional.empty();
        return Optional.of("油门拉杆已调到 " + after + " 档（原 " + before + " 档）");
    }

    @Override public List<MachineState.Shown> output(BlockPos at) {
        return List.of();
    }

    /** 解析目标输出档位：仅接受规范的 0～15 无符号整数字符串（无空格、无正负号、无前导零），确保与读回值一致。 */
    static Integer parseSignal(String value) {
        if (value == null || !value.matches("0|[1-9]|1[0-5]")) return null;
        return Integer.parseInt(value);
    }

    /** 从方块状态读方向反转属性（inverted）；没有该属性按未反转返回 false。 */
    static boolean inverted(BlockState state) {
        if (state == null) return false;
        for (Property<?> property : state.getProperties()) {
            if (property.getName().equals("inverted") && property instanceof BooleanProperty flag) {
                return state.getValue(flag);
            }
        }
        return false;
    }

    /** 判断眼睛到油门拉杆中心是否在安全交互距离内（严格小于服务端 reach + 1.0）。 */
    static boolean withinSafeReach(Vec3 eye, Vec3 center, double blockReach) {
        return eye.distanceTo(center) <= blockReach + SERVER_REACH_MARGIN;
    }

    private ClientLevel level() {
        PlayerContext context = services.context().get();
        return context == null ? null : context.level();
    }

    /**
     * 拨动油门拉杆：此刻已经够得着就直接发包并等客户端同步（船在动也不等停稳、坐着也不离座）；
     * 够不着才走靠近步骤到位后再发包。
     */
    private static final class Adjust implements Action {

        private final BlockPos at;
        private final int target;
        private final Permissions permissions;
        private final BringsPlayerClose reach;
        private final LeverSite site;

        private Action approaching;
        private boolean approached;
        private boolean sent;
        private int waited;

        Adjust(BlockPos at, int target, Permissions permissions, BringsPlayerClose reach, LeverSite site) {
            this.at = at;
            this.target = target;
            this.permissions = permissions;
            this.reach = reach;
            this.site = site;
        }

        @Override public ActionStatus tick(TickContext tick) {
            if (!site.ready()) {
                return ActionStatus.failed(Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，拨不了油门拉杆"));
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
                // 发过包后只等客户端同步到目标档位，等满 2 秒交给上层读回核对，不重发第二次。
                Integer now = site.readSignal();
                return (now != null && now == target) || ++waited >= SYNC_TICKS
                        ? ActionStatus.done() : ActionStatus.running();
            }
            Vec3 center = site.leverCenter();
            if (center == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "结构不见了，拨不了油门拉杆"));
            }
            if (withinSafeReach(site.eye(), center, site.blockReach())) {
                // 已经够得着：跳过靠近直接发包，这样船在行进中也能立刻调档或收油，不必等停稳也不必离座。
                if (site.readSignal() == null) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "那一格不是油门拉杆了"));
                }
                site.writeSignal(target);
                sent = true;
                return ActionStatus.progressed();
            }
            if (approached) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "走近后离油门拉杆还是太远，够不着"));
            }
            approached = true;
            approaching = reach.toward(ApproachTarget.ofBlock(at), permissions);
            if (approaching == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "走不到油门拉杆跟前"));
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
            return "把油门拉杆调到 " + target + " 档";
        }
    }
}
