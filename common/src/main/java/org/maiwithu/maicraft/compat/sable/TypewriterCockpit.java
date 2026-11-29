// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.InteractionRange;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 驾驶位上的一套，试按与开车共用：
 * 需要用到无线红石打字机时，先腾空手 → 坐驾驶座 → 空手右键接管无线红石打字机并等点亮；
 * 只用油门拉杆或舵轮时直接坐上驾驶座即可，不用腾手也不接管无线红石打字机。
 * 运行期每刻核对无线红石打字机（如使用）还接管着、座位还坐着、本次控制的所有油门拉杆与舵轮都在结构上且在安全交互距离内；
 * 收尾与中断时立即松开所有按着的键、将推过的油门拉杆拉回零档，并将用过的舵轮复位到中立 0° 且释放握持。
 */
final class TypewriterCockpit {

    /** 舵轮写入回调（离线测试与实机共用）。 */
    @FunctionalInterface
    interface WheelSender {
        void send(BlockPos wheel, float targetAngle, boolean shouldStop);
    }

    /** 右键接管后等服务器把无线红石打字机点亮最多几刻。 */
    static final int CONNECT_TICKS = 200;
    /** 坐上座位等确认最多几刻。 */
    static final int SIT_TICKS = 40;

    private enum Step { HAND, SIT, CONNECT, READY }

    private final SimulatedCompat compat;
    private final PlayerServices services;
    private final String structureId;
    private final TypewriterDriver.Station station;
    private final boolean useTypewriter;
    private final Set<BlockPos> activeThrottles;
    private final Set<BlockPos> activeWheels;
    private final Set<Integer> held = new HashSet<>();
    /** 本次推过的油门拉杆及其最后发出的档位，收尾或中断时拉回 0 档。 */
    private final Map<BlockPos, Integer> throttleLevels = new LinkedHashMap<>();
    /** 当前仍处于本次推出状态（未复原）的油门拉杆。 */
    private final Set<BlockPos> pushedThrottles = new LinkedHashSet<>();
    /** 本次动过的舵轮及其最后发出的角度，收尾或中断时复位到 0° 并释放握持。 */
    private final Map<BlockPos, Float> wheelAngles = new LinkedHashMap<>();
    /** 当前仍处于本次握持或偏离中立（未复原）的舵轮。 */
    private final Set<BlockPos> heldWheels = new LinkedHashSet<>();

    private Step step;
    private Action current;
    private boolean connected;
    private boolean disconnectSent;
    private boolean seated;
    private String seat;

    /** 兼容不传舵轮集合的旧构造器。 */
    TypewriterCockpit(SimulatedCompat compat, PlayerServices services, String structureId,
            TypewriterDriver.Station station, boolean useTypewriter, Collection<BlockPos> activeThrottles) {
        this(compat, services, structureId, station, useTypewriter, activeThrottles, List.of());
    }

    TypewriterCockpit(SimulatedCompat compat, PlayerServices services, String structureId,
            TypewriterDriver.Station station, boolean useTypewriter, Collection<BlockPos> activeThrottles,
            Collection<BlockPos> activeWheels) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.structureId = Objects.requireNonNull(structureId, "structureId");
        this.station = Objects.requireNonNull(station, "station");
        this.useTypewriter = useTypewriter && station.typewriter() != null;
        this.activeThrottles = Set.copyOf(activeThrottles);
        this.activeWheels = Set.copyOf(activeWheels);
        this.step = initialStep();
        if (station.seat() == null) {
            this.seat = "坐着够得着" + primaryControlLabel() + "的地方没有座位，站在它旁边";
        } else {
            this.seat = "";
        }
    }

    private String primaryControlLabel() {
        if (useTypewriter) return "无线红石打字机";
        if (!activeWheels.isEmpty() && activeThrottles.isEmpty()) return "舵轮";
        return "控制件";
    }

    // 需要无线红石打字机时先腾空手；仅用油门拉杆时直接坐座位（无座位直接就绪）。
    private Step initialStep() {
        if (useTypewriter) return Step.HAND;
        return station.seat() != null ? Step.SIT : Step.READY;
    }

    /** 本次是否接管了无线红石打字机。 */
    boolean usesTypewriter() {
        return useTypewriter;
    }

    /** 推进准备：准备好了是 done（再调还是 done）；做不下去 failed。 */
    ActionStatus prepare(TickContext tick) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) {
            return ActionStatus.failed(Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，接管不了"));
        }
        if (current != null) {
            ActionStatus status = current.tick(tick);
            if (status instanceof ActionStatus.Running) return status;
            current.close();
            current = null;
            return afterAction(status);
        }
        return switch (step) {
            case HAND -> hand(player);
            case SIT -> sit(player);
            case CONNECT -> connect(level, player);
            case READY -> ActionStatus.done();
        };
    }

    // 子动作结束：坐不上座位改站着开；腾手、接管失败就停。
    private ActionStatus afterAction(ActionStatus status) {
        if (status instanceof ActionStatus.Failed failed) {
            if (step == Step.SIT) {
                seat = "座位坐不上（" + failed.problem().message() + "），站在" + primaryControlLabel() + "旁";
                step = useTypewriter ? Step.CONNECT : Step.READY;
                return ActionStatus.progressed();
            }
            return failed;
        }
        switch (step) {
            case HAND -> step = station.seat() != null ? Step.SIT : Step.CONNECT;
            case SIT -> {
                seat = "坐在驾驶座上";
                seated = true;
                step = useTypewriter ? Step.CONNECT : Step.READY;
            }
            default -> {
                connected = true;
                step = Step.READY;
            }
        }
        return ActionStatus.progressed();
    }

    private ActionStatus hand(LocalPlayer player) {
        if (player.getMainHandItem().isEmpty()) return afterAction(ActionStatus.done());
        Optional<Action> empty = services.toMainhand().emptyMainhand();
        if (empty.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.INVENTORY_FULL, "腾不出空手：快捷栏和背包都没有空格"));
        }
        current = empty.get();
        return ActionStatus.progressed();
    }

    // 坐到驾驶座：已经坐着就不再点。
    private ActionStatus sit(LocalPlayer player) {
        if (player.isPassenger()) {
            seat = "坐在驾驶座上（本来就坐着）";
            seated = true;
            step = useTypewriter ? Step.CONNECT : Step.READY;
            return ActionStatus.progressed();
        }
        current = new StructureBlockUse(compat, structureId, station.seat(),
                context -> context.localPlayer() != null && context.localPlayer().isPassenger()
                        ? InteractionConfirmation.Verdict.APPLIED : InteractionConfirmation.Verdict.PENDING,
                "座位", SIT_TICKS);
        return ActionStatus.progressed();
    }

    // 接管：已经亮着是自己在用就接着用、是别人在用不抢；没亮就空手右键，等服务器把它点亮。
    private ActionStatus connect(ClientLevel level, LocalPlayer player) {
        BlockState state = compat.block(level, structureId, station.typewriter());
        if (state == null || !state.hasProperty(BlockStateProperties.POWERED)) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "无线红石打字机读不到了"));
        }
        if (state.getValue(BlockStateProperties.POWERED)) {
            if (!compat.typewriterUsedBy(level, structureId, station.typewriter(), player.getUUID())) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "无线红石打字机正被别人用着，不抢"));
            }
            connected = true;
            step = Step.READY;
            return ActionStatus.progressed();
        }
        current = new StructureBlockUse(compat, structureId, station.typewriter(),
                context -> lit(context.level()) ? InteractionConfirmation.Verdict.APPLIED
                        : InteractionConfirmation.Verdict.PENDING, "无线红石打字机", CONNECT_TICKS);
        return ActionStatus.progressed();
    }

    /** 这一刻控制件和座位是否还完好；断联、掉座或油门拉杆/舵轮消失/超距时给出明确原因，完好返回 null。 */
    String lost(ClientLevel level, LocalPlayer player, SableStructures.Structure ship) {
        if (useTypewriter && !lit(level)) return "无线红石打字机断开了（开着界面、走远了都会断）";
        if (seated && !player.isPassenger()) return "从座位上掉下来了";
        if (!activeThrottles.isEmpty() || !activeWheels.isEmpty()) {
            double reach = InteractionRange.blockReach(player);
            Vec3 eye = player.getEyePosition();
            for (BlockPos lever : activeThrottles) {
                if (compat.throttleState(level, structureId, lever) == null) {
                    return "油门拉杆不在结构上或读不到了";
                }
                String tooFar = reachProblem("油门拉杆", eye, ship.pose().toWorld(Vec3.atCenterOf(lever)), reach);
                if (tooFar != null) return tooFar;
            }
            for (BlockPos wheel : activeWheels) {
                if (compat.steeringWheelState(level, structureId, wheel) == null) {
                    return "舵轮不在结构上或读不到了";
                }
                String tooFar = reachProblem("舵轮", eye, ship.pose().toWorld(Vec3.atCenterOf(wheel)), reach);
                if (tooFar != null) return tooFar;
            }
        }
        return null;
    }

    private static String reachProblem(String label, Vec3 eye, Vec3 center, double reach) {
        if (ThrottleLeverMachine.withinSafeReach(eye, center, reach)) return null;
        double distance = TypewriterTrial.round(eye.distanceTo(center), 10);
        double limit = TypewriterTrial.round(reach + ThrottleLeverMachine.SERVER_REACH_MARGIN, 10);
        return "离" + label + " " + distance + " 格，超过安全交互距离（" + limit + " 格）";
    }

    /** 让按着的键正好是这些：新要的发按下，不再要的发松开。 */
    void hold(Set<Integer> keys) {
        if (!useTypewriter) return;
        for (Integer key : Set.copyOf(held)) {
            if (!keys.contains(key)) {
                compat.typewriterKey(station.typewriter(), key, false);
                held.remove(key);
            }
        }
        for (Integer key : keys) {
            if (held.add(key)) compat.typewriterKey(station.typewriter(), key, true);
        }
    }

    /** 调单根油门拉杆到目标档位（0～15），记下以便收尾或中断时归零。 */
    void setThrottle(ClientLevel level, BlockPos lever, int signal) {
        if (level == null || lever == null) return;
        setThrottle(lever, signal, (pos, value) -> compat.throttleSet(level, structureId, pos, value));
    }

    /** 批量把这一刻有变化的油门拉杆发出去。 */
    void applyThrottles(ClientLevel level, Map<BlockPos, Integer> updates) {
        if (level == null || updates.isEmpty()) return;
        for (Map.Entry<BlockPos, Integer> entry : updates.entrySet()) {
            setThrottle(level, entry.getKey(), entry.getValue());
        }
    }

    /** 试推单条结束后把该拉杆恢复到原档位，并移出待归零记录，避免后续收尾把它强行拉回 0 档。 */
    void restoreThrottle(ClientLevel level, BlockPos lever, int signal) {
        if (level == null || lever == null) return;
        restoreThrottle(lever, signal, (pos, value) -> compat.throttleSet(level, structureId, pos, value));
    }

    /** 调单台舵轮到目标角度，记下以便收尾或中断时复位到中立 0° 并释放握持。 */
    void setSteeringWheel(ClientLevel level, BlockPos wheel, float targetAngle, boolean shouldStop) {
        if (level == null || wheel == null) return;
        setSteeringWheel(wheel, targetAngle, shouldStop,
                (pos, angle, stop) -> compat.steeringWheelSet(level, structureId, pos, angle, stop));
    }

    /** 批量把这一刻有变化的舵轮角度发出去：归零（|angle| < 1e-3）同步传 shouldStop=true 释放握持，非零保持握持。 */
    void applySteeringWheels(ClientLevel level, Map<BlockPos, Float> updates) {
        if (level == null || updates.isEmpty()) return;
        applySteeringWheels(updates, (pos, angle, stop) -> compat.steeringWheelSet(level, structureId, pos, angle, stop));
    }

    /** 离线测试与实机共用的批量舵轮下发：归零时传 shouldStop=true 释放握持，非零角传 shouldStop=false。 */
    void applySteeringWheels(Map<BlockPos, Float> updates, WheelSender sender) {
        if (updates.isEmpty()) return;
        for (Map.Entry<BlockPos, Float> entry : updates.entrySet()) {
            float angle = entry.getValue();
            boolean shouldStop = Math.abs(angle) < 1e-3f;
            setSteeringWheel(entry.getKey(), shouldStop ? 0f : angle, shouldStop, sender);
        }
    }

    /** 试测单条结束后把该舵轮恢复到原角度并释放握持，移出待归零记录，避免收尾再强行覆盖。 */
    void restoreSteeringWheel(ClientLevel level, BlockPos wheel, float restoreAngle) {
        if (level == null || wheel == null) return;
        restoreSteeringWheel(wheel, restoreAngle,
                (pos, angle, stop) -> compat.steeringWheelSet(level, structureId, pos, angle, stop));
    }

    /** 松开所有无线红石打字机按键，把本次控制过且尚未复原的油门拉杆拉回 0 档，并将用过的舵轮复位到 0° 并松手。 */
    void releaseAll(ClientLevel level) {
        hold(Set.of());
        if (level != null) {
            releaseThrottles((pos, value) -> compat.throttleSet(level, structureId, pos, value));
            releaseSteeringWheels((pos, angle, stop) -> compat.steeringWheelSet(level, structureId, pos, angle, stop));
        } else {
            // 断线或切世界无法发包时，同步清掉本机握持记录，避免跨会话残留引起自驱/他驱误判。
            compat.clearSelfHeldWheels(wheelAngles.keySet());
            compat.clearSelfHeldWheels(heldWheels);
            pushedThrottles.clear();
            wheelAngles.clear();
            heldWheels.clear();
        }
    }

    /** 离线测试与实机共用的舵轮写入跟踪：非零或握持态入队，0° 且松手移出。 */
    void setSteeringWheel(BlockPos wheel, float targetAngle, boolean shouldStop, WheelSender sender) {
        sender.send(wheel, targetAngle, shouldStop);
        wheelAngles.put(wheel, targetAngle);
        if (shouldStop && Math.abs(targetAngle) < 1e-3f) heldWheels.remove(wheel);
        else heldWheels.add(wheel);
    }

    /** 离线测试与实机共用的舵轮复原：发回原角并释放握持后清掉归零跟踪。 */
    void restoreSteeringWheel(BlockPos wheel, float restoreAngle, WheelSender sender) {
        sender.send(wheel, restoreAngle, true);
        wheelAngles.remove(wheel);
        heldWheels.remove(wheel);
    }

    /** 离线测试与实机共用的舵轮复位：把仍处于待复位集合中的舵轮全部拉回 0° 并松手（shouldStop=true）。 */
    void releaseSteeringWheels(WheelSender sender) {
        for (BlockPos wheel : Set.copyOf(wheelAngles.keySet())) {
            float lastAngle = wheelAngles.getOrDefault(wheel, 0f);
            if (Math.abs(lastAngle) >= 1e-3f || heldWheels.contains(wheel)) {
                sender.send(wheel, 0f, true);
                wheelAngles.put(wheel, 0f);
            }
        }
        heldWheels.clear();
    }

    /** 离线测试与实机共用的拉杆写入跟踪：非零入队、归零移出。 */
    void setThrottle(BlockPos lever, int signal, BiConsumer<BlockPos, Integer> sender) {
        int clamped = Math.max(ThrottleLeverMachine.MIN_SIGNAL, Math.min(ThrottleLeverMachine.MAX_SIGNAL, signal));
        sender.accept(lever, clamped);
        throttleLevels.put(lever, clamped);
        if (clamped == 0) pushedThrottles.remove(lever);
        else pushedThrottles.add(lever);
    }

    /** 离线测试与实机共用的拉杆复原：发回原档后清掉归零跟踪，后续 releaseAll 不再覆写它。 */
    void restoreThrottle(BlockPos lever, int signal, BiConsumer<BlockPos, Integer> sender) {
        int clamped = Math.max(ThrottleLeverMachine.MIN_SIGNAL, Math.min(ThrottleLeverMachine.MAX_SIGNAL, signal));
        sender.accept(lever, clamped);
        throttleLevels.remove(lever);
        pushedThrottles.remove(lever);
    }

    /** 离线测试与实机共用的油门归零：把仍处于待归零集合中的非零拉杆全部拉回 0 档。 */
    void releaseThrottles(BiConsumer<BlockPos, Integer> sender) {
        for (BlockPos lever : Set.copyOf(throttleLevels.keySet())) {
            if (throttleLevels.getOrDefault(lever, 0) != 0 || pushedThrottles.contains(lever)) {
                sender.accept(lever, 0);
                throttleLevels.put(lever, 0);
            }
        }
        pushedThrottles.clear();
    }

    /** 本次按下的键都松开了，推过的油门拉杆与动过的舵轮也都已复原或归零释放。 */
    boolean released() {
        return held.isEmpty() && pushedThrottles.isEmpty() && heldWheels.isEmpty();
    }

    /** 绑了频率的键；不用无线红石打字机或读不到为 null。 */
    Set<Integer> bound(ClientLevel level) {
        if (!useTypewriter) return null;
        return compat.typewriterKeys(level, structureId, station.typewriter());
    }

    /** 交还：不用无线红石打字机时直接收尾；用了就只发一次断开，之后它熄了才算交还。 */
    void disconnect(ClientLevel level) {
        releaseAll(level);
        if (!useTypewriter) {
            disconnectSent = true;
            return;
        }
        if (!connected || disconnectSent || level == null) return;
        compat.typewriterDisconnect(level, structureId, station.typewriter());
        disconnectSent = true;
    }

    /** 无线红石打字机这一刻亮着（不用无线红石打字机时恒为 false）。 */
    boolean lit(ClientLevel level) {
        if (!useTypewriter || level == null) return false;
        BlockState state = compat.block(level, structureId, station.typewriter());
        return state != null && state.hasProperty(BlockStateProperties.POWERED)
                && state.getValue(BlockStateProperties.POWERED);
    }

    boolean connected() {
        return connected;
    }

    String seat() {
        return seat;
    }

    /** 被打断：子动作停手、松开所有键并把油门拉杆拉回 0 档；回来先重新核对还接管着或还坐着。 */
    void pause(ClientLevel level) {
        if (current != null) current.pause();
        releaseAll(level);
        if (step == Step.READY) {
            step = useTypewriter ? Step.CONNECT : (station.seat() != null ? Step.SIT : Step.READY);
        }
    }

    /** 收尾：松开所有键、油门拉杆拉回 0 档，接管着就交还。 */
    void close() {
        if (current != null) {
            current.close();
            current = null;
        }
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        releaseAll(level);
        disconnect(level);
    }

    Interruptibility interruptibility() {
        return current != null ? current.interruptibility() : Interruptibility.WORKING;
    }

    String describe() {
        return switch (step) {
            case HAND -> "腾出空手";
            case SIT -> "坐到驾驶座";
            case CONNECT -> "接管无线红石打字机";
            case READY -> "坐在驾驶位上";
        };
    }
}
