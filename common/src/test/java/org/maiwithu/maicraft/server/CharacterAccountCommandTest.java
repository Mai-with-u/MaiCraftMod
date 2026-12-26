// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.Coordinates;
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
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;

/** /mai 的写法与门槛：加、撤、看与 /mai bot 子命令全部要求 3 级权限；未启用服务端角色时如实提示。 */
class CharacterAccountCommandTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static CommandSourceStack source(int permission) {
        return source(permission, new ArrayList<>());
    }

    private static CommandSourceStack source(int permission, List<String> feedback) {
        CommandSource sink = new CommandSource() {
            @Override public void sendSystemMessage(Component message) {
                feedback.add(message.getString());
            }

            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        return new CommandSourceStack(sink, Vec3.ZERO, Vec2.ZERO, null, permission, "test",
                Component.literal("test"), null, null);
    }

    private static boolean parses(CommandDispatcher<CommandSourceStack> dispatcher, String command, int permission) {
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(command, source(permission));
        return parsed.getExceptions().isEmpty() && !parsed.getReader().canRead()
                && parsed.getContext().getCommand() != null;
    }

    @Test
    void 三级权限能敲加撤看与机器人子命令_两级以下敲不了() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CharacterAccountCommand.register(dispatcher, new CharacterAccounts(List.of()), player -> { });
        for (String command : List.of("mai Character01", "mai remove Character01", "mai list",
                "mai bot status", "mai bot wake", "mai bot wake 巡逻", "mai bot sleep", "mai bot sleep force",
                "mai bot port 8790", "mai bot port 8790 save")) {
            assertTrue(parses(dispatcher, command, 3), command);
            assertFalse(parses(dispatcher, command, 2), "两级管理员不能执行：" + command);
            assertFalse(parses(dispatcher, command, 0), "普通玩家不能执行：" + command);
        }
        assertFalse(parses(dispatcher, "mai remove", 3), "撤要说撤谁");
    }

    @Test
    void 未启用服务端角色时执行机器人命令会如实提示() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CharacterAccountCommand.register(dispatcher, new CharacterAccounts(List.of()), player -> { });
        for (String command : List.of("mai bot status", "mai bot wake", "mai bot sleep", "mai bot port 8790")) {
            List<String> feedback = new ArrayList<>();
            int result = dispatcher.execute(command, source(3, feedback));
            assertEquals(0, result, command);
            assertFalse(feedback.isEmpty());
            assertTrue(feedback.getFirst().contains("未启用"), feedback.getFirst());
        }
    }

    @Test
    void 启用服务端角色时可正常查询状态唤醒与休眠() throws Exception {
        List<SleepMode> sleepModes = new ArrayList<>();
        ServerBotControlHost host = new ServerBotControlHost() {
            private OnlineState state = OnlineState.OFFLINE;
            private ServerBotGuardrail guardrail = ServerBotGuardrail.defaults();

            @Override public boolean isEnabled() { return true; }

            @Override public StatusSnapshot status() {
                return new StatusSnapshot(state, "world-1", "minecraft:overworld",
                        new Coordinates(10.5, 64.0, -5.5), "巡逻基地", 19.8,
                        Instant.parse("2026-11-29T04:00:00Z"), Instant.parse("2026-11-29T04:05:00Z"),
                        3600L, 1200L, guardrail);
            }

            @Override public WakeResult wake(WakeRequest request) {
                state = OnlineState.SERVER_BOT_ONLINE;
                return new WakeResult(WakeStatus.WOKEN, "已唤醒服务端角色：" + request.reason(), status(), 3600, 1800);
            }

            @Override public SleepResult sleep(SleepRequest request) {
                sleepModes.add(request.mode());
                state = OnlineState.OFFLINE;
                SessionSummary summary = new SessionSummary(
                        Instant.parse("2026-11-29T04:00:00Z"), Instant.parse("2026-11-29T04:10:00Z"),
                        request.reason(), List.of("整理仓库"), List.of("仓库"), List.of(), 4);
                return new SleepResult(SleepStatus.SLEPT, "已休眠", summary);
            }

            @Override public ServerBotGuardrail guardrail() { return guardrail; }

            @Override public ServerBotGuardrail updateGuardrail(ServerBotGuardrail next) {
                guardrail = next;
                return guardrail;
            }

            @Override public ListeningSocketSwitchResult switchListeningSocket(int socketNumber, boolean persist) {
                return ListeningSocketSwitchResult.unchanged(socketNumber, socketNumber);
            }
        };

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CharacterAccountCommand.register(dispatcher, new CharacterAccounts(List.of()), player -> { }, host);

        List<String> wakeFeedback = new ArrayList<>();
        assertEquals(1, dispatcher.execute("mai bot wake 巡逻仓库", source(3, wakeFeedback)));
        assertTrue(wakeFeedback.getFirst().contains("巡逻仓库"));

        List<String> statusFeedback = new ArrayList<>();
        assertEquals(1, dispatcher.execute("mai bot status", source(3, statusFeedback)));
        assertTrue(statusFeedback.getFirst().contains("SERVER_BOT_ONLINE"));
        assertTrue(statusFeedback.getFirst().contains("巡逻基地"));

        List<String> sleepFeedback = new ArrayList<>();
        assertEquals(1, dispatcher.execute("mai bot sleep force", source(3, sleepFeedback)));
        assertEquals(List.of(SleepMode.FORCE), sleepModes);
        assertTrue(sleepFeedback.getFirst().contains("完成目标 1 个"));
    }

    @Test
    void 加撤看的反馈用白名单说法并说清当场效果() {
        // 离线 execute 走不到真实服务器，反馈句提成纯函数后直接核文案；在线与不在线、管理员与普通玩家各说各话。
        assertEquals("Character01 已经在 MaiCraft 白名单里了",
                CharacterAccountCommand.alreadyListed("Character01"));
        assertEquals("已把 Character01 加进 MaiCraft 白名单，他在线，装着 MaiCraft 的客户端会当场重新握手",
                CharacterAccountCommand.added("Character01", true));
        assertEquals("已把 Character01 加进 MaiCraft 白名单，他下次进服就能用 MaiCraft 服务端链路",
                CharacterAccountCommand.added("Character01", false));
        assertEquals("MaiCraft 白名单里没有 Character01",
                CharacterAccountCommand.notListed("Character01"));
        assertEquals("已把 Character01 移出 MaiCraft 白名单，他的 MaiCraft 服务端链路当场断开",
                CharacterAccountCommand.removed("Character01", true, false));
        assertEquals("已把 Character01 移出 MaiCraft 白名单；不过他是服务器管理员（或主机），不在白名单也能用",
                CharacterAccountCommand.removed("Character01", true, true));
        assertEquals("已把 Character01 移出 MaiCraft 白名单",
                CharacterAccountCommand.removed("Character01", false, false));
        assertEquals("MaiCraft 白名单（2 个）：Character01、Character02；服务器管理员和单人、局域网的主机不用写也能用",
                CharacterAccountCommand.listing(List.of("Character01", "Character02")));
        assertEquals("MaiCraft 白名单是空的；服务器管理员和单人、局域网的主机不用写也能用",
                CharacterAccountCommand.listing(List.of()));
    }

    @Test
    void 端口搬移命令把现场如实报回并按需写回() throws Exception {
        record SwitchCall(int socketNumber, boolean persist) {}
        List<SwitchCall> calls = new ArrayList<>();
        ServerBotControlHost host = new ServerBotControlHost() {
            @Override public boolean isEnabled() { return true; }

            @Override public StatusSnapshot status() { throw new UnsupportedOperationException(); }

            @Override public WakeResult wake(WakeRequest request) { throw new UnsupportedOperationException(); }

            @Override public SleepResult sleep(SleepRequest request) { throw new UnsupportedOperationException(); }

            @Override public ServerBotGuardrail guardrail() { throw new UnsupportedOperationException(); }

            @Override public ServerBotGuardrail updateGuardrail(ServerBotGuardrail next) {
                throw new UnsupportedOperationException();
            }

            @Override public ListeningSocketSwitchResult switchListeningSocket(int socketNumber, boolean persist) {
                calls.add(new SwitchCall(socketNumber, persist));
                // 第一次成功搬到 8790 并写回配置；第二次模拟新端口起不来、已回退原端口的现场。
                return calls.size() == 1
                        ? ListeningSocketSwitchResult.moved(8790, 8767, 8790).withPersisted()
                        : ListeningSocketSwitchResult.failed(8791, 8790, 8790, "端口被占");
            }
        };

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CharacterAccountCommand.register(dispatcher, new CharacterAccounts(List.of()), player -> { }, host);

        List<String> movedFeedback = new ArrayList<>();
        assertEquals(1, dispatcher.execute("mai bot port 8790 save", source(3, movedFeedback)));
        assertEquals(List.of(new SwitchCall(8790, true)), calls);
        assertTrue(movedFeedback.getFirst().contains("8790"), movedFeedback.getFirst());
        assertTrue(movedFeedback.getFirst().contains("写回"), movedFeedback.getFirst());

        List<String> failedFeedback = new ArrayList<>();
        assertEquals(0, dispatcher.execute("mai bot port 8791", source(3, failedFeedback)));
        assertTrue(failedFeedback.getFirst().contains("失败"), failedFeedback.getFirst());
        assertTrue(failedFeedback.getFirst().contains("已恢复监听原端口 8790"), failedFeedback.getFirst());
    }
}
