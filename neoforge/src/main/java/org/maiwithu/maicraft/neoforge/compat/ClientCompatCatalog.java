// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat;

import java.time.Instant;
import java.util.List;

import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.ExternalKeyWrappers;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.VerifiedVersions;
import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.compat.advancedae.AdvancedAeCompat;
import org.maiwithu.maicraft.compat.appmek.AppMekCompat;
import org.maiwithu.maicraft.compat.backpack.BackpackCompat;
import org.maiwithu.maicraft.compat.sable.SableCompat;
import org.maiwithu.maicraft.compat.sable.SimulatedCompat;
import org.maiwithu.maicraft.compat.sable.StructureScans;
import org.maiwithu.maicraft.compat.flightcontrol.FlightControlCompat;
import org.maiwithu.maicraft.compat.createjetpack.CreateJetpackCompat;
import org.maiwithu.maicraft.compat.create.CreateCompat;
import org.maiwithu.maicraft.compat.emi.EmiCompat;
import org.maiwithu.maicraft.compat.extendedae.ExtendedAeCompat;
import org.maiwithu.maicraft.compat.farmersdelight.FarmersDelightCompat;
import org.maiwithu.maicraft.compat.enderio.EnderIOCompat;
import org.maiwithu.maicraft.compat.ftbquests.FtbQuestsCompat;
import org.maiwithu.maicraft.compat.jei.JeiCompat;
import org.maiwithu.maicraft.compat.mekanism.MekanismCompat;
import org.maiwithu.maicraft.compat.ponder.PonderCompat;
import org.maiwithu.maicraft.compat.touhoulittlemaid.TouhouLittleMaidCompat;
import org.maiwithu.maicraft.compat.ultimine.UltimineCompat;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsAdvanced;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsGrid;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsInscribers;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsMachines;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsMenuSlots;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsParts;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsPatterns;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsTerminalMenu;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsTerminals;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsTools;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsTransforms;
import org.maiwithu.maicraft.neoforge.compat.advancedae.AdvancedAeClientReads;
import org.maiwithu.maicraft.neoforge.compat.appmek.AppliedMekanisticsReads;
import org.maiwithu.maicraft.neoforge.compat.backpack.SophisticatedBackpackItems;
import org.maiwithu.maicraft.neoforge.compat.backpack.SophisticatedBackpackMenus;
import org.maiwithu.maicraft.neoforge.compat.create.CreateBeltReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateChainConveyorReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateClipboardReads;
import org.maiwithu.maicraft.neoforge.compat.createjetpack.JetpackReads;
import org.maiwithu.maicraft.neoforge.compat.sable.SableCameraReads;
import org.maiwithu.maicraft.neoforge.compat.sable.SableStructureReads;
import org.maiwithu.maicraft.neoforge.compat.sable.SimulatedPartReads;
import org.maiwithu.maicraft.neoforge.compat.flightcontrol.FlightControlPartReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateContraptionReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateElevatorReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateRailwayReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateKineticReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateStationReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateToolReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateFilterReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateLogisticsReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateSchematicReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateValueReads;
import org.maiwithu.maicraft.neoforge.compat.emi.EmiClientReads;
import org.maiwithu.maicraft.neoforge.compat.enderio.EnderIOClientReads;
import org.maiwithu.maicraft.neoforge.compat.extendedae.ExtendedAeClientReads;
import org.maiwithu.maicraft.neoforge.compat.farmersdelight.FarmersDelightClientReads;
import org.maiwithu.maicraft.neoforge.compat.ftbquests.FtbQuestsClientReads;
import org.maiwithu.maicraft.neoforge.compat.ftbquests.FtbQuestsClientSends;
import org.maiwithu.maicraft.neoforge.compat.jei.JeiClientReads;
import org.maiwithu.maicraft.neoforge.compat.mekanism.MekanismClientReads;
import org.maiwithu.maicraft.neoforge.compat.ponder.PonderClientReads;
import org.maiwithu.maicraft.neoforge.compat.touhoulittlemaid.TouhouLittleMaidActions;
import org.maiwithu.maicraft.neoforge.compat.touhoulittlemaid.TouhouLittleMaidReads;
import org.maiwithu.maicraft.neoforge.compat.ultimine.UltimineClientReads;

/**
 * 客户端一侧的联动清单：每个支持的模组一行（SupportedMod）——模组 ID、验证过的版本范围、怎么创建读写实现与联动入口。
 * 接一个新模组只在这里加一行。
 *
 * <p>没装那个模组时，它的读写实现类一个都不能被加载，所以这个类的字段、方法签名和静态初始化里
 * 不出现模组的类，也不出现读写实现的类型；读写实现只在那一行的 lambda 体里 new，
 * 登记表确认装了、版本在范围内之后才会执行到。
 */
public final class ClientCompatCatalog {

    private ClientCompatCatalog() {}

    /** 清单里支持的全部模组，按接入先后排。 */
    public static List<SupportedMod<CompatModule>> mods() {
        // Sable 与 Simulated 两个入口共用一本逐格读的记事本：在船上施工改了方块作废一次，两边都照新结构读。
        StructureScans scans = new StructureScans();
        // AE2 与提供外部介质键的附属模组（如应用机械）共用这份实例级包装表，彼此零代码依赖且无静态可变状态。
        ExternalKeyWrappers externalKeys = new ExternalKeyWrappers();
        return List.of(
                // 精妙背包：按 3.25.69（精妙核心 1.4.72）编译，字节码签名与 3.26.17 逐项核对一致；装了 3.27 及以上不登记。
                new SupportedMod<>(BackpackCompat.MOD_ID, "精妙背包", new VerifiedVersions("3.25.69", "3.27"),
                        () -> new BackpackCompat(new SophisticatedBackpackItems(),
                                new SophisticatedBackpackMenus(), Instant::now)),
                // 应用能源2：实测过 19.2.17；装了 19.3 及以上不登记，实测通过后再放宽。
                new SupportedMod<>(Ae2Compat.MOD_ID, "应用能源2", new VerifiedVersions("19.2.17", "19.3"),
                        () -> new Ae2Compat(new AppliedEnergisticsTerminals(), new AppliedEnergisticsTerminalMenu(),
                                new AppliedEnergisticsGrid(), new AppliedEnergisticsPatterns(),
                                new AppliedEnergisticsTransforms(), new AppliedEnergisticsInscribers(),
                                new AppliedEnergisticsMenuSlots(), new AppliedEnergisticsMachines(externalKeys),
                                new AppliedEnergisticsParts(externalKeys), new AppliedEnergisticsTools(),
                                new AppliedEnergisticsAdvanced(), externalKeys)),
                // 思索（Ponder）：随 Create 6.0.11 装的 1.0.82；装了 1.0.83 及以上不登记，实测通过后再放宽
                // （读旁白要用它的几个非公开字段，换了版本可能改名）。
                new SupportedMod<>(PonderCompat.MOD_ID, "思索（Ponder）", new VerifiedVersions("1.0.82", "1.0.83"),
                        () -> new PonderCompat(new PonderClientReads())),
                // EMI：实测过 1.1.24；装了 1.1.25 及以上不登记，实测通过后再放宽。
                new SupportedMod<>(EmiCompat.MOD_ID, "EMI", new VerifiedVersions("1.1.24", "1.1.25"),
                        () -> new EmiCompat(new EmiClientReads())),
                // JEI：实测过 19.38.0.366；装了 19.39 及以上不登记，实测通过后再放宽。
                new SupportedMod<>(JeiCompat.MOD_ID, "JEI", new VerifiedVersions("19.38.0.366", "19.39"),
                        () -> new JeiCompat(new JeiClientReads())),
                // FTB 任务：按 2101.1.36 编译，实测实例还没装、没有实测过；装了 2101.2 及以上不登记。
                // 读取接口翻任务书的样子，发端把提交、勾选、领取翻成 FTB 自己的网络包。
                new SupportedMod<>(FtbQuestsCompat.MOD_ID, "FTB 任务", new VerifiedVersions("2101.1.36", "2101.2"),
                        () -> new FtbQuestsCompat(new FtbQuestsClientReads()::read, new FtbQuestsClientSends())),
                // 机械动力：按 6.0.11 编译，实测实例装的就是它；装了 6.1 及以上不登记，实测通过后再放宽。
                new SupportedMod<>(CreateCompat.MOD_ID, "机械动力", new VerifiedVersions("6.0.11", "6.1"),
                        () -> new CreateCompat(new CreateKineticReads(), new CreateBeltReads(),
                                new CreateChainConveyorReads(), new CreateStationReads(), new CreateToolReads(),
                                new CreateValueReads(), new CreateSchematicReads(), new CreateFilterReads(),
                                new CreateLogisticsReads(), new CreateContraptionReads(), new CreateElevatorReads(),
                                new CreateRailwayReads(), new CreateClipboardReads())),
                // 机械动力：喷气背包：按 5.1.2 编译，已逐项核对 5.2.1（内嵌 FlightLib 4.0.36）全部读写签名一致；装了 5.3 及以上不登记。
                new SupportedMod<>(CreateJetpackCompat.MOD_ID, "机械动力：喷气背包", new VerifiedVersions("5.1.2", "5.3"),
                        () -> new CreateJetpackCompat(new JetpackReads())),
                // Sable（物理结构）：按 2.0.3 编译，实测实例装的就是它；装了 2.1 及以上不登记。
                new SupportedMod<>(SableCompat.MOD_ID, "Sable 物理结构", new VerifiedVersions("2.0.3", "2.1"),
                        () -> new SableCompat(new SableStructureReads(), scans, new SableCameraReads())),
                // Create: Flight Control（飞行稳定器）：按 0.8.3 编译，实测客户端装的就是它；装了 0.9 及以上不登记。
                new SupportedMod<>(FlightControlCompat.MOD_ID, "Create: Flight Control", new VerifiedVersions("0.8.3", "0.9"),
                        () -> new FlightControlCompat(new FlightControlPartReads())),
                // Simulated（载具部件）：按 1.3.0 编译，实测实例的 Create Aeronautics 一套里打着它；装了 1.4 及以上不登记。
                new SupportedMod<>(SimulatedCompat.MOD_ID, "Simulated 载具部件", new VerifiedVersions("1.3.0", "1.4"),
                        () -> new SimulatedCompat(new SimulatedPartReads(), new SableStructureReads(), scans)),
                // 通用机械：按 10.7.19 编译，实测实例装的是 10.7.19.85；装了 10.8 及以上不登记，实测通过后再放宽。
                new SupportedMod<>(MekanismCompat.MOD_ID, "通用机械", new VerifiedVersions("10.7.19", "10.8"),
                        () -> new MekanismCompat(new MekanismClientReads())),
                // FTB 连锁破坏：按 2101.1.15 编译，实测实例装的就是它；装了 2101.2 及以上不登记
                // （当前形状要读它客户端的一个非公开字段，换了版本可能改名）。
                new SupportedMod<>(UltimineCompat.MOD_ID, "FTB 连锁破坏", new VerifiedVersions("2101.1.15", "2101.2"),
                        () -> new UltimineCompat(new UltimineClientReads())),
                // 车万女仆：按 1.5.3 编译（加载器报 1.5.3-neoforge+mc1.21.1），粉丝服两端装的就是它；装了 1.5.4 及以上不登记。
                new SupportedMod<>(TouhouLittleMaidCompat.MOD_ID, "车万女仆", new VerifiedVersions("1.5.3", "1.5.4"),
                        () -> new TouhouLittleMaidCompat(new TouhouLittleMaidReads(), new TouhouLittleMaidActions())),
                // 农夫乐事：按 1.3.2 编译，已核对 1.3.2~1.3.4 厨锅槽位常量、供热与菜单布局无破坏性变更；装了 1.4 及以上不登记。
                new SupportedMod<>(FarmersDelightCompat.MOD_ID, "农夫乐事", new VerifiedVersions("1.3.2", "1.4"),
                        () -> new FarmersDelightCompat(new FarmersDelightClientReads())),
                // 应用机械（Applied Mekanistics）：按 1.6.3 编译；装了 1.7 及以上不登记，实测通过后再放宽。
                new SupportedMod<>(AppMekCompat.MOD_ID, "应用机械", new VerifiedVersions("1.6.3", "1.7"),
                        () -> new AppMekCompat(new AppliedMekanisticsReads(), externalKeys)),
                // 高级 AE（AdvancedAE）：按 1.6.11 编译（实测实例版本为 1.6.11-1.21.1）；装了 1.7 及以上不登记。
                new SupportedMod<>(AdvancedAeCompat.MOD_ID, "高级 AE", new VerifiedVersions("1.6.11", "1.7"),
                        () -> new AdvancedAeCompat(new AdvancedAeClientReads())),
                // AE2 扩展（ExtendedAE）：按 1.21-2.2.35 编译，已逐类核对实测实例 1.21-2.2.33-neoforge 签名一致；装了 1.21-2.3 及以上不登记。
                new SupportedMod<>(ExtendedAeCompat.MOD_ID, "AE2 扩展", new VerifiedVersions("1.21-2.2.33", "1.21-2.3"),
                        () -> new ExtendedAeCompat(new ExtendedAeClientReads())),
                // EnderIO：按 8.2.12-beta（主实例装的）编译；下界 8.2.6 按 2026-12-17 的 ABI 核对放宽——引用的全部类与成员
                // 在 8.2.6/8.2.11/8.2.12 三版实例 jar 里签名一致，差异全在不引用的成员上；装了 8.3 及以上不登记。
                new SupportedMod<>(EnderIOCompat.MOD_ID, "EnderIO", new VerifiedVersions("8.2.6", "8.3"),
                        () -> new EnderIOCompat(new EnderIOClientReads())));
    }
}
