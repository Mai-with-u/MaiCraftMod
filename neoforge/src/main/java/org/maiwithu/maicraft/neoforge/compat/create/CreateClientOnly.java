// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import com.simibubi.create.CreateClient;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/**
 * 机械动力客户端侧专用隔离类：集中持有 {@link Minecraft} 与 {@link CreateClient} 的静态引用，
 * 仅在物理客户端环境下经外层环境守卫后按需加载，保证专用服务端 JVM 绝不触发客户端类加载。
 */
final class CreateClientOnly {

    private CreateClientOnly() {
    }

    /** 返回当前本地客户端玩家；未进入世界时为空。 */
    static Player currentPlayer() {
        return Minecraft.getInstance().player;
    }

    /** 返回当前本地客户端世界；未进入世界时为空。 */
    static Level currentLevel() {
        return Minecraft.getInstance().level;
    }

    /** 判断当前是否运行在单人内置服务端环境。 */
    static boolean hasSingleplayerServer() {
        return Minecraft.getInstance().hasSingleplayerServer();
    }

    /** 按客户端蓝图上传器发起一次新的蓝图文件分片上传。 */
    static void startNewUpload(String file) {
        CreateClient.SCHEMATIC_SENDER.startNewUpload(file);
    }
}
