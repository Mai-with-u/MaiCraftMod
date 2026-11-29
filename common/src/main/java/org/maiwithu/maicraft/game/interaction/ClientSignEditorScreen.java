// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;

/** 仅客户端使用的告示牌编辑屏检查：惰性隔离客户端类引用，防止纯服务端路径触发类加载失败。 */
final class ClientSignEditorScreen {

    private ClientSignEditorScreen() {}

    /** 当前客户端画面是否已经打开了告示牌编辑界面。 */
    static boolean isOpen() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.screen instanceof AbstractSignEditScreen;
    }
}
