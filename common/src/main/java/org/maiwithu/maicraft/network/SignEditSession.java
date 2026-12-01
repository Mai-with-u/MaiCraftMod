// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.network;

import java.util.Optional;

import net.minecraft.core.BlockPos;

/**
 * 服务端告示牌编辑会话的跨层只读接缝：
 * 由服务端角色实体在覆写 {@code openTextEdit} 时记录当前打开的告示牌位置与正反面，
 * 供游戏接口层的告示牌编辑入口读取并按原版服务端流程落盘与释放编辑锁，保持游戏接口层与服务端层单向隔离。
 */
public interface SignEditSession {

    /** 当前打开的告示牌位置与编辑面（正面或背面）。 */
    record Target(BlockPos pos, boolean frontSide) {
        public Target {
            pos = pos.immutable();
        }
    }

    /** 读取当前仍有效的告示牌编辑目标；未在编辑、离场、切维度或走远时返回空。 */
    Optional<Target> activeSignEdit();

    /** 结束并清理当前告示牌编辑会话记录。 */
    void clearSignEdit();
}
