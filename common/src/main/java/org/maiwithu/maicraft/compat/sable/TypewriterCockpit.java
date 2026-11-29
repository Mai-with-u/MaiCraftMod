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
 * 需要用到无线红石打字机或讲台遥控器时，先腾空手 → 坐驾驶座（无近距座位时站旁）→ 非潜行右键接管并等待服务端确认；
 * 需要用到随身手持遥控器时，按绑定本船频率的最佳单把精准切到主手（已在 Create 生效手位则不动，绝不拿错无关遥控器）；
 * 只用油门拉杆或舵轮时直接坐上驾驶座即可，不用腾手也不接管无线红石打字机。
 * 运行期每刻核对无线红石打字机、讲台遥控器（眼距与占用）、手持遥控器生效手位、座位以及本次控制的所有油门拉杆与舵轮完好；
 * 按住讲台或手持遥控器期间每 5 刻重发全量在按按钮保活，收尾与中断时全松键、归零油门与舵轮并安全交还讲台与无线红石打字机。
 */
final class TypewriterCockpit {

    /** 舵轮写入回调（离线测试与实机共用）。 */
    @FunctionalInterface
    interface WheelSender {
        void send(BlockPos wheel, float targetAngle, boolean shouldStop);
    }

    /** 讲台遥控器按键发包回调（离线测试与实机共用）。 */
    @FunctionalInterface
    interface LecternSender {
        void send(BlockPos lectern, Collection<Integer> buttons, boolean press);
    }

    /** 手持遥控器按键发包回调（离线测试与实机共用）。 */
    @FunctionalInterface
    interface RemoteSender {
        void send(Collection<Integer> buttons, boolean press);
    }

    /** 右键接管后等服务器把无线红石打字机或讲台遥控器同步确认最多几刻。 */
    static final int CONNECT_TICKS = 200;
    /** 坐上座位等确认最多几刻。 */
    static final int SIT_TICKS = 40;

    private enum Step { HAND, SIT, CONNECT, CONNECT_LECTERN, HAND_REMOTE, READY }

    private final SimulatedCompat compat;
    private final PlayerServices services;
    private final String structureId;
    private final TypewriterDriver.Station station;
    private final boolean useTypewriter;
    private final BlockPos activeLectern;
    private final boolean useRemote;
    private final Set<String> extraFrequencies;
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
    /** 讲台遥控器当前按住的按钮与上次保活时间戳（每 5 刻重发 press=true）。 */
    private final Map<BlockPos, Set<Integer>> heldLecternButtons = new LinkedHashMap<>();
    private final Map<BlockPos, Long> lecternKeepaliveAt = new LinkedHashMap<>();
    /** 手持遥控器当前按住的按钮与上次保活时间戳（每 5 刻重发 press=true）。 */
    private final Set<Integer> heldRemoteButtons = new LinkedHashSet<>();
    private long remoteKeepaliveAt = Long.MIN_VALUE;

    private Step step;
    private Action current;
    private boolean connected;
    private boolean disconnectSent;
    private boolean lecternConnected;
    private boolean lecternDisconnectSent;
    private boolean seated;
    private String seat;

    /** 兼容不传舵轮、讲台与手持遥控器的旧构造器。 */
    TypewriterCockpit(SimulatedCompat compat, PlayerServices services, String structureId,
            TypewriterDriver.Station station, boolean useTypewriter, Collection<BlockPos> activeThrottles) {
        this(compat, services, structureId, station, useTypewriter, activeThrottles, List.of(), null, false);
    }

    /** 兼容不传讲台与手持遥控器的旧构造器。 */
    TypewriterCockpit(SimulatedCompat compat, PlayerServices services, String structureId,
            TypewriterDriver.Station station, boolean useTypewriter, Collection<BlockPos> activeThrottles,
            Collection<BlockPos> activeWheels) {
        this(compat, services, structureId, station, useTypewriter, activeThrottles, activeWheels, null, false);
    }

    /** 兼容不传飞控代理频道频率的旧构造器。 */
    TypewriterCockpit(SimulatedCompat compat, PlayerServices services, String structureId,
            TypewriterDriver.Station station, boolean useTypewriter, Collection<BlockPos> activeThrottles,
            Collection<BlockPos> activeWheels, BlockPos activeLectern, boolean useRemote) {
        this(compat, services, structureId, station, useTypewriter, activeThrottles, activeWheels, activeLectern,
                useRemote, Set.of());
    }

    TypewriterCockpit(SimulatedCompat compat, PlayerServices services, String structureId,
            TypewriterDriver.Station station, boolean useTypewriter, Collection<BlockPos> activeThrottles,
            Collection<BlockPos> activeWheels, BlockPos activeLectern, boolean useRemote,
            Set<String> extraFrequencies) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.structureId = Objects.requireNonNull(structureId, "structureId");
        this.station = Objects.requireNonNull(station, "station");
        this.useTypewriter = useTypewriter && station.typewriter() != null;
        this.activeLectern = activeLectern == null ? null : activeLectern.immutable();
        this.useRemote = useRemote;
        this.extraFrequencies = extraFrequencies == null ? Set.of() : Set.copyOf(extraFrequencies);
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
        if (activeLectern != null) return "讲台遥控器";
        if (useTypewriter) return "无线红石打字机";
        if (useRemote && activeWheels.isEmpty() && activeThrottles.isEmpty()) return "遥控器";
        if (!activeWheels.isEmpty() && activeThrottles.isEmpty()) return "舵轮";
        return "控制件";
    }

    // 需要无线红石打字机或讲台遥控器时先腾空手（防止拿道具右键触发物品自身交互）；否则直接坐座位或切手持遥控器。
    private Step initialStep() {
        if (useTypewriter || activeLectern != null) return Step.HAND;
        if (station.seat() != null) return Step.SIT;
        return useRemote ? Step.HAND_REMOTE : Step.READY;
    }

    /** 本次是否接管了无线红石打字机。 */
    boolean usesTypewriter() {
        return useTypewriter;
    }

    /** 本次是否接管了讲台遥控器。 */
    boolean usesLectern() {
        return activeLectern != null;
    }

    /** 本次接管的讲台遥控器地块坐标；未用讲台为 null。 */
    BlockPos activeLectern() {
        return activeLectern;
    }

    /** 本次是否使用手持遥控器。 */
    boolean usesRemote() {
        return useRemote;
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
            case CONNECT_LECTERN -> connectLectern(tick, level, player);
            case HAND_REMOTE -> handRemote(level, player);
            case READY -> ActionStatus.done();
        };
    }

    // 子动作结束：坐不上座位改站着开；腾手、接管失败就停。
    private ActionStatus afterAction(ActionStatus status) {
        if (status instanceof ActionStatus.Failed failed) {
            if (step == Step.SIT) {
                seat = "座位坐不上（" + failed.problem().message() + "），站在" + primaryControlLabel() + "旁";
                step = nextAfterSit();
                return ActionStatus.progressed();
            }
            return failed;
        }
        switch (step) {
            case HAND -> step = station.seat() != null ? Step.SIT : nextAfterSit();
            case SIT -> {
                seat = "坐在驾驶座上";
                seated = true;
                step = nextAfterSit();
            }
            case CONNECT -> {
                connected = true;
                step = nextAfterTypewriter();
            }
            case CONNECT_LECTERN -> {
                lecternConnected = true;
                step = useRemote ? Step.HAND_REMOTE : Step.READY;
            }
            default -> step = Step.READY;
        }
        return ActionStatus.progressed();
    }

    private Step nextAfterSit() {
        if (useTypewriter) return Step.CONNECT;
        return nextAfterTypewriter();
    }

    private Step nextAfterTypewriter() {
        if (activeLectern != null) return Step.CONNECT_LECTERN;
        return useRemote ? Step.HAND_REMOTE : Step.READY;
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
            step = nextAfterSit();
            return ActionStatus.progressed();
        }
        current = new StructureBlockUse(compat, structureId, station.seat(),
                context -> context.localPlayer() != null && context.localPlayer().isPassenger()
                        ? InteractionConfirmation.Verdict.APPLIED : InteractionConfirmation.Verdict.PENDING,
                "座位", SIT_TICKS);
        return ActionStatus.progressed();
    }

    // 接管无线红石打字机：已经亮着是自己在用就接着用、是别人在用不抢；没亮就空手右键，等服务器把它点亮。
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
            step = nextAfterTypewriter();
            return ActionStatus.progressed();
        }
        current = new StructureBlockUse(compat, structureId, station.typewriter(),
                context -> lit(context.level()) ? InteractionConfirmation.Verdict.APPLIED
                        : InteractionConfirmation.Verdict.PENDING, "无线红石打字机", CONNECT_TICKS);
        return ActionStatus.progressed();
    }

    // 接管讲台遥控器：必须非潜行右键（潜行右键会拆下讲台上的遥控器！），且眼位必须在服务端有效距离内。
    private ActionStatus connectLectern(TickContext tick, ClientLevel level, LocalPlayer player) {
        if (compat.lecternUsedBy(level, structureId, activeLectern, player)) {
            lecternConnected = true;
            step = useRemote ? Step.HAND_REMOTE : Step.READY;
            return ActionStatus.progressed();
        }
        if (compat.lecternHasUser(level, structureId, activeLectern)) {
            return ActionStatus.failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "讲台遥控器正被别人用着，不抢"));
        }
        Optional<SableStructures.Structure> ship = compat.structure(level, player, structureId);
        if (ship.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "结构不见了，讲台遥控器接管不了"));
        }
        Vec3 lecternWorld = ship.get().pose().toWorld(Vec3.atCenterOf(activeLectern));
        double reach = InteractionRange.blockReach(player);
        if (!ControllerControls.withinLecternRange(player.getEyePosition(), lecternWorld, reach)) {
            double dist = TypewriterTrial.round(player.getEyePosition().distanceTo(lecternWorld), 10);
            double limit = TypewriterTrial.round(ControllerControls.lecternLimit(reach), 10);
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE,
                    "离讲台遥控器 " + dist + " 格，超过有效距离（" + limit + " 格，需靠近或坐进近距驾驶座）"));
        }
        // 严禁潜行点击讲台：若此刻角色仍处潜行态，先停步松开潜行等下一刻再右键，防止误把遥控器拆下来。
        if (player.isShiftKeyDown()) {
            if (tick.player().input() != null) tick.player().input().halt(player);
            return ActionStatus.running();
        }
        current = new StructureBlockUse(compat, structureId, activeLectern,
                context -> context.localPlayer() != null
                        && compat.lecternUsedBy(context.level(), structureId, activeLectern, context.localPlayer())
                        ? InteractionConfirmation.Verdict.APPLIED : InteractionConfirmation.Verdict.PENDING,
                "讲台遥控器", CONNECT_TICKS);
        return ActionStatus.progressed();
    }

    // 切绑定本船频率的最佳单把遥控器到主手：已在机械动力生效手位（主手优先于副手）不动，否则精准切该槽位，绝不拿错无关遥控器。
    private ActionStatus handRemote(ClientLevel level, LocalPlayer player) {
        Optional<SimulatedParts.RemoteMatch> match = compat.matchingRemote(level, structureId, player,
                station.receivers(), extraFrequencies);
        if (match.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM,
                    "身上没有绑定本船频率的遥控器（create:linked_controller）",
                    "先 obtain 一个并绑好本船频率，再继续驾驶"));
        }
        if (match.get().activeInHand()) {
            step = Step.READY;
            return ActionStatus.progressed();
        }
        Optional<Action> move = services.toMainhand().moveSlotToMainhand(match.get().slot(), "把绑定本船的遥控器换到主手");
        if (move.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK,
                    "没能把绑定本船的遥控器（槽位 " + match.get().slot() + "）换到主手",
                    "腾出快捷栏空格后重试"));
        }
        current = move.get();
        return ActionStatus.progressed();
    }

    /** 这一刻控制件和座位是否还完好；断联、掉座、讲台超距/断开、遥控器失活或油门拉杆/舵轮消失/超距时给出明确原因。 */
    String lost(ClientLevel level, LocalPlayer player, SableStructures.Structure ship) {
        if (useTypewriter && !lit(level)) return "无线红石打字机断开了（开着界面、走远了都会断）";
        if (seated && !player.isPassenger()) return "从座位上掉下来了";
        if (useRemote) {
            Optional<SimulatedParts.RemoteMatch> match = compat.matchingRemote(level, structureId, player,
                    station.receivers(), extraFrequencies);
            if (match.isEmpty() || !match.get().activeInHand()) {
                return "驾驶期间绑定本船的遥控器不在生效手位了";
            }
        }
        double reach = InteractionRange.blockReach(player);
        Vec3 eye = player.getEyePosition();
        if (activeLectern != null) {
            if (!compat.lecternUsedBy(level, structureId, activeLectern, player)) {
                return "讲台遥控器断开了（开着界面、按了 Esc 或走远了都会断）";
            }
            Vec3 lecternWorld = ship.pose().toWorld(Vec3.atCenterOf(activeLectern));
            if (!ControllerControls.withinLecternRange(eye, lecternWorld, reach)) {
                double dist = TypewriterTrial.round(eye.distanceTo(lecternWorld), 10);
                double limit = TypewriterTrial.round(ControllerControls.lecternLimit(reach), 10);
                return "离讲台遥控器 " + dist + " 格，超过有效距离（" + limit + " 格）";
            }
        }
        if (!activeThrottles.isEmpty() || !activeWheels.isEmpty()) {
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

    /** 同步讲台与手持遥控器的按住状态，按住期间每 5 刻重发 press=true 保活。 */
    void applyControllers(long now, ControllerOutputs.Frame wanted) {
        applyControllers(now, wanted, compat::lecternKey, compat::remoteKey);
    }

    /** 离线测试与实机共用的讲台/手持遥控器差分下发与 5 刻保活。 */
    void applyControllers(long now, ControllerOutputs.Frame wanted, LecternSender lecternSender, RemoteSender remoteSender) {
        Set<BlockPos> allLecterns = new LinkedHashSet<>(heldLecternButtons.keySet());
        allLecterns.addAll(wanted.lecterns().keySet());
        for (BlockPos lectern : allLecterns) {
            Set<Integer> currentHeld = heldLecternButtons.computeIfAbsent(lectern, ignored -> new LinkedHashSet<>());
            Set<Integer> target = wanted.lecterns().getOrDefault(lectern, Set.of());
            List<Integer> released = currentHeld.stream().filter(b -> !target.contains(b)).toList();
            if (!released.isEmpty()) {
                lecternSender.send(lectern, released, false);
                currentHeld.removeAll(released);
            }
            List<Integer> added = target.stream().filter(b -> !currentHeld.contains(b)).toList();
            if (!added.isEmpty()) {
                // 先并入再发全量在按按钮：press=true 在服务端幂等刷新全部按钮的 30 刻超时，防止 4 刻交替按键饿死持续按键。
                currentHeld.addAll(added);
                lecternSender.send(lectern, List.copyOf(currentHeld), true);
                lecternKeepaliveAt.put(lectern, now);
            }
            if (currentHeld.isEmpty()) {
                heldLecternButtons.remove(lectern);
                lecternKeepaliveAt.remove(lectern);
            } else {
                long lastSent = lecternKeepaliveAt.getOrDefault(lectern, Long.MIN_VALUE);
                if (lastSent == Long.MIN_VALUE || now - lastSent >= ControllerControls.KEEPALIVE_TICKS) {
                    lecternSender.send(lectern, List.copyOf(currentHeld), true);
                    lecternKeepaliveAt.put(lectern, now);
                }
            }
        }
        Set<Integer> targetRemote = wanted.remote();
        List<Integer> releasedRemote = heldRemoteButtons.stream().filter(b -> !targetRemote.contains(b)).toList();
        if (!releasedRemote.isEmpty()) {
            remoteSender.send(releasedRemote, false);
            heldRemoteButtons.removeAll(releasedRemote);
        }
        List<Integer> addedRemote = targetRemote.stream().filter(b -> !heldRemoteButtons.contains(b)).toList();
        if (!addedRemote.isEmpty()) {
            heldRemoteButtons.addAll(addedRemote);
            remoteSender.send(List.copyOf(heldRemoteButtons), true);
            remoteKeepaliveAt = now;
        }
        if (heldRemoteButtons.isEmpty()) {
            remoteKeepaliveAt = Long.MIN_VALUE;
        } else if (remoteKeepaliveAt == Long.MIN_VALUE || now - remoteKeepaliveAt >= ControllerControls.KEEPALIVE_TICKS) {
            remoteSender.send(List.copyOf(heldRemoteButtons), true);
            remoteKeepaliveAt = now;
        }
    }

    /** 保持当前已按下的讲台/手持遥控器键每 5 刻重发保活（供试测按住阶段使用）。 */
    void keepaliveControllers(long now) {
        keepaliveControllers(now, compat::lecternKey, compat::remoteKey);
    }

    /** 离线测试与实机共用的讲台/手持遥控器保活续发。 */
    void keepaliveControllers(long now, LecternSender lecternSender, RemoteSender remoteSender) {
        for (Map.Entry<BlockPos, Set<Integer>> entry : heldLecternButtons.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            long lastSent = lecternKeepaliveAt.getOrDefault(entry.getKey(), Long.MIN_VALUE);
            if (lastSent == Long.MIN_VALUE || now - lastSent >= ControllerControls.KEEPALIVE_TICKS) {
                lecternSender.send(entry.getKey(), List.copyOf(entry.getValue()), true);
                lecternKeepaliveAt.put(entry.getKey(), now);
            }
        }
        if (!heldRemoteButtons.isEmpty()
                && (remoteKeepaliveAt == Long.MIN_VALUE || now - remoteKeepaliveAt >= ControllerControls.KEEPALIVE_TICKS)) {
            remoteSender.send(List.copyOf(heldRemoteButtons), true);
            remoteKeepaliveAt = now;
        }
    }

    /** 离线测试与实机共用的讲台与手持遥控器全松开兜底。 */
    void releaseControllers(LecternSender lecternSender, RemoteSender remoteSender) {
        for (Map.Entry<BlockPos, Set<Integer>> entry : Map.copyOf(heldLecternButtons).entrySet()) {
            if (!entry.getValue().isEmpty()) lecternSender.send(entry.getKey(), List.copyOf(entry.getValue()), false);
        }
        heldLecternButtons.clear();
        lecternKeepaliveAt.clear();
        if (!heldRemoteButtons.isEmpty()) {
            remoteSender.send(List.copyOf(heldRemoteButtons), false);
            heldRemoteButtons.clear();
        }
        remoteKeepaliveAt = Long.MIN_VALUE;
    }

    /** 松开所有无线红石打字机、讲台与手持遥控器按键，拉回油门拉杆 0 档，并将用过的舵轮复位到 0° 并松手。 */
    void releaseAll(ClientLevel level) {
        hold(Set.of());
        releaseControllers(compat::lecternKey, compat::remoteKey);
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

    /** 本次按下的键（无线红石打字机、讲台、遥控器）都松开了，推过的油门拉杆与动过的舵轮也都已复原或归零释放。 */
    boolean released() {
        return held.isEmpty() && pushedThrottles.isEmpty() && heldWheels.isEmpty()
                && heldLecternButtons.isEmpty() && heldRemoteButtons.isEmpty();
    }

    /** 绑了频率的键；不用无线红石打字机或读不到为 null。 */
    Set<Integer> bound(ClientLevel level) {
        if (!useTypewriter) return null;
        return compat.typewriterKeys(level, structureId, station.typewriter());
    }

    /** 讲台此刻是否仍由本机占用（用于交还确认）。 */
    boolean lecternActive(ClientLevel level, LocalPlayer player) {
        return activeLectern != null && level != null && player != null
                && compat.lecternUsedBy(level, structureId, activeLectern, player);
    }

    /** 交还：先全松开与归零，用了无线红石打字机或讲台遥控器则各自只发一次断开（讲台不门控连接标志，防等待确认中途取消漏停）。 */
    void disconnect(ClientLevel level) {
        releaseAll(level);
        if (useTypewriter && connected && !disconnectSent && level != null) {
            compat.typewriterDisconnect(level, structureId, station.typewriter());
            disconnectSent = true;
        }
        if (activeLectern != null && !lecternDisconnectSent) {
            PlayerContext context = services.context().get();
            LocalPlayer player = context == null ? null : context.localPlayer();
            compat.lecternStop(level, structureId, activeLectern, player);
            lecternDisconnectSent = true;
        }
    }

    /** 切换控制方案（如飞行稳定器回退普通按键）时松开全部输入，仅断开新方案不再使用的无线红石打字机或旧讲台。 */
    void disconnectUnused(ClientLevel level, boolean keepTypewriter, BlockPos keepLectern) {
        releaseAll(level);
        if (useTypewriter && !keepTypewriter && connected && !disconnectSent && level != null) {
            compat.typewriterDisconnect(level, structureId, station.typewriter());
            disconnectSent = true;
        }
        if (activeLectern != null && !activeLectern.equals(keepLectern) && !lecternDisconnectSent) {
            PlayerContext context = services.context().get();
            LocalPlayer player = context == null ? null : context.localPlayer();
            compat.lecternStop(level, structureId, activeLectern, player);
            lecternDisconnectSent = true;
        }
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

    /** 被打断：子动作停手、松开所有控制件并复位油门与舵轮；回来先重新核对还接管着或手持着。 */
    void pause(ClientLevel level) {
        if (current != null) current.pause();
        releaseAll(level);
        if (step == Step.READY) {
            if (useTypewriter) step = Step.CONNECT;
            else if (activeLectern != null) step = Step.CONNECT_LECTERN;
            else if (useRemote) step = Step.HAND_REMOTE;
            else if (station.seat() != null) step = Step.SIT;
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
            case CONNECT_LECTERN -> "接管讲台遥控器";
            case HAND_REMOTE -> "拿出遥控器";
            case READY -> "坐在驾驶位上";
        };
    }
}
