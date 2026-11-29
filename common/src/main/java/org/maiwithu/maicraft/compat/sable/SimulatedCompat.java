// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;

/**
 * Simulated（Create Aeronautics 一套里的载具部件：物理组装器、无线红石打字机、舵轮、油门拉杆）的联动入口。
 * 交给登记表：用物理组装器组装与拆回载具的办法，接管无线红石打字机试按的驾驶办法，读载具的座位、回路与姿态。
 * 组装出来的是 Sable 的子世界，所以这里也读 Sable 的结构（和 Sable 的联动用同一个读端，读写端放在一起）。
 * 每一下都经联动入口包一层。
 */
public final class SimulatedCompat extends CompatModule implements StructureReads {

    public static final String MOD_ID = "simulated";
    /** 在角色周围多远找结构（格）。 */
    static final int NEAR = 64;

    private final SimulatedParts parts;
    private final SableStructures structures;
    private final StructureScans scans;

    public SimulatedCompat(SimulatedParts parts, SableStructures structures) {
        this(parts, structures, new StructureScans());
    }

    /** @param scans 逐格读的记事本，和 Sable 的入口共用一本 */
    public SimulatedCompat(SimulatedParts parts, SableStructures structures, StructureScans scans) {
        super(MOD_ID, "Simulated 载具部件");
        this.parts = Objects.requireNonNull(parts, "parts");
        this.structures = Objects.requireNonNull(structures, "structures");
        this.scans = Objects.requireNonNull(scans, "scans");
    }

    @Override public void contribute(CompatRegistry registry) {
        // 物理组装器拉一次杆组装或拆回：要走过去、拉、确认，进世界时带着玩家行为建。
        registry.vehicleAssembler(this, services -> new PhysicsAssembly(this, services));
        // 坐上驾驶座接管无线红石打字机试按：要坐下、右键接管、逐条按住再松开，同样进世界时建。
        registry.vehicleDriver(this, services -> new TypewriterDriver(this, services));
        // 读载具（machine_inspect 指 s# 时的 vehicle 一节）：座位、无线红石打字机每个键接到谁、种类、姿态与接地。
        registry.vehicleReader(this, services -> new VehicleReading(this, services));
        // 无线红石打字机当一种机器：machine_configure 给它绑键（键 → 两格频率物品），组装前在世界里绑。
        registry.machineType(this, services -> new TypewriterMachine(this, services));
        // 油门拉杆当一种机器：读当前红石输出档位，地上和船上都能用 machine_configure 改 signal（0～15 档）。
        registry.machineType(this, services -> new ThrottleLeverMachine(this, services));
        // 蜂蜜胶当一种只管安装段的机器类型：组装前补胶时身上有蜂蜜胶就先用它，蓝图里也能写蜂蜜胶安装段。
        registry.machineType(this, services -> new HoneyGlueType(this, services));
        // 载具部件资料：只在这一套接上时进资料目录，部件的物品资料页也挂上它，不用玩家行为。
        registry.knowledgeSource(this, new VehiclePartsKnowledge());
    }

    /** 角色附近这个编号的物理结构；不在附近为空。 */
    Optional<SableStructures.Structure> structure(ClientLevel level, Player viewer, String id) {
        return structures(level, viewer, viewer.getBoundingBox().inflate(NEAR)).stream()
                .filter(candidate -> candidate.id().equals(id)).findFirst();
    }

    /** 和一个区域沾边的物理结构；见 {@link SableStructures#near}。 */
    @Override public List<SableStructures.Structure> structures(ClientLevel level, Player viewer, AABB region) {
        return call("读物理结构", () -> structures.near(level, viewer, region));
    }

    /** 结构地块里一格的方块；见 {@link SableStructures#block}。 */
    @Override public BlockState block(ClientLevel level, String id, BlockPos local) {
        return call("读物理结构的方块", () -> structures.block(level, id, local));
    }

    /** 一个结构的逐格读结果；见 {@link StructureScans}。 */
    @Override public StructureGeometry.Scan scan(ClientLevel level, SableStructures.Structure structure) {
        return scans.scan(level.getGameTime(), structure, local -> block(level, structure.id(), local),
                StructureGeometry.WingRules.of(this::liftDirection));
    }

    // 认机翼时问 Sable 这块方块装在物理结构上产不产生升力、升力朝哪；读失败按不产生。
    private Optional<Direction> liftDirection(BlockState state) {
        Optional<Direction> direction = call("认机翼", () -> structures.liftDirection(state));
        return direction == null ? Optional.empty() : direction;
    }

    /** 这个结构下次重读。 */
    void forget(String id) {
        scans.forget(id);
    }

    /** 这片范围附近的胶（蜂蜜胶与强力胶）各框住哪；见 {@link SimulatedParts#glueBoxes}。 */
    List<AABB> glueBoxes(ClientLevel level, AABB area) {
        return call("读胶", () -> parts.glueBoxes(level, area));
    }

    /** 这片范围附近的蜂蜜胶各框住哪；见 {@link SimulatedParts#honeyGlueBoxes}。 */
    List<AABB> honeyGlueBoxes(ClientLevel level, AABB area) {
        return call("读蜂蜜胶", () -> parts.honeyGlueBoxes(level, area));
    }

    /** 用蜂蜜胶框住一片；见 {@link SimulatedParts#honeyGlue}。 */
    void honeyGlue(BlockPos from, BlockPos to) {
        run("用蜂蜜胶框住一片", () -> parts.honeyGlue(from, to));
    }

    /** 拉一次物理组装器的杆；见 {@link SimulatedParts#pullAssembler}。 */
    void pullAssembler(BlockPos at) {
        run("拉物理组装器的杆", () -> parts.pullAssembler(at));
    }

    /** 无线红石打字机绑了频率的键；见 {@link SimulatedParts#typewriterKeys}。 */
    Set<Integer> typewriterKeys(ClientLevel level, String structureId, BlockPos local) {
        return call("读无线红石打字机绑的键", () -> parts.typewriterKeys(level, structureId, local));
    }

    /** 无线红石打字机每个键往哪对频率发、谁收；见 {@link SimulatedParts#typewriterLinks}。 */
    List<SimulatedParts.KeyLink> typewriterLinks(ClientLevel level, String structureId, BlockPos local,
            List<BlockPos> receivers) {
        return call("读无线红石打字机的回路", () -> parts.typewriterLinks(level, structureId, local, receivers));
    }

    /** 无线红石打字机是不是这个玩家在用；见 {@link SimulatedParts#typewriterUsedBy}。 */
    boolean typewriterUsedBy(ClientLevel level, String structureId, BlockPos local, UUID player) {
        return call("读无线红石打字机谁在用", () -> parts.typewriterUsedBy(level, structureId, local, player));
    }

    /** 无线红石打字机的整张键表；见 {@link SimulatedParts#typewriterBindings}。 */
    Map<Integer, List<String>> typewriterBindings(ClientLevel level, String structureId, BlockPos local) {
        return call("读无线红石打字机的键表", () -> parts.typewriterBindings(level, structureId, local));
    }

    /** 存无线红石打字机的整张键表；见 {@link SimulatedParts#typewriterBind}。 */
    void typewriterBind(ClientLevel level, String structureId, BlockPos local, Map<Integer, List<String>> bindings) {
        run("给无线红石打字机绑键", () -> parts.typewriterBind(level, structureId, local, bindings));
    }

    /** 按下或松开无线红石打字机的一个键；见 {@link SimulatedParts#typewriterKey}。 */
    void typewriterKey(BlockPos local, int key, boolean press) {
        run(press ? "按下无线红石打字机的键" : "松开无线红石打字机的键", () -> parts.typewriterKey(local, key, press));
    }

    /** 交还无线红石打字机；见 {@link SimulatedParts#typewriterDisconnect}。 */
    void typewriterDisconnect(ClientLevel level, String structureId, BlockPos local) {
        run("交还无线红石打字机", () -> parts.typewriterDisconnect(level, structureId, local));
    }

    /** 读油门拉杆当前的实际红石输出档位（0～15）；见 {@link SimulatedParts#throttleState}。 */
    Integer throttleState(ClientLevel level, String structureId, BlockPos local) {
        return call("读油门拉杆档位", () -> parts.throttleState(level, structureId, local));
    }

    /** 调油门拉杆的实际红石输出档位（0～15）；见 {@link SimulatedParts#throttleSet}。 */
    void throttleSet(ClientLevel level, String structureId, BlockPos local, int outputSignal) {
        run("调油门拉杆档位", () -> parts.throttleSet(level, structureId, local, outputSignal));
    }

    /** 读红石链路发射端的频率与结构上同频收端；见 {@link SimulatedParts#redstoneLinkReceivers}。 */
    SimulatedParts.LinkMatch redstoneLinkReceivers(ClientLevel level, String structureId, BlockPos transmitter,
            List<BlockPos> receivers) {
        return call("读红石链路同频收端", () -> parts.redstoneLinkReceivers(level, structureId, transmitter, receivers));
    }
}
