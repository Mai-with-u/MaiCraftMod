// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat;

import java.util.List;

import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.VerifiedModVersions;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsDeviceServerReads;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsDeviceServerReadsExtras;
import org.maiwithu.maicraft.neoforge.compat.ae2.AppliedEnergisticsGridReads;
import org.maiwithu.maicraft.neoforge.compat.advancedae.AdvancedAeDeviceServerReads;
import org.maiwithu.maicraft.neoforge.compat.create.CreateTrainScheduleReads;
import org.maiwithu.maicraft.neoforge.compat.enderio.EnderIOServerReads;
import org.maiwithu.maicraft.neoforge.compat.extendedae.ExtendedAeDeviceServerReads;
import org.maiwithu.maicraft.neoforge.compat.mekanism.MekanismMachineServerReads;
import org.maiwithu.maicraft.neoforge.compat.mekanism.MekanismNetworkServerReads;
import org.maiwithu.maicraft.neoforge.compat.sable.SableForceServerReads;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.compat.ae2.Ae2ServerCompat;
import org.maiwithu.maicraft.server.compat.advancedae.AdvancedAeServerCompat;
import org.maiwithu.maicraft.server.compat.create.CreateServerCompat;
import org.maiwithu.maicraft.server.compat.extendedae.ExtendedAeServerCompat;
import org.maiwithu.maicraft.server.compat.enderio.EnderIOServerCompat;
import org.maiwithu.maicraft.server.compat.mekanism.MekanismServerCompat;
import org.maiwithu.maicraft.server.compat.sable.SableServerCompat;

/**
 * 服务端一侧的联动清单：只有客户端读不到的模组数据（机器状态、网络库存）才需要在服务端接；
 * 独立服务器和单人游戏的内置服务器都按它检查。写法与客户端清单相同，接一个新模组只加一行。
 *
 * <p>这个类同样不能在字段、方法签名和静态初始化里出现模组的类或读写实现的类型，只在 lambda 体里 new。
 */
public final class ServerCompatCatalog {

    private ServerCompatCatalog() {}

    /** 清单里支持的全部模组：每行创建一个服务端联动入口。 */
    public static List<SupportedMod<ServerCompatModule>> mods() {
        return List.of(
                // 应用能源2：ME 网络汇总与扩展明细经 ae2.network 回答，单台设备与线缆部件的权威状态经 ae2.device 回答。
                new SupportedMod<>(Ae2ServerCompat.MOD_ID, "应用能源2", VerifiedModVersions.AE2,
                        () -> {
                            AppliedEnergisticsGridReads gridReads = new AppliedEnergisticsGridReads();
                            return new Ae2ServerCompat(gridReads,
                                    new AppliedEnergisticsDeviceServerReadsExtras(),
                                    new AppliedEnergisticsDeviceServerReads(), gridReads);
                        }),
                // 机械动力：列车时刻表只在服务端，没装铁路导航时坐火车经只读操作 create.trains 查哪趟车去哪。
                new SupportedMod<>(CreateServerCompat.MOD_ID, "机械动力", VerifiedModVersions.CREATE,
                        () -> new CreateServerCompat(new CreateTrainScheduleReads())),
                // 通用机械：管网里存着多少电、多少流体只在服务端的网络对象里，经只读操作 mekanism.network 回答；
                // 机器在不在干活、进度、电量与格内容经 mekanism.machine 回答。
                new SupportedMod<>(MekanismServerCompat.MOD_ID, "通用机械", VerifiedModVersions.MEKANISM,
                        () -> {
                            MekanismMachineServerReads machineReads = new MekanismMachineServerReads();
                            return new MekanismServerCompat(new MekanismNetworkServerReads(),
                                    machineReads, machineReads);
                        }),
                // Sable：质量、重心、各处的力只在服务端，看载具的受力经只读操作 sable.body 回答。
                new SupportedMod<>(SableServerCompat.MOD_ID, "Sable 物理结构", VerifiedModVersions.SABLE,
                        () -> new SableServerCompat(new SableForceServerReads())),
                // 高级 AE：反应仓的进度、缓冲电量、自动输出、允许输出面与升级卡经只读操作 advanced_ae.device 回答。
                new SupportedMod<>(AdvancedAeServerCompat.MOD_ID, "高级 AE", VerifiedModVersions.ADVANCED_AE,
                        () -> new AdvancedAeServerCompat(new AdvancedAeDeviceServerReads())),
                // AE2 扩展：单台扩展机器储罐、进度、无线对端与组装矩阵集群统计经只读操作 extendedae.device 回答。
                new SupportedMod<>(ExtendedAeServerCompat.MOD_ID, "AE2 扩展", VerifiedModVersions.EXTENDED_AE,
                        () -> new ExtendedAeServerCompat(new ExtendedAeDeviceServerReads())),
                // EnderIO：合金炉的进度、储能、模式、格内容与状态集合只在服务端方块实体里，经只读操作 enderio.machine 回答。
                new SupportedMod<>(EnderIOServerCompat.MOD_ID, "EnderIO", VerifiedModVersions.ENDER_IO,
                        () -> new EnderIOServerCompat(new EnderIOServerReads())));
    }
}
