// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.deposit.DepositModule;
import org.maiwithu.maicraft.ability.obtain.ObtainAbility;
import org.maiwithu.maicraft.ability.reserve.ReserveAbility;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.engine.StartsAcquisition;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.ReadsRegisteredIds;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.param.ParseResult;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * items 参数三个能力同一种形状：拿东西、预留、存东西对同一种写法（对象数组、item 必填、
 * 写岔的物品 ID 一次报回）给出一致的对错判断，只有第二键的名字与含义各归各。
 */
class ItemsParamShapeAgreementTest {

    /** 替身：登记了火把；logs 标签下有东西；别的都算不存在。 */
    private static final ReadsItemRegistry REGISTRY = new ReadsItemRegistry() {
        @Override public boolean itemExists(String itemId) {
            return itemId.equals("minecraft:torch");
        }

        @Override public boolean tagHasItems(String tagId) {
            return tagId.equals("minecraft:logs");
        }

        @Override public String missing(String itemIdOrTag) {
            return "物品 " + itemIdOrTag + " 不存在";
        }
    };

    /** 替身：不该被调用的拿东西引擎；参数校验漏掉的请求到它手里就报错。 */
    private static final class NoAcquisition implements StartsAcquisition {
        @Override public Action need(ItemRequest request, Permissions permissions,
                ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records) {
            throw new IllegalStateException("参数校验该拦下的请求到了引擎手里");
        }

        @Override public Action needSeveral(List<ItemRequest> requests, Permissions permissions,
                ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records) {
            throw new IllegalStateException("参数校验该拦下的请求到了引擎手里");
        }
    }

    /** 替身：不注册任何方块、实体与药水种类；本测试不用这些键。 */
    private static final ReadsRegisteredIds NO_IDS = new ReadsRegisteredIds() {
        @Override public List<String> ids(IdKind kind) {
            return List.of();
        }

        @Override public List<String> tags(IdKind kind) {
            return List.of();
        }
    };

    private static final TickContext NO_TICK = new TickContext() {
        @Override public long gameTick() {
            return 0;
        }

        @Override public PlayerContext player() {
            throw new IllegalStateException("决定阶段不应碰到角色对象");
        }
    };

    private static StepContext step(Goal goal) {
        return new StepContext() {
            @Override public Goal goal() {
                return goal;
            }

            @Override public int stepIndex() {
                return 0;
            }

            @Override public TickContext tick() {
                return NO_TICK;
            }
        };
    }

    private static BackpackView emptyBackpack() {
        return new BackpackView() {
            @Override public List<BackpackStack> stacks() {
                return List.of();
            }

            @Override public int usedSlots() {
                return 0;
            }

            @Override public int totalSlots() {
                return 36;
            }
        };
    }

    private static AbilityModule obtain() {
        return new ObtainAbility(new NoAcquisition(), List.of(AcquireVia.CRAFT), REGISTRY,
                emptyBackpack(), null, itemId -> Set.of(), NO_IDS);
    }

    private static AbilityModule reserve() {
        return new ReserveAbility(new ReservedItems(new FakeTags(), () -> Map.of()), REGISTRY);
    }

    private static AbilityModule deposit() {
        return new DepositModule(null, null, REGISTRY);
    }

    /** 各能力按自己的参数表解析并决定这一步：参数在游戏里立不住时收场，立得住时跑任务。 */
    private static StepDecision decide(AbilityModule ability, String paramsJson) {
        ParseResult parsed = ability.spec().paramSpecs()
                .parse(JsonParser.parseString(paramsJson).getAsJsonObject());
        assertTrue(parsed.ok(), "参数应能解析：" + parsed.errors());
        Goal goal = Goal.of(ability.spec().id(), null, parsed.params());
        return ability.decide(step(goal));
    }

    /** 同一种对象数组形状（item 写对、第二键写对）三个能力都放行，交给各自的任务。 */
    @Test
    void 同一种对象数组形状三个能力都放行() {
        assertInstanceOf(StepDecision.Run.class,
                decide(obtain(), "{\"items\": [{\"item\": \"minecraft:torch\", \"count\": 3}]}"));
        assertInstanceOf(StepDecision.Run.class,
                decide(reserve(), "{\"items\": [{\"item\": \"minecraft:torch\", \"at_least\": 3}]}"));
        assertInstanceOf(StepDecision.Run.class,
                decide(deposit(), "{\"items\": [{\"item\": \"minecraft:torch\", \"count\": 3}]}"));
    }

    /** 缺 item 的项三个能力都拦下，问题都是参数错误。 */
    @Test
    void 缺item的项三个能力都报参数错误() {
        assertEquals(Problem.Kind.INVALID_PARAMETER,
                assertInstanceOf(StepDecision.Finish.class,
                        decide(obtain(), "{\"items\": [{\"count\": 3}]}")).result().problem().kind());
        assertEquals(Problem.Kind.INVALID_PARAMETER,
                assertInstanceOf(StepDecision.Finish.class,
                        decide(reserve(), "{\"items\": [{}]}")).result().problem().kind());
        assertEquals(Problem.Kind.INVALID_PARAMETER,
                assertInstanceOf(StepDecision.Finish.class,
                        decide(deposit(), "{\"items\": [{\"count\": 3}]}")).result().problem().kind());
    }

    /** 写岔的物品 ID 三个能力都当场报回，说法出自同一份读法。 */
    @Test
    void 写岔的物品ID三个能力都当场报回() {
        StepDecision.Finish obtain = assertInstanceOf(StepDecision.Finish.class,
                decide(obtain(), "{\"items\": [{\"item\": \"minecraft:toch\", \"count\": 1}]}"));
        assertTrue(obtain.result().problem().message().contains("minecraft:toch 不存在"),
                obtain.result().problem().message());
        StepDecision.Finish reserve = assertInstanceOf(StepDecision.Finish.class,
                decide(reserve(), "{\"items\": [{\"item\": \"minecraft:toch\", \"at_least\": 1}]}"));
        assertTrue(reserve.result().problem().message().contains("minecraft:toch 不存在"),
                reserve.result().problem().message());
        StepDecision.Finish deposit = assertInstanceOf(StepDecision.Finish.class,
                decide(deposit(), "{\"items\": [{\"item\": \"minecraft:toch\", \"count\": 1}]}"));
        assertTrue(deposit.result().problem().message().contains("minecraft:toch 不存在"),
                deposit.result().problem().message());
    }

    /** 执行方式各归各：预留只改记忆，存东西与拿东西控制角色——收一份读法不改变三件事的分界。 */
    @Test
    void 执行方式各归各() {
        assertEquals(ExecutionMode.MEMORY_ONLY, reserve().spec().mode());
        assertEquals(ExecutionMode.CONTROLS_PLAYER, deposit().spec().mode());
        assertEquals(ExecutionMode.CONTROLS_PLAYER, obtain().spec().mode());
    }
}
