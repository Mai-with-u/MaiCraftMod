// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.UUID;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;

/**
 * 加载器把客户端事件转交给公共代码的接收端。
 * 加载器入口只做"收到事件 → 调这里一个方法"，不写任何业务；
 * 需要新的客户端事件时，先在这里加方法，再在 Fabric 与 NeoForge 的入口各接一行。
 */
public interface ClientLifecycle {

    /** 客户端启动完成、主线程可以安全访问游戏对象之后调用一次：创建内核与能力，并开放 MCP 入口。 */
    void started();

    /**
     * 把内嵌 MCP 服务搬到新监听端口；persist 为 true 时把最终实际监听的端口写回 config/maicraft.json。
     * 在客户端主线程的命令里调用；旧宿主连接全部断开，宿主需要改连新端口重新初始化。
     */
    ListeningSocketSwitchResult switchListeningSocket(int socketNumber, boolean persist);

    /** 每个客户端刻结束时调用：核对角色控制权、写本刻输入，推进等待中的世界扫描，并推进与服务端的会话。 */
    void tickEnd(Minecraft minecraft);

    /** 原版 HUD 层画完后调用一次，容器界面画完后再调用一次：画调试面板，界面打开时也看得到。 */
    void renderDebugPanel(GuiGraphics graphics);

    /** 世界画完后调用：调试面板的导航路线开关开着时，在世界里画出角色正在走的路线。 */
    void renderWorldOverlay(Camera camera, Matrix4f view, Matrix4f projection);

    /** 客户端即将退出时调用：收尾任务、落盘记忆、关闭 MCP 入口。 */
    void stopping();

    /** 收到服务端 MaiCraft 的信封（欢迎包、请求结果、服务端确认）；解析与处理转交客户端线程。 */
    void serverLinkReceived(Minecraft minecraft, String json);

    /** 玩家离开世界：清掉这台服务器已确认的证据，下一台服务器重新握手。 */
    void serverLinkDisconnected(Minecraft minecraft);

    /**
     * 聊天栏收到玩家说的话（公屏或私聊）。加载器有什么给什么，拿不到的传 null。
     *
     * @param line     聊天栏显示的整行，带发言人名字
     * @param content  不带名字的原话；没有签名的消息拿不到
     * @param senderId 发言人 UUID；没有签名的消息拿不到
     * @param sender   发言人名字；加载器没给时为 null
     * @param chatType 消息类型：公屏、私聊……
     */
    void playerChatReceived(Minecraft minecraft, Component line, Component content, UUID senderId, String sender,
                            ChatType.Bound chatType);

    /** 收到服务器的系统消息；actionBar 为 true 时是动作栏提示，不算聊天。 */
    void systemMessageReceived(Minecraft minecraft, Component message, boolean actionBar);
}
