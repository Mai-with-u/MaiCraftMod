// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.fabric;

import com.google.gson.JsonObject;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import org.maiwithu.maicraft.bootstrap.Bootstrap;
import org.maiwithu.maicraft.bootstrap.ClientLifecycle;
import org.maiwithu.maicraft.bootstrap.MaiCraftClientCommands;
import org.maiwithu.maicraft.game.ClientHooks;
import org.maiwithu.maicraft.game.serverlink.LinkTransport;
import org.maiwithu.maicraft.network.MaiCraftPayload;
import java.util.List;

/**
 * Fabric 的客户端入口：只把客户端事件转给公共代码，不写业务。
 * 新增客户端事件时，先在 {@link ClientLifecycle} 加方法，再在这里和 NeoForge 入口各接一行。
 */
public final class MaiCraftFabricClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        // 与服务端 MaiCraft 的发送通道；服务端发来的信封由下面的全局接收器转给客户端部分。
        // Fabric 一侧暂时没有联动模组，联动清单传空。
        ClientLifecycle client = Bootstrap.startClient(new FabricLoaderEnvironment(), new LinkTransport() {
            @Override public boolean available() { return ClientPlayNetworking.canSend(MaiCraftPayload.TYPE); }
            @Override public void send(JsonObject envelope) { ClientPlayNetworking.send(MaiCraftPayload.of(envelope)); }
        }, List.of());
        ClientLifecycleEvents.CLIENT_STARTED.register(minecraft -> client.started());
        ClientTickEvents.END_CLIENT_TICK.register(client::tickEnd);
        ClientLifecycleEvents.CLIENT_STOPPING.register(minecraft -> client.stopping());
        // /maicraft 本地命令（搬移内嵌 MCP 监听端口）：命令树公共、源类型按加载器挂；反馈出口写聊天栏。
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(MaiCraftClientCommands.rootNode(client,
                        line -> Minecraft.getInstance().gui.getChat().addMessage(line))));
        ClientPlayNetworking.registerGlobalReceiver(MaiCraftPayload.TYPE, (payload, context) ->
                client.serverLinkReceived(Minecraft.getInstance(), payload.json()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, minecraft) ->
                client.serverLinkDisconnected(minecraft));
        // 聊天栏收到的消息：玩家说的话（有签名的带原话与 UUID，没签名的只有整行）与系统消息，有什么给什么。
        ClientReceiveMessageEvents.CHAT.register((message, signedMessage, sender, chatType, receivedAt) ->
                client.playerChatReceived(Minecraft.getInstance(), message,
                        signedMessage == null ? null : signedMessage.decoratedContent(),
                        sender != null ? sender.getId() : signedMessage == null ? null : signedMessage.sender(),
                        sender == null ? null : sender.getName(), chatType));
        ClientReceiveMessageEvents.GAME.register((message, actionBar) ->
                client.systemMessageReceived(Minecraft.getInstance(), message, actionBar));
        // 调试面板画在原版 HUD 层之上；容器界面打开时界面每帧画完后再补画一次，调试界面流程时也看得到。
        HudRenderCallback.EVENT.register((graphics, tickCounter) -> client.renderDebugPanel(graphics));
        // 界面每帧画完（afterRender 对每个屏幕都发，含不调 super 的第三方界面）后：记下画过的界面
        // 给菜单可见性，再补画调试面板，调试界面流程时也看得到。
        ScreenEvents.AFTER_INIT.register((minecraft, screen, width, height) ->
                ScreenEvents.afterRender(screen).register((rendered, graphics, mouseX, mouseY, delta) -> {
                    ClientHooks.rendered(rendered);
                    client.renderDebugPanel(graphics);
                }));
        // 世界画完后画导航路线（路线开关开着时）。
        WorldRenderEvents.END.register(context ->
                client.renderWorldOverlay(context.camera(), context.positionMatrix(), context.projectionMatrix()));
    }
}
