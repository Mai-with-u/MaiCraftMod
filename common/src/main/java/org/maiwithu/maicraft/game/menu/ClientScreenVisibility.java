// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import net.minecraft.client.Minecraft;

/** 仅客户端使用的屏幕关闭检查：惰性隔离客户端类引用，防止纯服务端路径触发类加载失败。 */
final class ClientScreenVisibility {

    private ClientScreenVisibility() {}

    /** 当前客户端是否已经没有打开任何屏幕界面。 */
    static boolean isScreenClosed() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null || minecraft.screen == null;
    }
}
