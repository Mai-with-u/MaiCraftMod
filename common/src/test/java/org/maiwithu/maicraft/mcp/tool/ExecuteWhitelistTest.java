// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.perception.looking.LooksAfterReading;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.EventPublishingGoalRunStore;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.InMemoryGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.PlayerControlHandover;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 白名单拒绝态下 execute 的错误语义：控制角色的目标当场回 not_whitelisted，不再下达注定失败的目标；
 * 只改记忆的目标与 dry_run 检查照常，其他链路状态（握手中、服务器没装 mod、已确认）不加拦截。
 */
class ExecuteWhitelistTest {

    private record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() { return null; }
    }

    private final AtomicBoolean whitelistDenied = new AtomicBoolean(false);
    private final ToolDispatcher tools;

    ExecuteWhitelistTest() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        registry.register(ToolTestAbility.use());
        registry.register(ToolTestAbility.remember());
        GoalRunTable table = new GoalRunTable(registry,
                new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), new TaskEventLog()),
                (name, position) -> { }, new ControlLoop(List.of()), new PlayerControlHandover() {
                    @Override public boolean automationOwnsControls() { return true; }
                    @Override public void requestControl() { }
                });
        GameThread direct = new GameThread() {
            @Override public <T> T call(Function<TickContext, T> work) {
                return work.apply(new Tick(1));
            }
        };
        tools = new ToolDispatcher(List.of(new ExecuteTool(registry, table, direct,
                LooksAfterReading.NONE, ReadsLocalizedNames.NONE, whitelistDenied::get)));
    }

    private JsonObject call(String arguments) {
        return tools.call("execute", JsonParser.parseString(arguments).getAsJsonObject());
    }

    @Test
    void 白名单拒绝态下达控制目标当场回not_whitelisted_带定稿说明() {
        whitelistDenied.set(true);
        JsonObject reply = call("{\"goal\": {\"ability\": \"use\", \"purpose\": \"开箱子\"}}");

        assertFalse(reply.get("ok").getAsBoolean(), reply::toString);
        JsonObject error = reply.getAsJsonObject("error");
        assertEquals("not_whitelisted", error.get("code").getAsString());
        assertEquals(ErrorCode.NOT_WHITELISTED.defaultMessage(), error.get("message").getAsString());
        assertTrue(error.get("message").getAsString().contains("/mai <玩家名>"), error.get("message").getAsString());
    }

    @Test
    void 白名单拒绝态下dry_run检查与只改记忆的目标照常_不拦纯本地路径() {
        whitelistDenied.set(true);
        JsonObject dryRun = call("{\"goal\": {\"ability\": \"use\", \"purpose\": \"开箱子\"}, \"dry_run\": true}");
        assertTrue(dryRun.get("ok").getAsBoolean(), dryRun::toString);
        assertTrue(dryRun.getAsJsonObject("data").has("plan_id"), dryRun::toString);

        JsonObject memory = call("{\"goal\": {\"ability\": \"remember\", \"parameters\": {\"name\": \"家\"}}}");
        assertTrue(memory.get("ok").getAsBoolean(), memory::toString);
    }

    @Test
    void 非白名单态下控制目标照常下达() {
        // 握手中、已确认等任何非拒绝态都不拦截：工具照常回 goal_id，请求按各自状态排队或下发。
        whitelistDenied.set(false);
        JsonObject reply = call("{\"goal\": {\"ability\": \"use\", \"purpose\": \"开箱子\"}}");

        assertTrue(reply.get("ok").getAsBoolean(), reply::toString);
        assertTrue(reply.getAsJsonObject("data").has("goal_id"), reply::toString);
    }
}
