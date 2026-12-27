// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.Installation;
import org.maiwithu.maicraft.ability.machine.spi.MachineCopy;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineInstallations;
import org.maiwithu.maicraft.ability.machine.spi.MachineSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkLoad;
import org.maiwithu.maicraft.ability.machine.spi.RunRequest;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 机械动力的一种机器：按目录里的那一行认方块、给进出口、读运行状态，
 * 置物台与以置物台为加工处的机器（压机、机械手、鼓风机）能投料、取货，传送带与链条输送机会装自己的安装段；
 * 石磨的产物读它肚子里的产物格，锯与粉碎轮的产物掉在地上，给出落在哪一块。
 *
 * <p>读数都在当刻的客户端世界里读；角色不在世界里时状态如实说读不到。
 * 投料、取货、安装返回的动作和自带能力一样：走过去、换手、对准那一面右键、等游戏确认。
 */
final class CreateMachineType implements MachineType, MachineFeeding, MachineSettings, MachineInstallations {

    private final CreateMachineCatalog.Kind kind;
    private final CreateCompat compat;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪些方块；认方块与取世界由它回答。 */
    private final MachineKind machineKind;
    private final StationHandling stations;
    private final Optional<CreateInstallation> installation;
    private final ValueChanges values;

    /** 按方块注册 ID 名单认领的目录机器。 */
    CreateMachineType(CreateMachineCatalog.Kind kind, CreateCompat compat, PlayerServices services,
            List<String> blockIds, StationHandling stations, Optional<CreateInstallation> installation) {
        this(kind, compat, services,
                new MachineKind(kind.id(), kind.name(), CreateMachineCatalog.MOD_ID, kind.role(), blockIds, services),
                stations, installation);
    }

    /**
     * @param covers       这一格算不算这种机器：兜底的"其他动力方块"按是不是动力方块认，不写方块名单
     * @param installation 这种机器会装的安装段（传送带、链条）；不装为空
     */
    CreateMachineType(CreateMachineCatalog.Kind kind, CreateCompat compat, PlayerServices services,
            Predicate<BlockState> covers, StationHandling stations, Optional<CreateInstallation> installation) {
        this(kind, compat, services,
                new MachineKind(kind.id(), kind.name(), CreateMachineCatalog.MOD_ID, kind.role(), covers, services),
                stations, installation);
    }

    private CreateMachineType(CreateMachineCatalog.Kind kind, CreateCompat compat, PlayerServices services,
            MachineKind machineKind, StationHandling stations, Optional<CreateInstallation> installation) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = Objects.requireNonNull(machineKind, "machineKind");
        this.stations = Objects.requireNonNull(stations, "stations");
        this.installation = Objects.requireNonNull(installation, "installation");
        this.values = new ValueChanges(compat, services);
    }

    @Override public String id() { return machineKind.id(); }

    @Override public String name() { return machineKind.name(); }

    @Override public String modId() { return machineKind.modId(); }

    @Override public MachineRole role() { return machineKind.role(); }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        Level level = machineKind.level();
        // 哪几面伸着轴要问方块自己；不在世界里（审阅一份没落地的蓝图时）只给加工处，不猜轴向。
        return ProcessingSpots.of(kind.work(), state, at,
                level == null || !compat.kinetic(state) ? Set.of() : compat.shaftFaces(level, at, state),
                compat.generator(state));
    }

    // 工作盆可能同时装几种流体，只比较这次桶里那一种，搅拌时其他流体的变化不算收下了桶。
    @Override public long visibleFluid(BlockPos at, String fluidId) {
        Level level = machineKind.level();
        if (kind.work() != CreateMachineCatalog.Work.BASIN || level == null || !level.isLoaded(at)) return -1;
        return compat.fluids(level, at).stream().filter(r -> fluidId.equals(r.fluidId()))
                .mapToLong(CreateStations.FluidReading::amount).sum();
    }

    @Override public MachineState state(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return MachineState.unknown("角色现在不在世界里，读不到机器");
        if (!level.isLoaded(at)) return MachineState.unknown("这一格没加载，读不到机器");
        BlockState here = level.getBlockState(at);
        List<MachineState.Shown> shown = CreateReadings.shown(stations.shownAt(kind.work(), level, here, at));
        if (kind.work() == CreateMachineCatalog.Work.STOCK_TICKER) {
            return stations.stockState(level, at);
        }
        if (kind.work() == CreateMachineCatalog.Work.SCHEMATIC) {
            // 蓝图加农炮、蓝图桌：读它们自己的状态（在放、放了几格、缺什么；在传、传了多少）。
            return CreateReadouts.schematic(CreateReadings.still(shown, ""), compat.cannon(level, at), compat.uploading(level, at));
        }
        if (!compat.kinetic(here)) {
            return withReadouts(CreateReadings.still(shown, ""), level, at);
        }
        MachineState kinetic = CreateReadings.kinetic(compat.kineticReading(level, at), compat.minimumSpeed(here), shown);
        // 机械手：手里拿着什么、什么模式并进读数，配方要它手里拿着东西时看这一项。
        MachineState state = kind.work() == CreateMachineCatalog.Work.DEPLOYER
                ? DeployerSettings.withReading(kinetic, compat.deployer(level, at)) : kinetic;
        // 传送带：读数里写它往哪边送，带子转向对不对、东西会不会从头上飞出去，看这一项。
        if (kind.work() == CreateMachineCatalog.Work.BELT && here.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            state = CreateReadings.withBeltHeading(state, here.getValue(BlockStateProperties.HORIZONTAL_FACING));
        }
        return withReadouts(state, level, at);
    }

    // 看得见的附加读数：装着的流体、显示面上的字、无线红石的频率与收发、装置在不在动。
    private MachineState withReadouts(MachineState state, Level level, BlockPos at) {
        return CreateReadouts.with(state, compat.fluids(level, at), compat.shownText(level, at), compat.link(level, at),
                compat.moving(level, at));
    }

    // 应力：每转吃多少、给多少都读 Create 的应力表；两样都是 0 的（置物台、漏斗）不算在应力网上。
    @Override public Optional<NetworkLoad> load(BlockState state) {
        if (!compat.kinetic(state)) return Optional.empty();
        double impact = compat.stressImpact(state.getBlock());
        double capacity = compat.stressCapacity(state.getBlock());
        if (impact <= 0 && capacity <= 0) return Optional.empty();
        return Optional.of(new NetworkLoad(KineticNetworkReader.KIND.id(), impact, capacity, "每转应力"));
    }

    @Override public Optional<String> installationProblem(Installation wanted) {
        if (installation.isEmpty() || !installation.get().kind().equals(wanted.kind())) {
            return Optional.of(kind.name() + "不装 " + wanted.kind() + " 这种安装段");
        }
        return installation.get().problem(wanted);
    }

    @Override public Optional<Action> install(Installation wanted, Permissions permissions) {
        if (installation.isEmpty() || !installation.get().kind().equals(wanted.kind())) return Optional.empty();
        return Optional.of(installation.get().install(wanted, permissions));
    }

    // 在物理结构上装：只有发一包就成的那种（强力胶）给动作，走过去用结构上的靠近。
    @Override public Optional<Action> installOnStructure(Installation wanted, Permissions permissions,
            BringsPlayerClose reach) {
        if (installation.isEmpty() || !installation.get().kind().equals(wanted.kind())) return Optional.empty();
        return installation.get().installOnStructure(wanted, permissions, reach);
    }

    @Override public boolean installed(Installation wanted) {
        Level level = machineKind.level();
        return level != null && installation.isPresent() && installation.get().kind().equals(wanted.kind())
                && installation.get().installed(level, wanted);
    }

    // 要一起动的一片还缺哪几框胶：会粘强力胶的装置类机器都答得上，答法是同一份；不会粘的给空。
    @Override public Optional<List<Installation>> stickTogether(Set<BlockPos> cells) {
        Level level = machineKind.level();
        if (level == null || installation.isEmpty()) return Optional.empty();
        return installation.get().stickTogether(level, cells);
    }

    @Override public Optional<List<BlockPos>> placedBy(Installation wanted) {
        if (installation.isEmpty() || !installation.get().kind().equals(wanted.kind())) return Optional.empty();
        return Optional.of(installation.get().placedCells(wanted));
    }

    // 读现场：会装安装段的机器（传送带、链条输送机、机械臂）按安装段的写法抄，其余照抄方块；不在世界里读不到就照抄。
    @Override public Optional<MachineCopy> copy(Map<BlockPos, BlockState> cells) {
        Level level = machineKind.level();
        if (level == null || installation.isEmpty()) return Optional.empty();
        return installation.get().copy(level, cells);
    }

    // 能改的设置：方块上的设置框（过滤格、件数、数值、选项），机械手再加手里拿什么与模式。
    @Override public List<MachineSetting> settings(BlockPos at) {
        Level level = machineKind.level();
        if (level == null || !level.isLoaded(at)) return List.of();
        List<MachineSetting> settings = new ArrayList<>(CreateValueSettings.of(compat.valueBoxes(level, at)));
        if (kind.work() == CreateMachineCatalog.Work.DEPLOYER) settings.addAll(DeployerSettings.of(compat.deployer(level, at)));
        if (kind.work() == CreateMachineCatalog.Work.CRAFTER) settings.addAll(CrafterSettings.of(compat.crafter(level, at)));
        settings.addAll(LinkSettings.of(compat.link(level, at)));
        return settings;
    }

    @Override public Optional<Action> change(BlockPos at, String key, String value, Permissions permissions) {
        Level level = machineKind.level();
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (kind.work() == CreateMachineCatalog.Work.DEPLOYER && key.startsWith("deployer.")) {
            return stations.changeDeployer(level.getBlockState(at), at, key, value, permissions);
        }
        if (key.startsWith("link.")) return values.changeLink(level, at, key, value, permissions);
        if (key.startsWith("crafter.")) return stations.changeCrafter(level, at, key, value, permissions);
        return values.change(level, at, key, value, permissions);
    }

    @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
        Level level = machineKind.level();
        if (level == null) return Optional.empty();
        return stations.feed(kind.work(), level, level.getBlockState(at), at, item.item(), item.count(),
                permissions);
    }

    // 锯齿没朝上、加工处漏放了置物台或工作盆这类现场摆法原因交给机器运行说明白，不误报成机器不收这种料。
    @Override public Optional<String> whyCannotFeed(BlockPos at, String itemId) {
        Level level = machineKind.level();
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        return stations.whyCannotFeed(kind.work(), level, level.getBlockState(at), at);
    }

    // 锯与粉碎轮做好的东西掉在地上：给出落在哪一块，machine_run 数那一块地上新多出来的、走过去捡。
    @Override public Optional<AABB> dropArea(BlockPos at) {
        Level level = machineKind.level();
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        return StationHandling.dropAreaFor(kind.work(), level.getBlockState(at), at, level::getBlockState);
    }

    @Override public List<MachineState.Shown> output(BlockPos at) {
        Level level = machineKind.level();
        if (level == null || !level.isLoaded(at)) return List.of();
        return CreateReadings.shown(stations.outputAt(kind.work(), level, level.getBlockState(at), at));
    }

    @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
        Level level = machineKind.level();
        if (level == null) return Optional.empty();
        return stations.take(kind.work(), level, level.getBlockState(at), at, permissions);
    }

    // 蓝图桌写蓝图、蓝图加农炮照蓝图施工：给了蓝图文件才归它们自己做；蓝图桌要的产物只能是写好的蓝图。
    @Override public Optional<FullRun> fullRun(BlockPos at, RunRequest request, Permissions permissions) {
        if (kind.work() != CreateMachineCatalog.Work.SCHEMATIC || request.file() == null) return Optional.empty();
        if (kind.id().equals(CreateMachineCatalog.MOD_ID + ":schematic_table")) {
            if (request.item() != null && !request.item().equals(SchematicannonRun.SCHEMATIC)) return Optional.empty();
            return Optional.of(new SchematicTableRun(compat, services, at, request.file(), request.maxSeconds(), permissions));
        }
        return Optional.of(new SchematicannonRun(compat, services, at, request.file(), request.anchor(), request.rotation(),
                request.maxSeconds(), permissions));
    }

    @Override public Optional<String> describeChange(String key, String before, String after) {
        if (kind.work() == CreateMachineCatalog.Work.CRAFTER) {
            return CrafterSettings.describeChange(key, before, after);
        }
        return Optional.empty();
    }

    // Create 的机器各有本事：传送带与链条输送机会装安装段，设置项都在；机械合成器按单格放料不支持 machine_run 自动投料，
    // 它的 feeding 给空，备料前即明确提示改用 machine_configure 配置格位。部件它没有，不答那一问。
    @Override public Optional<MachineFeeding> feeding() {
        return kind.work() == CreateMachineCatalog.Work.CRAFTER ? Optional.empty() : Optional.of(this);
    }

    @Override public Optional<MachineSettings> settings() { return Optional.of(this); }

    @Override public Optional<MachineInstallations> installations() { return Optional.of(this); }

}
