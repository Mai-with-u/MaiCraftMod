// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.InMemoryGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.PlayerControlHandover;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.mcp.tool.ExecuteTool;
import org.maiwithu.maicraft.mcp.tool.GameThread;
import org.maiwithu.maicraft.mcp.tool.GoalTool;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;

/**
 * 实际创建三档：从真实 Stores 建能力清单、加载早期版本旧档、重进与禁用。
 * 这里的 MCP 动作选不消费经验的计时查询，只核对接口可调用与关闭/观察档输出一致；
 * 经验改变候选由各领域真实任务链测试证明，不把这条计时查询当作经验驱动证据。
 */
class DecisionModeAssemblyTest {
    private static final UUID PLAYER = new UUID(11, 12);
    private static final String DIM = "minecraft:overworld";
    private static final Situation TRIP = new Situation(Activity.TRAVEL, DIM, "road", "walk");
    private static final String MODE_KEY = "maicraft.experience.mode";

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @TempDir Path temp;

    private static void seedLegacy(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve("state.sqlite");
        try (var store = DocumentStore.persistent(file);
             var seed = new DecisionExperience(store, OfflineCatalog.WORLD_KEY, () -> 1000L,
                     ExperienceMode.APPLY, AttemptLog.NONE)) {
            seed.enter(PLAYER);
            seed.costs().record(TRIP, 100, 400, false);
            seed.flush();
        }
        try (var store = DocumentStore.persistent(file)) {
            var saved = JsonParser.parseString(store.read(DecisionExperience.SCOPE, OfflineCatalog.WORLD_KEY,
                    PLAYER.toString(), DecisionExperience.MAX_BYTES)).getAsJsonObject();
            saved.remove("attempts");
            saved.addProperty("version", 2);
            store.write(DecisionExperience.SCOPE, OfflineCatalog.WORLD_KEY, PLAYER.toString(),
                    saved.toString(), false);
        }
    }

    private static ToolDispatcher mcp(AbilityCatalog.Deps deps) {
        AbilityRegistry registry = AbilityCatalog.create(deps);
        ControlLoop loop = new ControlLoop(List.of());
        GoalRunTable table = new GoalRunTable(registry, new InMemoryGoalRunStore(), (name, pos) -> { }, loop,
                new PlayerControlHandover() {
                    @Override public boolean automationOwnsControls() { return true; }
                    @Override public void requestControl() { }
                });
        GameThread direct = new GameThread() {
            @Override public <T> T call(Function<TickContext, T> work) {
                return work.apply(new TickContext() {
                    @Override public long gameTick() { return 10; }
                    @Override public PlayerContext player() { return null; }
                });
            }
        };
        return new ToolDispatcher(List.of(new ExecuteTool(registry, table, direct), new GoalTool(table, direct)));
    }

    @Test
    void 实际创建按配置档位加载早期旧档重进禁用_同动作计时查询的MCP输出在关闭与观察档一致() throws IOException {
        Map<ExperienceMode, String> outputs = new EnumMap<>(ExperienceMode.class);
        for (ExperienceMode mode : ExperienceMode.values()) {
            Path dir = temp.resolve(mode.name());
            seedLegacy(dir);
            System.setProperty(MODE_KEY, mode.name().toLowerCase(Locale.ROOT));
            try (var exp = new DecisionExperience(new DocumentStore(dir.resolve("state.sqlite")),
                    OfflineCatalog.WORLD_KEY, () -> 1000L)) {
                exp.enter(PLAYER);
                assertEquals(mode, exp.collector().mode(), "配置档位应进入实际创建的经验收集口");
                assertEquals(1, exp.costs().snapshot().size(), "旧倍率模型的读数照常保留");
                assertEquals(0, exp.attempts().size(), "旧档没有扩展尝试时不编造");
                var deps = OfflineCatalog.deps(dir, true, exp);
                assertEquals(exp, deps.stores().experience(), "能力清单拿到的正是这组装好的经验");
                ToolDispatcher tools = mcp(deps);
                JsonObject reply = tools.call("execute",
                        JsonParser.parseString("{\"goal\":{\"ability\":\"timer\",\"operation\":\"list\"}}")
                                .getAsJsonObject());
                assertTrue(reply.get("ok").getAsBoolean(), reply::toString);
                // 各档独立进世界，现场编号本来就不同。先核对它与同一现场的目标列表一致，再比较其余全部输出。
                JsonObject list = new JsonObject();
                list.addProperty("operation", "list");
                JsonObject current = tools.call("goal", list).getAsJsonObject("data");
                String visit = reply.getAsJsonObject("data").remove("play_id").getAsString();
                assertEquals(UUID.fromString(visit).toString(), current.get("play_id").getAsString());
                outputs.put(mode, reply.toString());
                exp.flush();
            } finally {
                System.clearProperty(MODE_KEY);
            }
            // 重进同一份旧档：仍是该档，旧读数还在。
            System.setProperty(MODE_KEY, mode.name().toLowerCase(Locale.ROOT));
            try (var again = new DecisionExperience(new DocumentStore(dir.resolve("state.sqlite")),
                    OfflineCatalog.WORLD_KEY, () -> 2000L, mode, AttemptLog.NONE)) {
                again.enter(PLAYER);
                assertEquals(1, again.costs().snapshot().size());
                assertEquals(0, again.attempts().size());
            } finally {
                System.clearProperty(MODE_KEY);
            }
        }
        assertEquals(outputs.get(ExperienceMode.OFF), outputs.get(ExperienceMode.OBSERVE),
                "同一动作关闭与观察档的 MCP 输出必须完全相同");
        assertTrue(outputs.get(ExperienceMode.APPLY) != null, "正式档实际创建照常能调用 MCP");
        // 禁用：在已跑过的旧档目录上把配置改成 off，新建经验仍读旧档旧倍率，收集口回到关闭。
        System.setProperty(MODE_KEY, "off");
        try (var disabled = new DecisionExperience(new DocumentStore(
                temp.resolve(ExperienceMode.APPLY.name()).resolve("state.sqlite")),
                OfflineCatalog.WORLD_KEY, () -> 1000L)) {
            disabled.enter(PLAYER);
            assertEquals(ExperienceMode.OFF, disabled.collector().mode());
            assertEquals(1, disabled.costs().snapshot().size(), "禁用后旧档的旧倍率读数仍在");
            assertEquals(0, disabled.attempts().size());
        } finally {
            System.clearProperty(MODE_KEY);
        }
    }
}
