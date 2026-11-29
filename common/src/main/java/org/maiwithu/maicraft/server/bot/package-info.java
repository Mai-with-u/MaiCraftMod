// SPDX-License-Identifier: GPL-3.0-only
/**
 * 纯服务端模式下的服务端角色本体、环回连接、移动与视角缓冲及在线态生命周期协调。
 *
 * <p>服务端角色继承原版 {@code ServerPlayer}，复用配置的角色 UUID 与存档，
 * 在服务端每刻按移动输入驱动原版物理与动画同步，并在同 UUID 真人客户端登录时原子交接。
 * 本包不依赖任何客户端包。
 */
package org.maiwithu.maicraft.server.bot;
