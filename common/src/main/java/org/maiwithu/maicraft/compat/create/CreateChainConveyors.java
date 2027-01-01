// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 读机械动力链条输送机的模组读写接口：一台链条输送机连着哪几台（相对位置）、连一条要几根锁链，
 * 以及服务器配置的最长连多远、每台最多连几条。
 *
 * <p>连链条是手持锁链先右键一台、再右键另一台：第一下记下起点，第二下在两台之间挂上锁链，
 * 扣锁链并在两台上都记下这条连接。只用 Minecraft 与 Java 的类型；读写实现在 NeoForge 模块里，测试里用替身。
 */
public interface CreateChainConveyors {

    /** 这一格链条输送机已经连着的那几台，按相对这一格的位置给；不是链条输送机、没加载给空。 */
    Optional<Set<BlockPos>> connections(Level level, BlockPos at);

    /** 连一条这么长的链（终点减起点）要几根锁链；按 Create 自己的算法，最少一根。 */
    int chainCost(BlockPos delta);

    /** 服务器配置里一条链最长几格（两台的距离必须小于它）。 */
    int maxLength();

    /** 服务器配置里一台链条输送机最多连几条。 */
    int maxConnections();

    /**
     * 手上锁链记着的接线起点被清掉时，Create 在动作栏说的那句话（当前语言，例如"选区已清除"）。
     * 起点只记在客户端、读不到，清没清掉只能看它说没说这句；读写实现没接上给空串。
     */
    default String selectionClearedText() {
        return "";
    }

    /** 一条连接的连线几何：切出角（挂在环上转到这个角切出去）、链长、起止点（世界坐标，锁链挂着的真实位置）。 */
    record ConnectionGeometry(float tangentAngle, float chainLength, Vec3 start, Vec3 end) {}

    /** 这台对某条连接的连线几何；这台不在了、这条连接没了或还没算出来，给空。 */
    Optional<ConnectionGeometry> connectionGeometry(Level level, BlockPos at, BlockPos relative);
}
