// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/**
 * 通用机械（Mekanism）的联动入口。角色看机器的侧面配置、用配置器改侧面、看管道连成哪几张网、
 * 用线缆管道把机器接进网，要经这里碰模组；每一下都包一层，装的 Mekanism 和编译时用的对不上时整个联动停用。
 *
 * <p>交给登记表的：目录里每种机器与管道、兜住别的能配侧面机器的"其他 Mekanism 机器"、
 * 能量、流体、物品、化学品四种管网的网络读取器（化学品只读，不给接线的线材；网里的存量经服务端只读操作问）。
 */
public final class MekanismCompat extends CompatModule {

    public static final String MOD_ID = MekanismMachineCatalog.MOD_ID;
    /** 问管网存量的服务端只读操作：服务器装了 MaiCraft 的通用机械读数才答。 */
    public static final String NETWORK_OPERATION = "mekanism.network";
    /** 问一格机器运行读数（在不在干活、进度、电量、格内容）的服务端只读操作：服务器装了 MaiCraft 的通用机械读数才答。 */
    public static final String MACHINE_OPERATION = "mekanism.machine";

    /** 别的能配侧面的 Mekanism 机器：看得出侧面配置、能改，说不出它是什么机器。 */
    static final MekanismMachineCatalog.Kind OTHER = new MekanismMachineCatalog.Kind(MOD_ID + ":other_machine",
            "其他 Mekanism 机器", MachineRole.PROCESSING, List.of());

    private final MekanismReads reads;

    public MekanismCompat(MekanismReads reads) {
        super(MOD_ID, "通用机械");
        this.reads = Objects.requireNonNull(reads, "reads");
    }

    @Override public void contribute(CompatRegistry registry) {
        for (MekanismMachineCatalog.Kind kind : MekanismMachineCatalog.kinds()) {
            registry.machineType(this, services -> new MekanismMachineType(kind, this, services, kind.blocks()));
        }
        registry.machineType(this, services -> new MekanismMachineType(OTHER, this, services, this::configurable));
        // 管网：几段管道、连着几台机器在客户端数，网里存着多少经服务端只读操作 mekanism.network 问。
        for (String medium : List.of("energy", "fluid", "item", "chemical")) {
            registry.networkReader(this, services -> new PipeNetworkReader(medium, this, services));
        }
        registry.serverRead(this, NETWORK_OPERATION, 1);
        registry.serverRead(this, MACHINE_OPERATION, 1);
        registry.knowledgeSource(this, new MekanismMachineKnowledge());
        // 机器的界面：认出哪几格是真的机器格，投料、开界面看、存取都认得它。
        registry.menuLayout(this, new MekanismMachineLayout(this));
    }

    /** 机器的侧面配置；见 {@link MekanismReads#sideConfig}。 */
    public Optional<MekanismReads.SideConfig> sideConfig(Level level, BlockPos at) {
        return call("读侧面配置", () -> reads.sideConfig(level, at));
    }

    /** 不能配侧面的机器（发电机）的进出面；见 {@link MekanismReads#fixedSides}。 */
    public Optional<MekanismReads.FixedSides> fixedSides(Level level, BlockPos at) {
        return call("读发电机的进出面", () -> reads.fixedSides(level, at));
    }

    /** 能不能配侧面；见 {@link MekanismReads#configurable}。 */
    public boolean configurable(BlockState state) {
        return call("认能配侧面的机器", () -> reads.configurable(state));
    }

    /** 管道读数；见 {@link MekanismReads#transmitter}。 */
    public Optional<MekanismReads.Transmitter> transmitter(Level level, BlockPos at) {
        return call("读管道连接", () -> reads.transmitter(level, at));
    }

    /** 配置器的模式；见 {@link MekanismReads#configuratorMode}。 */
    public Optional<String> configuratorMode(ItemStack stack) {
        return call("读配置器模式", () -> reads.configuratorMode(stack));
    }

    /** 此刻打开着的界面里真是机器物品格的格号；见 {@link MekanismReads#openMachineSlots}。 */
    public Set<Integer> openMachineSlots() {
        return call("认机器界面的物品格", reads::openMachineSlots);
    }

    /** 读出本次打开的机器里专门接收满桶的格子，不按菜单的绝对顺序猜。 */
    public int fluidInputSlot(Player player, BlockPos at) {
        return call("认流体输入格", () -> reads.fluidInputSlot(player, at));
    }

    /** 在已经打开的储罐界面找空桶落点。 */
    int bucketOutputSlot(Player player, BlockPos at) {
        return call("认储罐输出格", () -> reads.bucketOutputSlot(player, at));
    }

    /** 指定角色打开着的界面里真是机器物品格的格号；见 {@link MekanismReads#openMachineSlots(Player)}。 */
    public Set<Integer> openMachineSlots(Player player) {
        return call("认机器界面的物品格", () -> reads.openMachineSlots(player));
    }

    /** 打开着的机器界面里储罐装着的化学品；见 {@link MekanismReads#openMachineChemicals}。 */
    public Optional<Map<String, Long>> openMachineChemicals(BlockPos at) {
        return call("读机器储罐里的化学品", () -> reads.openMachineChemicals(at));
    }

    /** 指定角色打开着的机器界面里储罐装着的化学品；见 {@link MekanismReads#openMachineChemicals(Player, BlockPos)}。 */
    public Optional<Map<String, Long>> openMachineChemicals(Player player, BlockPos at) {
        return call("读机器储罐里的化学品", () -> reads.openMachineChemicals(player, at));
    }

    /** 指定角色打开着的机器界面里各格的内容；见 {@link MekanismReads#openMachineSlotContents}。 */
    public Optional<Map<String, List<MekanismReads.SlotContent>>> openMachineSlotContents(Player player, BlockPos at) {
        return call("读机器界面的格内容", () -> reads.openMachineSlotContents(player, at));
    }

    /** 能换成这种化学品的物品；见 {@link MekanismReads#conversionsTo}。 */
    public List<MekanismReads.Conversion> conversionsTo(String chemicalId) {
        return call("读化学品转化配方", () -> reads.conversionsTo(chemicalId));
    }

    /** 从指定世界配方表读能换成这种化学品的物品；见 {@link MekanismReads#conversionsTo(Level, String)}。 */
    public List<MekanismReads.Conversion> conversionsTo(Level level, String chemicalId) {
        return call("读化学品转化配方", () -> reads.conversionsTo(level, chemicalId));
    }

    /** 打开着的分拣器界面同步过来的样子；见 {@link MekanismReads#openSorter}。 */
    public Optional<MekanismReads.SorterState> openSorter(BlockPos at) {
        return call("读分拣器的规则", () -> reads.openSorter(at));
    }

    /** 指定角色打开着的分拣器界面状态；见 {@link MekanismReads#openSorter(Player, BlockPos)}。 */
    public Optional<MekanismReads.SorterState> openSorter(Player player, BlockPos at) {
        return call("读分拣器的规则", () -> reads.openSorter(player, at));
    }

    /** 按分拣器的"没规则对得上时往外送"开关；见 {@link MekanismReads#toggleSorterAutoEject}。 */
    public void toggleSorterAutoEject(BlockPos at) {
        run("按分拣器的往外送开关", () -> reads.toggleSorterAutoEject(at));
    }

    /** 带角色上下文按分拣器的自动弹出开关；见 {@link MekanismReads#toggleSorterAutoEject(Player, BlockPos)}。 */
    public void toggleSorterAutoEject(Player player, BlockPos at) {
        run("按分拣器的往外送开关", () -> reads.toggleSorterAutoEject(player, at));
    }

    /** 让分拣器只认这一样物品；见 {@link MekanismReads#setSorterItemRule}。 */
    public void setSorterItemRule(BlockPos at, String itemId) {
        run("改分拣器的规则", () -> reads.setSorterItemRule(at, itemId));
    }

    /** 带角色上下文让分拣器只认这一样物品；见 {@link MekanismReads#setSorterItemRule(Player, BlockPos, String)}。 */
    public void setSorterItemRule(Player player, BlockPos at, String itemId) {
        run("改分拣器的规则", () -> reads.setSorterItemRule(player, at, itemId));
    }

    /** 把主手配置器的模式往后拨一格；见 {@link MekanismReads#nextConfiguratorMode}。 */
    public void nextConfiguratorMode() {
        run("给配置器换模式", reads::nextConfiguratorMode);
    }

    /** 带角色上下文把主手配置器模式往后拨一格；见 {@link MekanismReads#nextConfiguratorMode(Player)}。 */
    public void nextConfiguratorMode(Player player) {
        run("给配置器换模式", () -> reads.nextConfiguratorMode(player));
    }

    /** 开启当前打开机器界面的侧面配置自动弹出状态追踪；见 {@link MekanismReads#startTrackSideConfig}。 */
    public void startTrackSideConfig(Player player, BlockPos at) {
        run("追踪机器自动弹出状态", () -> reads.startTrackSideConfig(player, at));
    }

    /** 停止机器界面的侧面配置同步追踪；见 {@link MekanismReads#stopTrackSideConfig}。 */
    public void stopTrackSideConfig(Player player, BlockPos at) {
        run("停止追踪机器自动弹出状态", () -> reads.stopTrackSideConfig(player, at));
    }

    /** 读当前打开机器界面同步过来的各介质自动弹出状态；见 {@link MekanismReads#openSideConfigEject}。 */
    public Optional<Map<String, Boolean>> openSideConfigEject(Player player, BlockPos at) {
        return call("读机器自动弹出状态", () -> reads.openSideConfigEject(player, at));
    }

    /** 切换指定介质的自动弹出开关；见 {@link MekanismReads#toggleAutoEject(Player, BlockPos, String)}。 */
    public void toggleAutoEject(Player player, BlockPos at, String medium) {
        run("切换机器自动弹出开关", () -> reads.toggleAutoEject(player, at, medium));
    }
}
