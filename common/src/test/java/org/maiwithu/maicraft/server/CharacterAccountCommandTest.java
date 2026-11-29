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
                "mai bot status", "mai bot wake", "mai bot wake 巡逻", "mai bot sleep", "mai bot sleep force")) {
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
        for (String command : List.of("mai bot status", "mai bot wake", "mai bot sleep")) {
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
}
