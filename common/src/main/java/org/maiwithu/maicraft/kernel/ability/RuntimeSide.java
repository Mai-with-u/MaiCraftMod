// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

/**
 * 能力支持的运行环境：区分双端通用能力与仅客户端可用能力。
 *
 * <p>默认情况下能力都是 {@link #BOTH}，客户端模式与纯服务端模式均可启用；
 * 仅强依赖第一人称画面、客户端渲染或客户端专属界面的能力显式标为 {@link #CLIENT_ONLY}。
 */
public enum RuntimeSide {
    /** 双端通用：直播客户端模式与纯服务端模式均允许登记和执行。 */
    BOTH,
    /** 仅客户端：只在客户端模式启用，纯服务端模式自动跳过登记。 */
    CLIENT_ONLY;

    /** 纯服务端模式是否允许启用该运行环境标记的能力。 */
    public boolean supportsServer() {
        // 只有双端通用能力允许在纯服务端模式下登记并供角色执行。
        return this == BOTH;
    }
}
