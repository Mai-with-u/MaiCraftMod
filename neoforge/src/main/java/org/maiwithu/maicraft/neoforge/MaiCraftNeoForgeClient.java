// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge;

import com.google.gson.JsonObject;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.maiwithu.maicraft.bootstrap.Bootstrap;
import org.maiwithu.maicraft.bootstrap.ClientLifecycle;
import org.maiwithu.maicraft.bootstrap.MaiCraftClientCommands;
import org.maiwithu.maicraft.game.ClientHooks;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.game.serverlink.LinkTransport;
import org.maiwithu.maicraft.network.MaiCraftPayload;
import org.maiwithu.maicraft.neoforge.compat.ClientCompatCatalog;

/**
 * NeoForge 的客户端入口：dist=CLIENT 限定它只在客户端加载，只把客户端事件转给公共代码，不写业务。
 * 新增客户端事件时，先在 {@link ClientLifecycle} 加方法，再在这里和 Fabric 入口各接一行。
 */
@Mod(value = ModIdentity.MOD_ID, dist = Dist.CLIENT)
public final class MaiCraftNeoForgeClient {
    private final ClientLifecycle client;

    public MaiCraftNeoForgeClient(IEventBus modBus) {
        // 与服务端 MaiCraft 的发送通道；接收由公共入口的载荷登记转给 NeoForgeClientLink 再到这里。
        client = Bootstrap.startClient(new NeoForgeLoaderEnvironment(), new LinkTransport() {
            @Override public boolean available() {
                var connection = Minecraft.getInstance().getConnection();
                return connection != null && connection.hasChannel(MaiCraftPayload.TYPE);
            }
            @Override public void send(JsonObject envelope) {
                PacketDistributor.sendToServer(MaiCraftPayload.of(envelope));
            }
        }, ClientCompatCatalog.mods());
        // 客户端准备完成后创建内核与能力 -> 每刻结束推进角色当前的任务与会话 -> 退出前收尾。
        modBus.addListener(this::onClientSetup);
        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        NeoForge.EVENT_BUS.addListener(this::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(this::onGameShuttingDown);
        NeoForge.EVENT_BUS.addListener(this::onChatReceived);
        NeoForge.EVENT_BUS.addListener(this::onHudRendered);
        NeoForge.EVENT_BUS.addListener(this::onScreenRendered);
        NeoForge.EVENT_BUS.addListener(this::onLevelRendered);
        NeoForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
    }

    // /maicraft 本地命令（搬移内嵌 MCP 监听端口）：命令树公共、源类型按加载器挂；反馈出口写聊天栏。
    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(MaiCraftClientCommands.rootNode(client,
                line -> Minecraft.getInstance().gui.getChat().addMessage(line)));
    }

    // 调试面板画在原版 HUD 层之上；容器界面打开时界面每帧画完后再补画一次，调试界面流程时也看得到。
    private void onHudRendered(RenderGuiEvent.Post event) {
        client.renderDebugPanel(event.getGuiGraphics());
    }

    // 界面每帧画完（Post 对每个屏幕都发，含不调 super 的第三方界面）后：记下画过的界面给菜单可见性，
    // 再补画调试面板，调试界面流程时也看得到。
    private void onScreenRendered(ScreenEvent.Render.Post event) {
        ClientHooks.rendered(event.getScreen());
        client.renderDebugPanel(event.getGuiGraphics());
    }

    // 世界整个画完（AFTER_LEVEL）后画导航路线（路线开关开着时）。
    private void onLevelRendered(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            client.renderWorldOverlay(event.getCamera(), event.getModelViewMatrix(), event.getProjectionMatrix());
        }
    }

    // 创建工作排到客户端主线程的工作队列，保证访问游戏对象时在正确的线程上。
    private void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            client.started();
            NeoForgeClientLink.install(client);
        });
    }

    private void onClientTick(ClientTickEvent.Post event) {
        client.tickEnd(Minecraft.getInstance());
    }

    private void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        client.serverLinkDisconnected(Minecraft.getInstance());
    }

    private void onGameShuttingDown(GameShuttingDownEvent event) {
        client.stopping();
    }

    // 聊天栏收到的消息分三种：系统消息、有签名的玩家消息（带原话与 UUID）、没签名的玩家消息（只有整行），有什么给什么。
    private void onChatReceived(ClientChatReceivedEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (event instanceof ClientChatReceivedEvent.System system) {
            client.systemMessageReceived(minecraft, system.getMessage(), system.isOverlay());
        } else if (event instanceof ClientChatReceivedEvent.Player player) {
            client.playerChatReceived(minecraft, player.getMessage(), player.getPlayerChatMessage().decoratedContent(),
                    player.getSender(), null, player.getBoundChatType());
        } else {
            client.playerChatReceived(minecraft, event.getMessage(), null, null, null, event.getBoundChatType());
        }
    }
}

/** 公共入口与客户端入口之间的接口：两个入口是各自加载的实例，服务端发来的信封从这里转给客户端部分。 */
final class NeoForgeClientLink {
    private static final AtomicReference<ClientLifecycle> CLIENT = new AtomicReference<>();

    private NeoForgeClientLink() {}

    static void install(ClientLifecycle client) { CLIENT.set(client); }

    static void received(String json) {
        var client = CLIENT.get();
        if (client != null) client.serverLinkReceived(Minecraft.getInstance(), json);
    }
}
