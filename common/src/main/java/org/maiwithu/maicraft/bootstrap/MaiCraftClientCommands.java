// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;

/**
 * 客户端本地命令 {@code /maicraft port <端口> [save]}：把内嵌 MCP 服务搬到新端口，留给人在聊天栏操作；
 * 角色发不了它——聊天能力把 maicraft 根名连同 /mai 一起留给人。两个加载器的源类型不同，
 * 命令树用泛型源类型写一份各自挂接；反馈经调用方给的出口写聊天栏，本类不摸 Minecraft 单例。
 */
public final class MaiCraftClientCommands {

    /** 命令根名：与服务端 /mai 是两个不同的字面量，单机同挂两棵命令树也不冲突。 */
    public static final String ROOT = "maicraft";

    private MaiCraftClientCommands() {}

    /**
     * 组出 /maicraft port &lt;0-65535&gt; [save] 命令树；Fabric 与 NeoForge 用各自的源类型挂接。
     *
     * @param client   客户端生命周期入口，切换经它触达
     * @param feedback 反馈出口：把一行结论写进聊天栏（由加载器提供，加载器才允许摸 Minecraft）
     */
    public static <S> LiteralArgumentBuilder<S> rootNode(ClientLifecycle client, Consumer<Component> feedback) {
        return LiteralArgumentBuilder.<S>literal(ROOT)
                .then(RequiredArgumentBuilder.<S, Integer>argument("port", IntegerArgumentType.integer(0, 65_535))
                        .executes(context -> switchAndReport(client,
                                IntegerArgumentType.getInteger(context, "port"), false, feedback))
                        .then(LiteralArgumentBuilder.<S>literal("save")
                                .executes(context -> switchAndReport(client,
                                        IntegerArgumentType.getInteger(context, "port"), true, feedback))));
    }

    // 执行切换并把结论写进反馈出口；Brigadier 执行返回值随成败记 1 或 0，结论本身在聊天栏。
    private static int switchAndReport(ClientLifecycle client, int socketNumber, boolean persist,
                                       Consumer<Component> feedback) {
        ListeningSocketSwitchResult result = client.switchListeningSocket(socketNumber, persist);
        feedback.accept(Component.literal("[MaiCraft] " + describe(result)));
        return result.failure() == null ? 1 : 0;
    }

    /** 把切换结果翻译成一句人话：成功带实际端口与让行说明，失败带原因与恢复现场；写回结果接在句尾。 */
    static String describe(ListeningSocketSwitchResult result) {
        StringBuilder text = new StringBuilder();
        if (result.failure() != null) {
            text.append("MCP 搬到端口 ").append(result.requestedSocketNumber())
                    .append(" 失败（").append(result.failure()).append("）");
            if (result.listeningSocketNumber() >= 0) {
                text.append("；已恢复监听原端口 ").append(result.listeningSocketNumber());
            } else {
                text.append("，当前无监听，换一个端口重试 /maicraft port");
            }
        } else if (result.previousSocketNumber() == result.listeningSocketNumber()) {
            text.append("MCP 已在端口 ").append(result.listeningSocketNumber()).append(" 监听，未搬移");
        } else {
            text.append("MCP 已重启于 127.0.0.1:").append(result.listeningSocketNumber()).append("/mcp");
            // 指定端口被占时落到下一个端口（客户端沿用启动时的让行），要点名说出来，别让宿主对着旧配置发呆。
            if (result.requestedSocketNumber() != result.listeningSocketNumber()) {
                text.append("（端口 ").append(result.requestedSocketNumber()).append(" 被占，已让行）");
            }
            text.append("；旧连接已断开，AI 客户端请改连此地址重新初始化");
        }
        if (result.persisted()) text.append("。已写回 config/maicraft.json");
        if (result.persistFailure() != null) text.append("。").append(result.persistFailure());
        return text.toString();
    }
}
