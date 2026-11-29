// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 在驾驶位上逐条试按无线红石打字机、试推油门拉杆或试转舵轮（支持混测）：
 * 驾驶位准备好（按需腾手、坐下、接管，见 {@link TypewriterCockpit}）→
 * 每条输入先观察 8 刻基线漂移（若油门拉杆原本已在 15 档先拉回 0 档，若舵轮原本偏离中立先复位到 0° 并记明）→
 * 按住键、推满 15 档或向目标侧打满舵保持给定刻数 → 松开键或复原控制件再看 10 刻（原生有延迟）→
 * 每 5 刻记一次结构挪了多少、转了多少 → 全部测完交还控制件。
 * 中途结构不见了、控制件断开或超距、从座位上掉下来：先松键并复位控制件再停，写明原因。
 */
final class TypewriterTrial implements VehicleDriver.Run {

    /** 按/推之前观察基线漂移几刻。 */
    static final int NEUTRAL_TICKS = 8;
    /** 松开/复原后再看几刻：原生从操作到收端、到桨叶转起来有延迟。 */
    static final int AFTER_TICKS = 10;
    /** 每几刻记一次样本。 */
    static final int SAMPLE_EVERY = 5;
    /** 交还后等无线红石打字机熄掉最多几刻。 */
    static final int DISCONNECT_TICKS = 40;

    /** 一条试测输入的种类：无线红石打字机键、油门拉杆、舵轮，或其他不认得的写法。 */
    enum Kind { TYPEWRITER, THROTTLE, STEERING_WHEEL, OTHER }

    /**
     * 一条要试测的输入。
     *
     * @param control   原样名字
     * @param kind      输入种类
     * @param key       无线红石打字机键码（非无线红石打字机或不认得为 -1）
     * @param throttle  命中的油门拉杆或舵轮地块坐标（非此类控制件或未命中为 null）
     * @param wheelSide 舵轮打舵侧（左或右）；非舵轮为 null
     * @param canonical 油门拉杆或舵轮规范名；其余为空串
     * @param problem   解析失败原因；正常为空串
     * @param ticks     保持刻数
     */
    record Planned(String control, Kind kind, int key, BlockPos throttle, SteeringWheelControls.Side wheelSide,
                   String canonical, String problem, int ticks) {

        /** 兼容不带舵轮方向的旧构造器。 */
        Planned(String control, Kind kind, int key, BlockPos throttle, String canonical, String problem, int ticks) {
            this(control, kind, key, throttle, null, canonical, problem, ticks);
        }

        /** 写进结果与操纵表的名字：油门拉杆与舵轮统一成规范名，其余保持原样。 */
        String reportedControl() {
            return (kind == Kind.THROTTLE || kind == Kind.STEERING_WHEEL) && !canonical.isEmpty() ? canonical : control;
        }
    }

    private enum Step { PREPARE, NEUTRAL, HOLD, AFTER, DISCONNECT }

    private final SimulatedCompat compat;
    private final PlayerServices services;
    private final String structureId;
    private final TypewriterDriver.Station station;
    private final TypewriterCockpit cockpit;
    private final List<Planned> planned;
    private final List<VehicleDriver.Tried> tried = new ArrayList<>();
    private final List<VehicleDriver.Sample> samples = new ArrayList<>();

    private Step step = Step.PREPARE;
    private int index;
    private long stepStart = Long.MIN_VALUE;
    private long pressedAt;
    private SableStructures.Pose neutralPose;
    private SableStructures.Pose pressPose;
    private SableStructures.Pose lastPose;
    private boolean disconnected;
    private Set<Integer> bound;
    /** 当前油门或舵轮试测项复原时的目标值与基线前复位备注。 */
    private int restoreSignal;
    private float restoreAngle;
    private String preResetNote = "";
    private VehicleDriver.Report report;

    TypewriterTrial(SimulatedCompat compat, PlayerServices services, String structureId, TypewriterDriver.Station station,
            List<Planned> planned) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.structureId = Objects.requireNonNull(structureId, "structureId");
        this.station = Objects.requireNonNull(station, "station");
        this.planned = List.copyOf(planned);
        boolean needTypewriter = this.planned.stream().anyMatch(item -> item.kind() == Kind.TYPEWRITER)
                && station.typewriter() != null;
        Set<BlockPos> activeThrottles = new LinkedHashSet<>();
        Set<BlockPos> activeWheels = new LinkedHashSet<>();
        for (Planned item : this.planned) {
            if (item.kind() == Kind.THROTTLE && item.throttle() != null) activeThrottles.add(item.throttle());
            if (item.kind() == Kind.STEERING_WHEEL && item.throttle() != null) activeWheels.add(item.throttle());
        }
        this.cockpit = new TypewriterCockpit(compat, services, structureId, station, needTypewriter,
                activeThrottles, activeWheels);
    }

    @Override public ActionStatus tick(TickContext tick) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null || context.input() == null) {
            return stop(null, Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，试测不了"));
        }
        long now = level.getGameTime();
        if (stepStart == Long.MIN_VALUE) stepStart = now;
        Optional<SableStructures.Structure> ship = compat.structure(level, player, structureId);
        if (ship.isEmpty()) return stop(level, Problem.of(Problem.Kind.TARGET_GONE, "结构不见了"));
        lastPose = ship.get().pose();
        if (step == Step.PREPARE) {
            ActionStatus prepared = cockpit.prepare(tick);
            if (prepared instanceof ActionStatus.Failed failed) return stop(level, failed.problem());
            if (!(prepared instanceof ActionStatus.Done)) return prepared;
            return go(Step.NEUTRAL, now);
        }
        if (step != Step.DISCONNECT) {
            // 试测期间每刻核对：无线红石打字机（若使用）还接管着、油门拉杆在距内、座位还坐着。
            String lost = cockpit.lost(level, player, ship.get());
            if (lost != null) return stop(level, Problem.of(Problem.Kind.STUCK, lost));
        }
        return switch (step) {
            case NEUTRAL -> neutral(level, now);
            case HOLD -> hold(level, now);
            case AFTER -> after(now);
            case DISCONNECT -> disconnect(level, now);
            case PREPARE -> ActionStatus.running();
        };
    }

    // 先观察 8 刻基线漂移：认不出、没绑、或找不到的输入这里跳过并写明。
    private ActionStatus neutral(ClientLevel level, long now) {
        if (index >= planned.size()) return go(Step.DISCONNECT, now);
        if (cockpit.usesTypewriter() && bound == null) bound = cockpit.bound(level);
        Planned input = planned.get(index);
        String skip = skipReason(level, input);
        if (skip != null) {
            tried.add(new VehicleDriver.Tried(input.reportedControl(), input.ticks(), false, true, "", null, skip, List.of()));
            index++;
            return go(Step.NEUTRAL, now);
        }
        if (neutralPose == null) {
            prepareBaseline(level, input);
            neutralPose = lastPose;
            stepStart = now;
        }
        if (now - stepStart < NEUTRAL_TICKS) return ActionStatus.running();
        pressPose = lastPose;
        pressedAt = now;
        samples.clear();
        sample(now, true);
        engageInput(level, input);
        return go(Step.HOLD, now);
    }

    // 开始观察 8 刻基线前：若油门拉杆原本满档则先拉回 0 档，若舵轮原本偏离中立则先复位 0°，避免测不出真实增量。
    private void prepareBaseline(ClientLevel level, Planned input) {
        preResetNote = "";
        restoreSignal = 0;
        restoreAngle = 0f;
        if (input.kind() == Kind.THROTTLE) {
            Integer current = compat.throttleState(level, structureId, input.throttle());
            int originSignal = current == null ? 0 : current;
            if (originSignal >= ThrottleLeverMachine.MAX_SIGNAL) {
                cockpit.setThrottle(level, input.throttle(), 0);
                restoreSignal = 0;
                preResetNote = "拉杆本来就在 15 档，先拉回 0 档再推满试测";
            } else {
                restoreSignal = originSignal;
            }
        } else if (input.kind() == Kind.STEERING_WHEEL) {
            SimulatedParts.WheelState state = compat.steeringWheelState(level, structureId, input.throttle());
            float originAngle = state == null ? 0f : state.targetAngle();
            if (Math.abs(originAngle) >= 1.0f) {
                cockpit.setSteeringWheel(level, input.throttle(), 0f, true);
                restoreAngle = 0f;
                preResetNote = "舵轮原本偏在 " + Math.round(originAngle) + "°，先复位到 0° 并释放握持再试测";
            } else {
                restoreAngle = 0f;
            }
        }
    }

    // 施加试测动作：无线红石打字机按键、油门拉杆推满 15 档、舵轮向目标侧打满角度上限。
    private void engageInput(ClientLevel level, Planned input) {
        if (input.kind() == Kind.THROTTLE) {
            cockpit.setThrottle(level, input.throttle(), ThrottleLeverMachine.MAX_SIGNAL);
        } else if (input.kind() == Kind.STEERING_WHEEL) {
            SimulatedParts.WheelState state = compat.steeringWheelState(level, structureId, input.throttle());
            if (state != null) {
                float fullAngle = SteeringWheelControls.targetAngleFor(
                        state.facing(), state.angleLimit(), input.wheelSide(), 1.0);
                cockpit.setSteeringWheel(level, input.throttle(), fullAngle, false);
            }
        } else {
            cockpit.hold(Set.of(input.key()));
        }
    }

    // 按住键、推满油门或打满舵保持给定刻数，每 5 刻记一次；到了松开或复原。
    private ActionStatus hold(ClientLevel level, long now) {
        Planned input = planned.get(index);
        if ((now - pressedAt) % SAMPLE_EVERY == 0) sample(now, true);
        if (now - pressedAt < input.ticks()) return ActionStatus.running();
        if (input.kind() == Kind.THROTTLE) {
            cockpit.restoreThrottle(level, input.throttle(), restoreSignal);
        } else if (input.kind() == Kind.STEERING_WHEEL) {
            cockpit.restoreSteeringWheel(level, input.throttle(), restoreAngle);
        } else {
            cockpit.hold(Set.of());
        }
        return go(Step.AFTER, now);
    }

    // 松开/复原后再看 10 刻；看完算这一条的反应，接着下一条。
    private ActionStatus after(long now) {
        Planned input = planned.get(index);
        boolean last = now - stepStart >= AFTER_TICKS;
        if ((now - pressedAt) % SAMPLE_EVERY == 0 || last) sample(now, false);
        if (!last) return ActionStatus.running();
        VehicleDriver.Effect effect = effect(now - pressedAt);
        String text = response(effect, now - pressedAt) + (preResetNote.isEmpty() ? "" : "；" + preResetNote);
        tried.add(new VehicleDriver.Tried(input.reportedControl(), input.ticks(), true, true,
                text, effect, preResetNote, samples));
        index++;
        return go(Step.NEUTRAL, now);
    }

    // 全部测完：仅油门拉杆或舵轮时直接完成，用了无线红石打字机就交还并等它熄掉。
    private ActionStatus disconnect(ClientLevel level, long now) {
        cockpit.disconnect(level);
        if (!cockpit.usesTypewriter()) {
            disconnected = true;
            return finish("试测完成，控制件已复原");
        }
        if (!cockpit.lit(level)) {
            disconnected = true;
            return finish("按完交还了无线红石打字机");
        }
        if (now - stepStart >= DISCONNECT_TICKS) return finish("交还无线红石打字机后 " + DISCONNECT_TICKS / 20 + " 秒它还亮着");
        return ActionStatus.running();
    }

    private String skipReason(ClientLevel level, Planned input) {
        if (input.kind() == Kind.OTHER) {
            return "不是无线红石打字机、油门拉杆或舵轮的输入（写 打字机:W、油门:0,1,-2、舵轮:0,1,-2:左 或单台简写 油门/舵轮:左）";
        }
        if (input.kind() == Kind.THROTTLE) {
            if (!input.problem().isEmpty()) return input.problem();
            if (input.throttle() == null || compat.throttleState(level, structureId, input.throttle()) == null) {
                return "这台油门拉杆在结构上读不到";
            }
            return null;
        }
        if (input.kind() == Kind.STEERING_WHEEL) {
            if (!input.problem().isEmpty()) return input.problem();
            if (input.throttle() == null || input.wheelSide() == null
                    || compat.steeringWheelState(level, structureId, input.throttle()) == null) {
                return "这台舵轮在结构上读不到";
            }
            return null;
        }
        if (station.typewriter() == null) {
            return "这辆载具上没有无线红石打字机";
        }
        if (input.key() == TypewriterKeys.UNKNOWN) {
            return "认不出是哪个键（字母、数字，或 空格、上、下、左、右、回车、shift、ctrl）";
        }
        if (bound != null && !bound.contains(input.key())) {
            return "这个键没绑频率，没按" + (bound.isEmpty() ? "（这台无线红石打字机一个键都没绑）"
                    : "（绑了的键：" + TypewriterKeys.names(bound) + "）");
        }
        return null;
    }

    // 一个样本：相对按下/推杆那一刻，世界里挪了多少、绕结构自己的轴转了多少。
    private void sample(long now, boolean held) {
        StructureGeometry.Change change = StructureGeometry.change(pressPose, lastPose);
        samples.add(new VehicleDriver.Sample((int) (now - pressedAt), held, round(change.moved().x, 100),
                round(change.moved().y, 100), round(change.moved().z, 100), round(change.turnDegrees().x, 10),
                round(change.turnDegrees().y, 10), round(change.turnDegrees().z, 10)));
    }

    // 这一条的效果：扣掉之前那 8 刻的漂移，沿结构自己的轴挪了多少、绕它们转了多少。
    private VehicleDriver.Effect effect(long elapsed) {
        StructureGeometry.Change total = StructureGeometry.change(pressPose, lastPose);
        StructureGeometry.Change drift = StructureGeometry.change(neutralPose, pressPose);
        double scale = (double) elapsed / NEUTRAL_TICKS;
        Vec3 moved = total.alongOwnAxes().subtract(drift.alongOwnAxes().scale(scale));
        Vec3 turned = total.turnDegrees().subtract(drift.turnDegrees().scale(scale));
        return new VehicleDriver.Effect(round(moved.x, 100), round(moved.y, 100), round(moved.z, 100),
                round(turned.x, 10), round(turned.y, 10), round(turned.z, 10));
    }

    // 一句话的反应：沿结构自己的轴挪了多少、绕哪根轴转了多少；太小的不提。
    private static String response(VehicleDriver.Effect effect, long elapsed) {
        List<String> parts = new ArrayList<>();
        axis(parts, "沿结构 ", "x", effect.x(), 0.1, " 格");
        axis(parts, "沿结构 ", "y", effect.y(), 0.1, " 格");
        axis(parts, "沿结构 ", "z", effect.z(), 0.1, " 格");
        axis(parts, "绕结构 ", "x 轴", effect.turnX(), 0.5, "°");
        axis(parts, "绕结构 ", "y 轴", effect.turnY(), 0.5, "°");
        axis(parts, "绕结构 ", "z 轴", effect.turnZ(), 0.5, "°");
        String text = parts.isEmpty() ? "看不出动（挪不到 0.1 格、转不到 0.5°）" : String.join("，", parts);
        return text + "（" + elapsed + " 刻内，已扣掉之前的漂移）";
    }

    private static void axis(List<String> parts, String lead, String name, double value, double least, String unit) {
        if (Math.abs(value) < least) return;
        parts.add(lead + (value > 0 ? "+" : "-") + name + " " + Math.abs(round(value, 10)) + unit);
    }

    static double round(double value, int scale) {
        return Math.round(value * scale) / (double) scale;
    }

    private ActionStatus go(Step next, long now) {
        step = next;
        stepStart = now;
        if (next == Step.NEUTRAL) neutralPose = null;
        return ActionStatus.progressed();
    }

    // 停：先松键并把推过的油门拉杆拉回 0 档，接管着就交还；没测到的几条写进经过。
    private ActionStatus stop(ClientLevel level, Problem problem) {
        cockpit.releaseAll(level);
        cockpit.disconnect(level);
        writeReport(problem.message());
        return ActionStatus.failed(problem);
    }

    private ActionStatus finish(String note) {
        writeReport(note);
        return ActionStatus.done();
    }

    private void writeReport(String note) {
        List<String> left = planned.subList(Math.min(index, planned.size()), planned.size()).stream()
                .map(Planned::reportedControl).toList();
        boolean doneAll = note.startsWith("按完") || note.startsWith("试测完成");
        String rest = left.isEmpty() || doneAll ? "" : "；没测到：" + String.join("、", left);
        report = new VehicleDriver.Report(structureId, cockpit.seat(), tried, cockpit.released(), disconnected,
                note + rest, null);
    }

    @Override public VehicleDriver.Report report() {
        return report;
    }

    // 被打断：先松键并把推过的油门拉杆拉回 0 档，这一条回到观察基线重来；回来先核对还接管着或还坐着。
    @Override public void pause() {
        PlayerContext context = services.context().get();
        cockpit.pause(context == null ? null : context.level());
        if (step == Step.NEUTRAL || step == Step.HOLD || step == Step.AFTER) {
            step = Step.PREPARE;
            stepStart = Long.MIN_VALUE;
            neutralPose = null;
        }
    }

    @Override public void close() {
        cockpit.close();
        if (report == null) writeReport("试测被收掉了");
    }

    @Override public Interruptibility interruptibility() {
        if (step == Step.PREPARE) return cockpit.interruptibility();
        // 按着键或推着油门时载具在动，停下前要先松手拉回：这时只让必须立刻处理的事插进来。
        return step == Step.HOLD || step == Step.AFTER ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
    }

    @Override public String describe() {
        return switch (step) {
            case PREPARE -> cockpit.describe();
            case NEUTRAL, HOLD, AFTER -> index < planned.size() ? "试测 " + planned.get(index).reportedControl() : "试测";
            case DISCONNECT -> cockpit.usesTypewriter() ? "交还无线红石打字机" : "复原控制件";
        };
    }
}
