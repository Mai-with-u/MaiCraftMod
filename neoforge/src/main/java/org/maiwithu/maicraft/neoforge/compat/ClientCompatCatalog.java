// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat;

import java.time.Instant;
import java.util.List;

import org.maiwithu.maicraft.neoforge.compat.immersiveportals.PortalEntities;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.immersiveportals.ImmersivePortalsCompat;
import org.maiwithu.maicraft.compat.ExternalKeyWrappers;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.VerifiedModVersions;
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
import org.maiwithu.maicraft.neoforge.compat.immersiveportals.NetherPortalEntities;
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
import org.maiwithu.maicraft.neoforge.compat.create.CreateChainRidingReads;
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
                new SupportedMod<>(ImmersivePortalsCompat.MOD_ID, "沉浸式传送门",
                        VerifiedModVersions.IMMERSIVE_PORTALS, () -> new ImmersivePortalsCompat(new NetherPortalEntities(), new PortalEntities())),
                // 精妙背包：读角色背负与饰品栏背包，认出容器的槽位布局。
                new SupportedMod<>(BackpackCompat.MOD_ID, "精妙背包", VerifiedModVersions.BACKPACK,
                        () -> new BackpackCompat(new SophisticatedBackpackItems(),
                                new SophisticatedBackpackMenus(), Instant::now)),
                // 应用能源2：ME 终端与设备读写、自动合成、流体转化、压印器与样板编码都在这条里。
                new SupportedMod<>(Ae2Compat.MOD_ID, "应用能源2", VerifiedModVersions.AE2,
                        () -> new Ae2Compat(new AppliedEnergisticsTerminals(), new AppliedEnergisticsTerminalMenu(),
                                new AppliedEnergisticsGrid(), new AppliedEnergisticsPatterns(),
                                new AppliedEnergisticsTransforms(), new AppliedEnergisticsInscribers(),
                                new AppliedEnergisticsMenuSlots(), new AppliedEnergisticsMachines(externalKeys),
                                new AppliedEnergisticsParts(externalKeys), new AppliedEnergisticsTools(),
                                new AppliedEnergisticsAdvanced(), externalKeys)),
                // 思索（Ponder）：读配方旁白与操作提示。
                new SupportedMod<>(PonderCompat.MOD_ID, "思索（Ponder）", VerifiedModVersions.PONDER,
                        () -> new PonderCompat(new PonderClientReads())),
                // EMI：读配方页。
                new SupportedMod<>(EmiCompat.MOD_ID, "EMI", VerifiedModVersions.EMI,
                        () -> new EmiCompat(new EmiClientReads())),
                // JEI：读配方页。
                new SupportedMod<>(JeiCompat.MOD_ID, "JEI", VerifiedModVersions.JEI,
                        () -> new JeiCompat(new JeiClientReads())),
                // FTB 任务：读的接口翻任务书的样子，发端把提交、勾选、领取翻成 FTB 自己的网络包。
                new SupportedMod<>(FtbQuestsCompat.MOD_ID, "FTB 任务", VerifiedModVersions.FTB_QUESTS,
                        () -> new FtbQuestsCompat(new FtbQuestsClientReads()::read, new FtbQuestsClientSends())),
                // 机械动力：动力学机器、传送带、物流、蓝图、铁路与载具部件的读写都在这条里。
                new SupportedMod<>(CreateCompat.MOD_ID, "机械动力", VerifiedModVersions.CREATE,
                        () -> new CreateCompat(new CreateKineticReads(), new CreateBeltReads(),
                                new CreateChainConveyorReads(), new CreateChainRidingReads(), new CreateStationReads(),
                                new CreateToolReads(),
                                new CreateValueReads(), new CreateSchematicReads(), new CreateFilterReads(),
                                new CreateLogisticsReads(), new CreateContraptionReads(), new CreateElevatorReads(),
                                new CreateRailwayReads(), new CreateClipboardReads())),
                // 机械动力：喷气背包：飞行时的读数与稳定。
                new SupportedMod<>(CreateJetpackCompat.MOD_ID, "机械动力：喷气背包", VerifiedModVersions.CREATE_JETPACK,
                        () -> new CreateJetpackCompat(new JetpackReads())),
                // Sable（物理结构）：结构逐格读与载具相机。
                new SupportedMod<>(SableCompat.MOD_ID, "Sable 物理结构", VerifiedModVersions.SABLE,
                        () -> new SableCompat(new SableStructureReads(), scans, new SableCameraReads())),
                // Create: Flight Control（飞行稳定器）：飞行部件读数。
                new SupportedMod<>(FlightControlCompat.MOD_ID, "Create: Flight Control", VerifiedModVersions.FLIGHT_CONTROL,
                        () -> new FlightControlCompat(new FlightControlPartReads())),
                // Simulated（载具部件）：舵轮、油门拉杆这些载具部件的读写。
                new SupportedMod<>(SimulatedCompat.MOD_ID, "Simulated 载具部件", VerifiedModVersions.SIMULATED,
                        () -> new SimulatedCompat(new SimulatedPartReads(), new SableStructureReads(), scans)),
                // 通用机械：机器读数与投料。
                new SupportedMod<>(MekanismCompat.MOD_ID, "通用机械", VerifiedModVersions.MEKANISM,
                        () -> new MekanismCompat(new MekanismClientReads())),
                // FTB 连锁破坏：整块拆方块的加速挖掘。
                new SupportedMod<>(UltimineCompat.MOD_ID, "FTB 连锁破坏", VerifiedModVersions.ULTIMINE,
                        () -> new UltimineCompat(new UltimineClientReads())),
                // 车万女仆：读女仆状态并配置女仆与五子棋交互。
                new SupportedMod<>(TouhouLittleMaidCompat.MOD_ID, "车万女仆", VerifiedModVersions.TOUHOU_LITTLE_MAID,
                        () -> new TouhouLittleMaidCompat(new TouhouLittleMaidReads(), new TouhouLittleMaidActions())),
                // 农夫乐事：厨锅菜单识别与机器支持。
                new SupportedMod<>(FarmersDelightCompat.MOD_ID, "农夫乐事", VerifiedModVersions.FARMERS_DELIGHT,
                        () -> new FarmersDelightCompat(new FarmersDelightClientReads())),
                // 应用机械（Applied Mekanistics）：补 AE2 对通用机械化学品介质的识别。
                new SupportedMod<>(AppMekCompat.MOD_ID, "应用机械", VerifiedModVersions.APP_MEK,
                        () -> new AppMekCompat(new AppliedMekanisticsReads(), externalKeys)),
                // 高级 AE（AdvancedAE）：反应仓读写与界面操作。
                new SupportedMod<>(AdvancedAeCompat.MOD_ID, "高级 AE", VerifiedModVersions.ADVANCED_AE,
                        () -> new AdvancedAeCompat(new AdvancedAeClientReads())),
                // AE2 扩展（ExtendedAE）：扩展终端与扩展机械的读写与界面操作。
                new SupportedMod<>(ExtendedAeCompat.MOD_ID, "AE2 扩展", VerifiedModVersions.EXTENDED_AE,
                        () -> new ExtendedAeCompat(new ExtendedAeClientReads())),
                // EnderIO：合金炉读写与界面操作。
                new SupportedMod<>(EnderIOCompat.MOD_ID, "EnderIO", VerifiedModVersions.ENDER_IO,
                        () -> new EnderIOCompat(new EnderIOClientReads())));
    }
}
