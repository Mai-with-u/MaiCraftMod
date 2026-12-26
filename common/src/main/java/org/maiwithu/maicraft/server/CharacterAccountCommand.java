// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.GameProfileCache;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.OnlineState;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SessionSummary;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepMode;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepStatus;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.StatusSnapshot;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeStatus;

/**
 * MaiCraft 白名单与服务端角色运维命令：服主在游戏里或服务器控制台用 /mai 管 MaiCraft 白名单与服务端角色，
 * 不用改配置文件、不用重启服务器。
 *
 * <pre>
 * /mai &lt;玩家&gt;              把这个号加进 MaiCraft 白名单
 * /mai remove &lt;玩家&gt;       移出白名单
 * /mai list                看白名单
 * /mai bot status          查看服务端角色在线态与状态
 * /mai bot wake [原因]     唤醒服务端角色上线
 * /mai bot sleep [force]   让服务端角色休眠下线
 * /mai bot port &lt;端口&gt; [save]  把 HTTP 监听搬到新端口；带 save 才写回配置
 * </pre>
 *
 * <p>要 3 级权限，和原版 /whitelist 一样。改完当场写回服务端配置；这个玩家在线就当场生效：
 * 加进白名单的客户端自动重新握手，移出白名单的服务端链路当场断开。认得出这个号的 UUID（在线或服务器见过）就记 UUID，改名也认；
 * 认不出按名字记。
 * 角色自己发不了 /mai：聊天能力把它和 /maicraft 一起留给人。叫 remove、list、bot 的玩家要按 UUID 加。
 */
public final class CharacterAccountCommand {

    /** 命令名。 */
    public static final String ROOT = "mai";
    /** 要几级权限：和原版 /whitelist 一样，是服主管服务器的那一级。 */
    static final int PERMISSION_LEVEL = 3;

    private CharacterAccountCommand() {}

    /**
     * 登记 /mai（不挂服务端角色控制宿主时，/mai bot 子命令会如实提示服务端角色未启用）。
     *
     * @param accounts         MaiCraft 白名单
     * @param admissionChanged 白名单改了以后，按这个在线玩家此刻准不准入处理他的连接（通知重新握手或断开）
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CharacterAccounts accounts,
                                Consumer<ServerPlayer> admissionChanged) {
        register(dispatcher, accounts, admissionChanged, null);
    }

    /**
     * 登记 /mai 与 /mai bot status|wake|sleep（全部需要 3 级权限）。
     *
     * @param accounts         MaiCraft 白名单
     * @param admissionChanged 白名单改了以后，按这个在线玩家此刻准不准入处理他的连接（通知重新握手或断开）
     * @param botControl       服务端角色控制宿主；为空或未启用时，/mai bot 子命令如实提示未启用
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CharacterAccounts accounts,
                                Consumer<ServerPlayer> admissionChanged, ServerBotControlHost botControl) {
        // /mai 下的白名单管理与 /mai bot 运维子命令共用 3 级管理员权限门槛。
        dispatcher.register(Commands.literal(ROOT)
                .requires(source -> source.hasPermission(PERMISSION_LEVEL))
                .then(Commands.literal("list").executes(context -> list(context.getSource(), accounts)))
                .then(Commands.literal("remove")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                        listedNames(context.getSource().getServer(), accounts), builder))
                                .executes(context -> remove(context, accounts, admissionChanged))))
                .then(Commands.literal("bot")
                        .then(Commands.literal("status").executes(context -> botStatus(context.getSource(), botControl)))
                        .then(Commands.literal("wake")
                                .executes(context -> botWake(context.getSource(), botControl, "服主命令唤醒"))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(context -> botWake(context.getSource(), botControl,
                                                StringArgumentType.getString(context, "reason")))))
                        .then(Commands.literal("sleep")
                                .executes(context -> botSleep(context.getSource(), botControl, SleepMode.GRACEFUL))
                                .then(Commands.literal("graceful")
                                        .executes(context -> botSleep(context.getSource(), botControl, SleepMode.GRACEFUL)))
                                .then(Commands.literal("force")
                                        .executes(context -> botSleep(context.getSource(), botControl, SleepMode.FORCE))))
                        .then(Commands.literal("port")
                                .then(Commands.argument("port", IntegerArgumentType.integer(0, 65_535))
                                        .executes(context -> botSwitchListeningSocket(context.getSource(), botControl,
                                                IntegerArgumentType.getInteger(context, "port"), false))
                                        .then(Commands.literal("save")
                                                .executes(context -> botSwitchListeningSocket(context.getSource(), botControl,
                                                        IntegerArgumentType.getInteger(context, "port"), true))))))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                context.getSource().getServer().getPlayerNames(), builder))
                        .executes(context -> add(context, accounts, admissionChanged))));
    }

    // 加：认得出 UUID 就记 UUID，认不出按名字记；已经在白名单里就说一声，不重复加。写回配置后，在线的当场重新握手。
    private static int add(CommandContext<CommandSourceStack> context, CharacterAccounts accounts,
                           Consumer<ServerPlayer> admissionChanged) {
        CommandSourceStack source = context.getSource();
        String name = StringArgumentType.getString(context, "player");
        MinecraftServer server = source.getServer();
        ServerPlayer online = server.getPlayerList().getPlayerByName(name);
        UUID id = online != null ? online.getUUID()
                : CharacterAccounts.uuid(name).or(() -> knownId(server, name)).orElse(null);
        String shown = online != null ? online.getGameProfile().getName() : name;
        if (accounts.listed(shown, id)) {
            source.sendSuccess(() -> Component.literal(alreadyListed(shown)), false);
            return 0;
        }
        accounts.add(id != null ? id.toString() : name);
        boolean saved = accounts.save();
        if (online != null) admissionChanged.accept(online);
        source.sendSuccess(() -> Component.literal(added(shown, online != null)), true);
        if (!saved) source.sendFailure(Component.literal("白名单改了，但写不回 config/maicraft-server.json，重启服务器后会丢；看服务器日志"));
        return 1;
    }

    // 移出：白名单里按名字或 UUID 对上的都移掉；写回配置后，在线的当场断开服务端链路（他是管理员或主机的照样能用，说一声）。
    private static int remove(CommandContext<CommandSourceStack> context, CharacterAccounts accounts,
                              Consumer<ServerPlayer> admissionChanged) {
        CommandSourceStack source = context.getSource();
        String name = StringArgumentType.getString(context, "player");
        MinecraftServer server = source.getServer();
        ServerPlayer online = server.getPlayerList().getPlayerByName(name);
        UUID id = online != null ? online.getUUID()
                : CharacterAccounts.uuid(name).or(() -> knownId(server, name)).orElse(null);
        List<String> removedEntries = accounts.remove(name, id);
        if (removedEntries.isEmpty()) {
            source.sendFailure(Component.literal(notListed(name)));
            return 0;
        }
        boolean saved = accounts.save();
        boolean onlineHere = online != null;
        // 管理员与主机不在名单也能用：先算成普通值，反馈句在发送时才组织。
        boolean allowedOutside = onlineHere && (CharacterAccounts.host(online) || CharacterAccounts.operator(online));
        if (online != null) admissionChanged.accept(online);
        source.sendSuccess(() -> Component.literal(removed(name, onlineHere, allowedOutside)), true);
        if (!saved) source.sendFailure(Component.literal("白名单改了，但写不回 config/maicraft-server.json，重启服务器后会丢；看服务器日志"));
        return removedEntries.size();
    }

    // 看白名单：按 UUID 记的认得出名字就写名字；服务器管理员与主机不用写也能用，顺带说一句。
    private static int list(CommandSourceStack source, CharacterAccounts accounts) {
        List<String> shown = listedNames(source.getServer(), accounts);
        source.sendSuccess(() -> Component.literal(listing(shown)), false);
        return shown.size();
    }

    // 反馈句在这里组织成文字，输入都是普通值，离线测试直接核文案；命令执行只负责查现场、写配置、发送。
    /** 已经在白名单里：说一声，不重复加。 */
    static String alreadyListed(String name) { return name + " 已经在 MaiCraft 白名单里了"; }
    /** 加进白名单的反馈：在线的客户端当场重新握手，不在线的下次进服生效。 */
    static String added(String name, boolean online) {
        return "已把 " + name + " 加进 MaiCraft 白名单"
                + (online ? "，他在线，装着 MaiCraft 的客户端会当场重新握手" : "，他下次进服就能用 MaiCraft 服务端链路");
    }
    /** 白名单里没有这个名字：撤不成。 */
    static String notListed(String name) { return "MaiCraft 白名单里没有 " + name; }
    /** 移出白名单的反馈：在线的链路当场断开，管理员与主机不在名单也能用，说一声。 */
    static String removed(String name, boolean online, boolean worksWithoutListing) {
        if (!online) return "已把 " + name + " 移出 MaiCraft 白名单";
        return "已把 " + name + " 移出 MaiCraft 白名单"
                + (worksWithoutListing ? "；不过他是服务器管理员（或主机），不在白名单也能用" : "，他的 MaiCraft 服务端链路当场断开");
    }
    /** 看白名单的整句反馈：名单内容加一句管理员与主机的说明。 */
    static String listing(List<String> names) {
        String body = names.isEmpty() ? "MaiCraft 白名单是空的" : "MaiCraft 白名单（" + names.size() + " 个）：" + String.join("、", names);
        return body + "；服务器管理员和单人、局域网的主机不用写也能用";
    }

    // 白名单里每一项给人看的写法：按 UUID 记的，在线或服务器见过就写名字，认不出就写 UUID。
    private static List<String> listedNames(MinecraftServer server, CharacterAccounts accounts) {
        List<String> names = new ArrayList<>();
        for (String entry : accounts.entries()) {
            Optional<UUID> id = CharacterAccounts.uuid(entry);
            names.add(id.flatMap(uuid -> knownName(server, uuid)).orElse(entry));
        }
        return names;
    }

    private static Optional<String> knownName(MinecraftServer server, UUID id) {
        ServerPlayer online = server.getPlayerList().getPlayer(id);
        if (online != null) return Optional.of(online.getGameProfile().getName());
        GameProfileCache profiles = server.getProfileCache();
        return profiles == null ? Optional.empty() : profiles.get(id).map(GameProfile::getName);
    }

    private static Optional<UUID> knownId(MinecraftServer server, String name) {
        GameProfileCache profiles = server.getProfileCache();
        return profiles == null ? Optional.empty() : profiles.get(name).map(GameProfile::getId);
    }

    // 查看服务端角色状态：未启用时如实提示，不假装在线或报错崩溃。
    private static int botStatus(CommandSourceStack source, ServerBotControlHost botControl) {
        if (!requireEnabledBot(source, botControl)) return 0;
        StatusSnapshot snapshot = botControl.status();
        StringBuilder message = new StringBuilder("服务端角色状态：").append(describeOnlineState(snapshot.onlineState()));
        if (snapshot.dimension() != null && snapshot.position() != null) {
            message.append(String.format(Locale.ROOT, "，位置 %s (%.1f, %.1f, %.1f)",
                    snapshot.dimension(), snapshot.position().x(), snapshot.position().y(), snapshot.position().z()));
        }
        if (snapshot.activeGoalSummary() != null && !snapshot.activeGoalSummary().isBlank()) {
            message.append("，当前目标：").append(snapshot.activeGoalSummary());
        }
        message.append(String.format(Locale.ROOT, "，当前 TPS %.1f", snapshot.currentTps()));
        source.sendSuccess(() -> Component.literal(message.toString()), false);
        return 1;
    }

    // 服主手动唤醒服务端角色：未启用或被在线态/安全策略拒绝时如实回报原因。
    private static int botWake(CommandSourceStack source, ServerBotControlHost botControl, String reason) {
        if (!requireEnabledBot(source, botControl)) return 0;
        WakeResult result = botControl.wake(new WakeRequest(reason, null, null));
        if (result.status() == WakeStatus.WOKEN || result.status() == WakeStatus.ALREADY_ONLINE) {
            String detail = result.message().isEmpty()
                    ? (result.status() == WakeStatus.ALREADY_ONLINE ? "服务端角色已经在线" : "已唤醒服务端角色上线")
                    : result.message();
            source.sendSuccess(() -> Component.literal(detail), true);
            return 1;
        }
        String detail = result.message().isEmpty() ? "未能唤醒服务端角色：" + result.status().name() : result.message();
        source.sendFailure(Component.literal(detail));
        return 0;
    }

    // 服主手动让服务端角色休眠下线：支持温和收尾与强制下线两种方式。
    private static int botSleep(CommandSourceStack source, ServerBotControlHost botControl, SleepMode mode) {
        if (!requireEnabledBot(source, botControl)) return 0;
        SleepResult result = botControl.sleep(new SleepRequest(mode, "服主命令休眠"));
        if (result.status() == SleepStatus.SLEPT || result.status() == SleepStatus.ALREADY_OFFLINE) {
            StringBuilder text = new StringBuilder(result.message().isEmpty()
                    ? (result.status() == SleepStatus.ALREADY_OFFLINE ? "服务端角色当前本来就不在线" : "已让服务端角色休眠下线")
                    : result.message());
            SessionSummary summary = result.summary();
            if (summary != null) {
                text.append("（完成目标 ").append(summary.completedGoals().size())
                        .append(" 个，变更地标 ").append(summary.changedLandmarks().size())
                        .append(" 处，聊天 ").append(summary.recentChatCount()).append(" 条）");
            }
            String finalMessage = text.toString();
            source.sendSuccess(() -> Component.literal(finalMessage), true);
            return 1;
        }
        String detail = result.message().isEmpty() ? "未能休眠服务端角色：" + result.status().name() : result.message();
        source.sendFailure(Component.literal(detail));
        return 0;
    }

    private static boolean requireEnabledBot(CommandSourceStack source, ServerBotControlHost botControl) {
        if (botControl != null && botControl.isEnabled()) return true;
        source.sendFailure(Component.literal(
                "服务端角色未启用；请在 config/maicraft-server.json 中设置 serverBot.enabled 为 true 后启用"));
        return false;
    }

    // 服主手动搬移监听端口：停旧起新，旧连接当场断开；默认只动本次运行，带 save 才写回配置。
    private static int botSwitchListeningSocket(CommandSourceStack source, ServerBotControlHost botControl,
                               int socketNumber, boolean persist) {
        if (!requireEnabledBot(source, botControl)) return 0;
        ListeningSocketSwitchResult result = botControl.switchListeningSocket(socketNumber, persist);
        if (result.failure() != null) {
            StringBuilder text = new StringBuilder(
                    "搬到端口 " + result.requestedSocketNumber() + " 失败（" + result.failure() + "）");
            if (result.listeningSocketNumber() >= 0) {
                text.append("；已恢复监听原端口 ").append(result.listeningSocketNumber());
            } else if (result.previousSocketNumber() >= 0) {
                text.append("，当前无监听；可用 /mai bot port ")
                        .append(result.previousSocketNumber()).append(" 尝试恢复");
            }
            source.sendFailure(Component.literal(text.toString()));
            if (result.persistFailure() != null) source.sendFailure(Component.literal(result.persistFailure()));
            return 0;
        }
        StringBuilder text = new StringBuilder(
                result.previousSocketNumber() == result.listeningSocketNumber()
                        ? "HTTP 服务已在端口 " + result.listeningSocketNumber() + " 监听，未搬移"
                        : "服务端角色 HTTP 服务已搬到端口 " + result.listeningSocketNumber()
                                + "（/mcp 与 /control/* 同端口）；旧连接已断开，宿主请改连新端口重新初始化");
        if (result.persisted()) text.append("。配置已写回 config/maicraft-server.json");
        String finalMessage = text.toString();
        source.sendSuccess(() -> Component.literal(finalMessage), true);
        if (result.persistFailure() != null) source.sendFailure(Component.literal(result.persistFailure()));
        return 1;
    }

    private static String describeOnlineState(OnlineState state) {
        return switch (state) {
            case OFFLINE -> "离线（OFFLINE）";
            case CLIENT_ONLINE -> "真人客户端在线（CLIENT_ONLINE）";
            case SERVER_BOT_ONLINE -> "服务端角色在线（SERVER_BOT_ONLINE）";
            case HANDING_OVER -> "正在交接（HANDING_OVER）";
        };
    }
}
