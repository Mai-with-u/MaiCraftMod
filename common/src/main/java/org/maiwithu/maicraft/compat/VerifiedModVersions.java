// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

/**
 * 各联动模组实测过的版本范围登记：每个模组一处，客户端、服务端、纯服务端三张联动清单都引用同一份，
 * 放宽或收紧一个模组的下界只改这里。
 * 各条目的实测依据（按哪个版本编译、核对过哪些版本）写在常量的注释里。
 */
public final class VerifiedModVersions {

    // 门形、生成提示和目的维度按沉浸式传送门 2.10.8 的实体同步核对。
    public static final VerifiedVersions IMMERSIVE_PORTALS = new VerifiedVersions("2.10.8", "2.10.9");

    // 精妙背包：按 3.25.69（精妙核心 1.4.72）编译，字节码签名与 3.26.17 逐项核对一致；装了 3.27 及以上不登记。
    public static final VerifiedVersions BACKPACK = new VerifiedVersions("3.25.69", "3.27");

    // 应用能源2：实测过 19.2.17；装了 19.3 及以上不登记，实测通过后再放宽。
    public static final VerifiedVersions AE2 = new VerifiedVersions("19.2.17", "19.3");

    // 思索（Ponder）：随 Create 6.0.11 装的 1.0.82；装了 1.0.83 及以上不登记，实测通过后再放宽
    // （读旁白要用它的几个非公开字段，换了版本可能改名）。
    public static final VerifiedVersions PONDER = new VerifiedVersions("1.0.82", "1.0.83");

    // EMI：实测过 1.1.24；装了 1.1.25 及以上不登记，实测通过后再放宽。
    public static final VerifiedVersions EMI = new VerifiedVersions("1.1.24", "1.1.25");

    // JEI：实测过 19.38.0.366；装了 19.39 及以上不登记，实测通过后再放宽。
    public static final VerifiedVersions JEI = new VerifiedVersions("19.38.0.366", "19.39");

    // FTB 任务：按 2101.1.36 编译，实测实例还没装、没有实测过；装了 2101.2 及以上不登记。
    public static final VerifiedVersions FTB_QUESTS = new VerifiedVersions("2101.1.36", "2101.2");

    // 机械动力：按 6.0.11 编译，实测实例装的就是它；装了 6.1 及以上不登记，实测通过后再放宽。
    public static final VerifiedVersions CREATE = new VerifiedVersions("6.0.11", "6.1");

    // 机械动力：喷气背包：按 5.1.2 编译，已逐项核对 5.2.1（内嵌 FlightLib 4.0.36）全部读写签名一致；装了 5.3 及以上不登记。
    public static final VerifiedVersions CREATE_JETPACK = new VerifiedVersions("5.1.2", "5.3");

    // Sable（物理结构）：按 2.0.3 编译，实测实例装的就是它；装了 2.1 及以上不登记。
    public static final VerifiedVersions SABLE = new VerifiedVersions("2.0.3", "2.1");

    // Create: Flight Control（飞行稳定器）：按 0.8.3 编译，实测客户端装的就是它；装了 0.9 及以上不登记。
    public static final VerifiedVersions FLIGHT_CONTROL = new VerifiedVersions("0.8.3", "0.9");

    // Simulated（载具部件）：按 1.3.0 编译，实测实例的 Create Aeronautics 一套里打着它；装了 1.4 及以上不登记。
    public static final VerifiedVersions SIMULATED = new VerifiedVersions("1.3.0", "1.4");

    // 通用机械：按 10.7.19 编译，实测实例装的是 10.7.19.85；装了 10.8 及以上不登记，实测通过后再放宽。
    public static final VerifiedVersions MEKANISM = new VerifiedVersions("10.7.19", "10.8");

    // FTB 连锁破坏：按 2101.1.15 编译，实测实例装的就是它；装了 2101.2 及以上不登记
    // （当前形状要读它客户端的一个非公开字段，换了版本可能改名）。
    public static final VerifiedVersions ULTIMINE = new VerifiedVersions("2101.1.15", "2101.2");

    // 车万女仆：按 1.5.3 编译（加载器报 1.5.3-neoforge+mc1.21.1），粉丝服两端装的就是它；装了 1.5.4 及以上不登记。
    public static final VerifiedVersions TOUHOU_LITTLE_MAID = new VerifiedVersions("1.5.3", "1.5.4");

    // 农夫乐事：按 1.3.2 编译，已核对 1.3.2~1.3.4 厨锅槽位常量、供热与菜单布局无破坏性变更；装了 1.4 及以上不登记。
    public static final VerifiedVersions FARMERS_DELIGHT = new VerifiedVersions("1.3.2", "1.4");

    // 应用机械（Applied Mekanistics）：按 1.6.3 编译；装了 1.7 及以上不登记，实测通过后再放宽。
    public static final VerifiedVersions APP_MEK = new VerifiedVersions("1.6.3", "1.7");

    // 高级 AE（AdvancedAE）：按 1.6.11 编译（实测实例版本为 1.6.11-1.21.1）；装了 1.7 及以上不登记。
    public static final VerifiedVersions ADVANCED_AE = new VerifiedVersions("1.6.11", "1.7");

    // AE2 扩展（ExtendedAE）：按 1.21-2.2.35 编译，已逐类核对实测实例 1.21-2.2.33-neoforge 签名一致；装了 1.21-2.3 及以上不登记。
    public static final VerifiedVersions EXTENDED_AE = new VerifiedVersions("1.21-2.2.33", "1.21-2.3");

    // EnderIO：按 8.2.12-beta（主实例装的）编译；下界 8.2.6 按 2026-12-17 的 ABI 核对放宽——引用的全部类与成员
    // 在 8.2.6/8.2.11/8.2.12 三版实例 jar 里签名一致，差异全在不引用的成员上；装了 8.3 及以上不登记。
    public static final VerifiedVersions ENDER_IO = new VerifiedVersions("8.2.6", "8.3");

    private VerifiedModVersions() {
    }
}
