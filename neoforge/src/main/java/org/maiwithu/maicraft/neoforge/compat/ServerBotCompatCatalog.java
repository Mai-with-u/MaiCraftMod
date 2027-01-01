// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.ExternalKeyWrappers;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.immersiveportals.ImmersivePortalsCompat;
import org.maiwithu.maicraft.neoforge.compat.immersiveportals.NetherPortalEntities;
import org.maiwithu.maicraft.neoforge.compat.immersiveportals.PortalEntities;
import org.maiwithu.maicraft.compat.VerifiedModVersions;
import org.maiwithu.maicraft.compat.advancedae.AdvancedAeCompat;
import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.compat.appmek.AppMekCompat;
import org.maiwithu.maicraft.compat.backpack.BackpackCompat;
import org.maiwithu.maicraft.compat.create.CreateCompat;
import org.maiwithu.maicraft.compat.enderio.EnderIOCompat;
import org.maiwithu.maicraft.compat.extendedae.ExtendedAeCompat;
import org.maiwithu.maicraft.compat.farmersdelight.FarmersDelightCompat;
import org.maiwithu.maicraft.compat.ftbquests.FtbQuestsCompat;
import org.maiwithu.maicraft.compat.mekanism.MekanismCompat;
import org.maiwithu.maicraft.compat.touhoulittlemaid.TouhouLittleMaidCompat;
import org.maiwithu.maicraft.neoforge.compat.advancedae.AdvancedAeClientReads;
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
import org.maiwithu.maicraft.neoforge.compat.appmek.AppliedMekanisticsReads;
import org.maiwithu.maicraft.neoforge.compat.backpack.SophisticatedBackpackItems;
import org.maiwithu.maicraft.neoforge.compat.backpack.SophisticatedBackpackMenus;
import org.maiwithu.maicraft.neoforge.compat.create.CreateBeltReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateChainConveyorReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateChainRidingReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateClipboardReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateContraptionReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateElevatorReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateFilterReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateKineticReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateLogisticsReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateRailwayReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateSchematicReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateStationReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateToolReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateValueReads;
import org.maiwithu.maicraft.neoforge.compat.enderio.EnderIOClientReads;
import org.maiwithu.maicraft.neoforge.compat.extendedae.ExtendedAeClientReads;
import org.maiwithu.maicraft.neoforge.compat.farmersdelight.FarmersDelightClientReads;
import org.maiwithu.maicraft.neoforge.compat.ftbquests.FtbQuestsServerReads;
import org.maiwithu.maicraft.neoforge.compat.ftbquests.FtbQuestsServerSends;
import org.maiwithu.maicraft.neoforge.compat.mekanism.MekanismClientReads;
import org.maiwithu.maicraft.neoforge.compat.touhoulittlemaid.TouhouLittleMaidActions;
import org.maiwithu.maicraft.neoforge.compat.touhoulittlemaid.TouhouLittleMaidReads;

/**
 * 纯服务端角色专用的联动清单：仅登记可在独立服务端安全运行的模组联动入口，
 * 彻底排除仅客户端可视化与按键模组（EMI、JEI、Ponder、FTB 连锁破坏、喷气背包、物理结构及飞行控制）。
 *
 * <p>与客户端清单遵守同样加载纪律：字段、方法签名和静态初始化里不出现模组类与读写实现类型，
 * 读写实现仅在对应行的 lambda 体里创建，确认模组已安装且版本落在已核对范围内后才执行。
 */
public final class ServerBotCompatCatalog {

    private ServerBotCompatCatalog() {}

    /**
     * 按当前在线服务端角色供给者构建纯服务端安全联动清单。
     *
     * @param onlineBot 返回当前在线的服务端角色，离线时返回 null
     */
    public static List<SupportedMod<CompatModule>> mods(Supplier<ServerPlayer> onlineBot) {
        Objects.requireNonNull(onlineBot, "onlineBot");
        // AE2 与应用机械共用实例级外部介质键包装表，彼此零代码依赖且无静态可变状态。
        ExternalKeyWrappers externalKeys = new ExternalKeyWrappers();
        return List.of(
                // 和客户端一样，只有成功加载对应版本后才从角色附近读取传送门实体。
                new SupportedMod<>(ImmersivePortalsCompat.MOD_ID, "沉浸式传送门",
                        VerifiedModVersions.IMMERSIVE_PORTALS,
                        () -> new ImmersivePortalsCompat(new NetherPortalEntities(), new PortalEntities())),
                // 精妙背包：读取角色背负与饰品栏背包并识别其容器槽位布局。
                new SupportedMod<>(BackpackCompat.MOD_ID, "精妙背包", VerifiedModVersions.BACKPACK,
                        () -> new BackpackCompat(new SophisticatedBackpackItems(),
                                new SophisticatedBackpackMenus(), Instant::now)),
                // 应用能源2：覆盖 ME 终端读写、网络存取、自动合成、流体转化、压印器与样板编码。
                new SupportedMod<>(Ae2Compat.MOD_ID, "应用能源2", VerifiedModVersions.AE2,
                        () -> new Ae2Compat(new AppliedEnergisticsTerminals(), new AppliedEnergisticsTerminalMenu(),
                                new AppliedEnergisticsGrid(), new AppliedEnergisticsPatterns(),
                                new AppliedEnergisticsTransforms(), new AppliedEnergisticsInscribers(),
                                new AppliedEnergisticsMenuSlots(), new AppliedEnergisticsMachines(externalKeys),
                                new AppliedEnergisticsParts(externalKeys), new AppliedEnergisticsTools(),
                                new AppliedEnergisticsAdvanced(), externalKeys)),
                // 机械动力：覆盖动力学机器、传送带、链条输送、物流、蓝图、车站组车、电梯与列车出行。
                new SupportedMod<>(CreateCompat.MOD_ID, "机械动力", VerifiedModVersions.CREATE,
                        () -> new CreateCompat(new CreateKineticReads(), new CreateBeltReads(),
                                new CreateChainConveyorReads(), new CreateChainRidingReads(), new CreateStationReads(),
                                new CreateToolReads(),
                                new CreateValueReads(), new CreateSchematicReads(), new CreateFilterReads(),
                                new CreateLogisticsReads(), new CreateContraptionReads(), new CreateElevatorReads(),
                                new CreateRailwayReads(), new CreateClipboardReads())),
                // 通用机械：传入当前服务端角色供给者，服务端分支直接调用公开服务端 API，不触碰客户端单例。
                new SupportedMod<>(MekanismCompat.MOD_ID, "通用机械", VerifiedModVersions.MEKANISM,
                        () -> new MekanismCompat(new MekanismClientReads(() -> onlineBot.get()))),
                // 车万女仆：纯服务端读取模型表、女仆状态并直接调用服务端接口配置女仆与五子棋交互，不触碰客户端 AI 对话窗。
                new SupportedMod<>(TouhouLittleMaidCompat.MOD_ID, "车万女仆", VerifiedModVersions.TOUHOU_LITTLE_MAID,
                        () -> new TouhouLittleMaidCompat(TouhouLittleMaidReads.forServer(),
                                new TouhouLittleMaidActions(() -> onlineBot.get()))),
                // 农夫乐事：覆盖厨锅菜单识别与烹饪机器支持。
                new SupportedMod<>(FarmersDelightCompat.MOD_ID, "农夫乐事", VerifiedModVersions.FARMERS_DELIGHT,
                        () -> new FarmersDelightCompat(new FarmersDelightClientReads())),
                // 应用机械：补充 AE2 对通用机械化学品介质的识别与读写。
                new SupportedMod<>(AppMekCompat.MOD_ID, "应用机械", VerifiedModVersions.APP_MEK,
                        () -> new AppMekCompat(new AppliedMekanisticsReads(), externalKeys)),
                // 高级 AE：覆盖反应仓等扩展设备的读写与界面操作。
                new SupportedMod<>(AdvancedAeCompat.MOD_ID, "高级 AE", VerifiedModVersions.ADVANCED_AE,
                        () -> new AdvancedAeCompat(new AdvancedAeClientReads())),
                // AE2 扩展：覆盖扩展终端与扩展机械的读写与界面操作。
                new SupportedMod<>(ExtendedAeCompat.MOD_ID, "AE2 扩展", VerifiedModVersions.EXTENDED_AE,
                        () -> new ExtendedAeCompat(new ExtendedAeClientReads())),
                // EnderIO：覆盖合金炉的读写与界面操作。
                new SupportedMod<>(EnderIOCompat.MOD_ID, "EnderIO", VerifiedModVersions.ENDER_IO,
                        () -> new EnderIOCompat(new EnderIOClientReads())),
                // FTB 任务：服务端直读权威任务书与队伍进度并执行提交/勾选/领奖，零客户端依赖。
                new SupportedMod<>(FtbQuestsCompat.MOD_ID, "FTB 任务", VerifiedModVersions.FTB_QUESTS,
                        () -> new FtbQuestsCompat(new FtbQuestsServerReads(onlineBot)::read,
                                new FtbQuestsServerSends(onlineBot))));
    }
}
