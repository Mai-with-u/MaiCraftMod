// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;

/**
 * 读机械动力挂锁链滑行的读法：角色此刻挂没挂在锁链上（挂在哪台、哪条连接）、准星逐刻选中了哪段锁链、
 * 手里的东西能不能挂锁链（Create 的 chain_rideable 标签，内容就是扳手一类）。
 * 这些状态全在 Create 客户端的公开静态字段上，滑行逻辑只在客户端存在；只用 Minecraft 与 Java 的类型，
 * 读取实现在 NeoForge 模块里，测试里用替身。
 */
public interface CreateChainRiding {

    /** 这个环境读得到这些状态吗：纯服务端没有 Create 的客户端滑行状态，整个方式不登记。 */
    boolean readable();

    /** 角色此刻挂在锁链上吗：挂在哪台传动轮、哪条连接（挂在环上时没有连接）；没挂给空。 */
    Optional<Hang> riding();

    /** 准星此刻对着的锁链段：Create 客户端逐刻用视线选中（哪台、哪条连接——环上没有）；没对着给空。 */
    Optional<Hang> selected();

    /** 手里拿着的（主手或副手）能不能挂锁链；读不到按不能挂。 */
    boolean holdsRideable(Player player);

    /**
     * 重算这些传动轮的锁链形状，续期 Create 客户端的选中缓存：选中射线只对着这份缓存做，
     * 缓存过期时准星什么都选不到（实例装的懒惰刻优化会压掉 Create 自己的缓存刷新）。
     * 只在本机重算，不改世界；纯服务端没有这份缓存，什么都不做。
     */
    default void refreshSelectionCache(List<BlockPos> conveyors) {}

    /** 挂乘或选中的状态：哪台传动轮、哪条连接（环上没有连接）。 */
    record Hang(BlockPos conveyor, BlockPos connection) {}
}
