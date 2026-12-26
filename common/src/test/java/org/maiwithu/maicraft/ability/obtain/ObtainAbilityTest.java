// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.obtain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.engine.StartsAcquisition;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.ReadsRegisteredIds;
import org.maiwithu.maicraft.game.world.SimilarIds;
import org.maiwithu.maicraft.kernel.ability.EstimateProjection;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.param.ParseResult;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;

/**
 * 拿东西的能力决定：参数在游戏里立不住时一次报全、不进世界；立得住时给出带限定的任务输入。
 * 注册表用替身，不碰游戏。
 */
class ObtainAbilityTest {

    /** 替身：登记了哪些物品与标签全写死在这里。 */
    private record FakeRegistry() implements ReadsItemRegistry {
        @Override public boolean itemExists(String itemId) {
            return itemId.equals("minecraft:torch") || itemId.equals("minecraft:coal") || itemId.equals("minecraft:white_bed");
        }

        @Override public boolean tagHasItems(String tagId) {
            return tagId.equals("minecraft:logs");
        }

        @Override public String missing(String itemIdOrTag) {
            List<String> known = itemIdOrTag.startsWith("#") ? List.of("minecraft:logs")
                    : List.of("minecraft:torch", "minecraft:coal");
            return SimilarIds.missing(itemIdOrTag.startsWith("#") ? "物品标签" : "物品", itemIdOrTag,
                    SimilarIds.closest(known, itemIdOrTag));
        }
    }

    /** 替身：本实例注册了锌矿与石头两种方块、僵尸一种实体、三种药水；掉落线索与药水种类按它分拣。 */
    private record FakeIds() implements ReadsRegisteredIds {
        @Override public List<String> ids(IdKind kind) {
            return switch (kind) {
                case BLOCK -> List.of("create:zinc_ore", "minecraft:stone");
                case ENTITY_TYPE -> List.of("minecraft:zombie");
                case POTION -> List.of("minecraft:fire_resistance", "minecraft:long_fire_resistance", "minecraft:weakness");
                default -> List.of();
            };
        }

        @Override public List<String> tags(IdKind kind) {
            return List.of();
        }
    }

    /** 替身：不该被调用的引擎；被调了就报错，说明校验没拦住。 */
    private record UselessAcquisition() implements StartsAcquisition {
        @Override public Action need(ItemRequest request, Permissions permissions,
                ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records) {
            throw new IllegalStateException("参数校验该拦下的请求到了引擎手里");
        }

        @Override public Action needSeveral(List<ItemRequest> requests, Permissions permissions,
                ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records) {
            throw new IllegalStateException("参数校验该拦下的请求到了引擎手里");
        }
    }

    private ObtainAbility ability() {
        return new ObtainAbility(new UselessAcquisition(),
                List.of(AcquireVia.CRAFT, AcquireVia.SMELT, AcquireVia.CONTAINER,
                        AcquireVia.MINE, AcquireVia.HARVEST, AcquireVia.TRADE),
                new FakeRegistry(), emptyBackpack(), null, itemId -> Set.of(), new FakeIds());
    }

    private StepDecision decide(JsonObject params) {
        ParseResult parsed = ability().spec().paramSpecs().parse(params);
        if (parsed.params() == null) {
            throw new IllegalArgumentException("测试参数没过参数规格：" + parsed.errors());
        }
        Goal goal = Goal.of("maicraft:obtain", null, parsed.params());
        return ability().decide(new StepContext() {
            @Override public Goal goal() {
                return goal;
            }

            @Override public int stepIndex() {
                return 0;
            }

            @Override public TickContext tick() {
                return null;
            }
        });
    }

    @Test
    void 不存在的物品ID进不了世界() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:toch");
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        TaskResult result = finish.result();
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.INVALID_PARAMETER, result.problem().kind());
        assertEquals("物品 minecraft:toch 不存在；你是不是要 minecraft:torch", result.problem().message(),
                "写错的物品带上相近的名字");
    }

    @Test
    void 空标签进不了世界() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "#minecraft:nope");
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        assertEquals(Problem.Kind.INVALID_PARAMETER, finish.result().problem().kind());
        assertTrue(finish.result().problem().message().contains("#minecraft:nope"));

        params.addProperty("item", "#minecraft:log");
        StepDecision.Finish typo = assertInstanceOf(StepDecision.Finish.class, decide(params));
        assertEquals("物品标签 #minecraft:log 不存在；你是不是要 #minecraft:logs", typo.result().problem().message(),
                "标签只和标签比");
    }

    /** 替身：只会估算的引擎，记下这次按什么限定估了哪几样；被要求动手就报错。 */
    private static final class EstimatingAcquisition implements StartsAcquisition {
        List<ItemRequest> estimated;
        ItemAcquisition.Scope scope;

        @Override public Action need(ItemRequest request, Permissions permissions,
                ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records) {
            throw new IllegalStateException("估算不该动手");
        }

        @Override public Action needSeveral(List<ItemRequest> requests, Permissions permissions,
                ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records) {
            throw new IllegalStateException("估算不该动手");
        }

        @Override public GoalEstimate estimate(List<ItemRequest> requests, Permissions permissions,
                ItemAcquisition.Scope scope) {
            this.estimated = requests;
            this.scope = scope;
            return new GoalEstimate(GoalEstimate.Effort.NEARBY, "minecraft:torch ×8", "自己做", 14.0, 25, List.of(), false);
        }
    }

    private static Goal obtainGoal(ObtainAbility ability, JsonObject params) {
        ParseResult parsed = ability.spec().paramSpecs().parse(params);
        return Goal.of("maicraft:obtain", null, parsed.params());
    }

    @Test
    void 估算_参数写错估成弄不到并写清哪里不对_不问引擎() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:toch");
        ObtainAbility ability = ability();
        GoalEstimate estimate = ability.estimate(obtainGoal(ability, params), null);
        assertEquals(GoalEstimate.Effort.BLOCKED, estimate.effort());
        assertTrue(estimate.how().contains("minecraft:toch 不存在"), estimate.how());
    }

    @Test
    void 估算_按这次的途径距离半径交给引擎估() {
        EstimatingAcquisition acquisition = new EstimatingAcquisition();
        ObtainAbility ability = new ObtainAbility(acquisition, List.of(AcquireVia.CRAFT, AcquireVia.MINE),
                new FakeRegistry(), emptyBackpack(), null, itemId -> Set.of(), new FakeIds());
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        params.addProperty("count", 8);
        params.addProperty("via", "craft");
        params.addProperty("max_distance", 40);

        GoalEstimate estimate = ability.estimate(obtainGoal(ability, params), null);

        assertEquals(GoalEstimate.Effort.NEARBY, estimate.effort());
        assertEquals("minecraft:torch", acquisition.estimated.getFirst().wanted().specifier());
        assertEquals(8, acquisition.estimated.getFirst().count());
        assertEquals(Set.of("craft"), acquisition.scope.vias());
        assertEquals(Double.valueOf(40), acquisition.scope.maxDistanceBlocks());
    }

    @Test
    void 合法参数给出带限定的任务输入() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        params.addProperty("count", 8);
        params.addProperty("via", "craft");
        params.addProperty("radius", 16);
        params.addProperty("max_distance", 40);
        StepDecision.Run run = assertInstanceOf(StepDecision.Run.class, decide(params));
        ObtainItems input = assertInstanceOf(ObtainItems.class, run.input());
        assertEquals("minecraft:torch", input.requests().getFirst().wanted().specifier());
        assertEquals(8, input.requests().getFirst().count());
        assertEquals(Set.of("craft"), input.scope().vias());
        assertEquals(Double.valueOf(40), input.scope().maxDistanceBlocks());
        assertEquals(Integer.valueOf(16), input.scope().radiusBlocks());
    }

    @Test
    void 点名的配方带进任务输入() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        params.addProperty("recipe", "minecraft:torch");
        StepDecision.Run run = assertInstanceOf(StepDecision.Run.class, decide(params));
        ObtainItems input = assertInstanceOf(ObtainItems.class, run.input());
        assertEquals("minecraft:torch", input.requests().getFirst().recipe());
        assertTrue(input.requests().getFirst().designatesRecipe());
    }

    @Test
    void items与recipe互斥_一次报全() {
        JsonObject params = new JsonObject();
        JsonArray items = new JsonArray();
        JsonObject one = new JsonObject();
        one.addProperty("item", "minecraft:torch");
        items.add(one);
        params.add("items", items);
        params.addProperty("recipe", "minecraft:torch");
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        assertEquals(Problem.Kind.INVALID_PARAMETER, finish.result().problem().kind());
        assertTrue(finish.result().problem().message().contains("recipe"), finish.result().problem().message());
    }

    @Test
    void 没点名配方_任务输入里不指定() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        ObtainItems input = assertInstanceOf(ObtainItems.class,
                assertInstanceOf(StepDecision.Run.class, decide(params)).input());
        assertEquals("", input.requests().getFirst().recipe());
    }

    @Test
    void 掉落线索分成方块与生物_带进任务输入() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:coal");
        JsonArray dropsFrom = new JsonArray();
        dropsFrom.add("create:zinc_ore");
        dropsFrom.add("minecraft:zombie");
        params.add("drops_from", dropsFrom);
        StepDecision.Run run = assertInstanceOf(StepDecision.Run.class, decide(params));
        ObtainItems input = assertInstanceOf(ObtainItems.class, run.input());
        assertEquals(List.of("create:zinc_ore"), input.requests().getFirst().dropsFrom().blocks());
        assertEquals(List.of("minecraft:zombie"), input.requests().getFirst().dropsFrom().entities());
    }

    @Test
    void 掉落线索写错进不了世界_给相近的名字() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:coal");
        params.addProperty("drops_from", "create:zinc_or");
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        assertEquals(Problem.Kind.INVALID_PARAMETER, finish.result().problem().kind());
        assertEquals("方块或实体 create:zinc_or 不存在；你是不是要 create:zinc_ore",
                finish.result().problem().message());
    }

    @Test
    void 没给掉落线索_任务输入里没有线索() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        ObtainItems input = assertInstanceOf(ObtainItems.class,
                assertInstanceOf(StepDecision.Run.class, decide(params)).input());
        assertTrue(input.requests().getFirst().dropsFrom().isEmpty());
    }

    @Test
    void 半径超出防误扫上限被参数规格拦下() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        params.addProperty("radius", 500);
        assertNull(ability().spec().paramSpecs().parse(params).params(), "超出上限的半径不该通过校验");
    }

    @Test
    void 一次要几样_每项带件数_同一样合并成一项() {
        JsonObject params = new JsonObject();
        JsonArray items = new JsonArray();
        items.add(entry("minecraft:torch", 8));
        items.add(entry("minecraft:coal", 4));
        items.add(entry("minecraft:torch", 2));
        params.add("items", items);
        StepDecision decision = decide(params);
        ObtainItems input = assertInstanceOf(ObtainItems.class, assertInstanceOf(StepDecision.Run.class, decision,
                decision instanceof StepDecision.Finish finish ? finish.result().problem().message() : "没进世界")
                .input());
        assertEquals(2, input.requests().size(), "同一样写两次合并成一项");
        assertEquals("minecraft:torch", input.requests().get(0).wanted().specifier());
        assertEquals(10, input.requests().get(0).count(), "件数相加");
        assertEquals("minecraft:coal", input.requests().get(1).wanted().specifier());
        assertEquals(4, input.requests().get(1).count());
    }

    // 只要一样时下达，进了世界给出要货单；没进世界把参数问题原话带出来。
    private ObtainItems decided(JsonObject params) {
        StepDecision decision = decide(params);
        return assertInstanceOf(ObtainItems.class, assertInstanceOf(StepDecision.Run.class, decision,
                decision instanceof StepDecision.Finish finish ? finish.result().problem().message() : "没进世界")
                .input());
    }

    @Test
    void 只点名药水种类_当普通药水瓶要() {
        JsonObject params = new JsonObject();
        params.addProperty("potion", "minecraft:fire_resistance");
        params.addProperty("count", 3);
        ItemRequest request = decided(params).requests().getFirst();
        assertEquals("minecraft:potion[potion=minecraft:fire_resistance]", request.wanted().specifier());
        assertEquals(3, request.count());
    }

    @Test
    void 药水种类配喷溅药水瓶_items每项也能带() {
        JsonObject params = new JsonObject();
        JsonArray items = new JsonArray();
        JsonObject splash = entry("minecraft:splash_potion", 1);
        splash.addProperty("potion", "minecraft:weakness");
        items.add(splash);
        JsonObject plain = new JsonObject();
        plain.addProperty("potion", "minecraft:long_fire_resistance");
        items.add(plain);
        params.add("items", items);
        List<ItemRequest> requests = decided(params).requests();
        assertEquals("minecraft:splash_potion[potion=minecraft:weakness]", requests.get(0).wanted().specifier());
        assertEquals("minecraft:potion[potion=minecraft:long_fire_resistance]", requests.get(1).wanted().specifier());
    }

    @Test
    void 药水种类写错_配的不是药水瓶_一次报全进不了世界() {
        JsonObject params = new JsonObject();
        params.addProperty("item", "minecraft:torch");
        params.addProperty("potion", "minecraft:fire_resistence");
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        String message = finish.result().problem().message();
        assertEquals(Problem.Kind.INVALID_PARAMETER, finish.result().problem().kind());
        assertTrue(message.contains("potion 只配药水瓶用"), message);
        assertTrue(message.contains("药水种类 minecraft:fire_resistence 不存在；你是不是要 minecraft:fire_resistance"), message);
    }

    @Test
    void 一次要几样_与item或count同给进不了世界() {
        JsonObject params = new JsonObject();
        JsonArray items = new JsonArray();
        items.add(entry("minecraft:torch", 8));
        params.add("items", items);
        params.addProperty("count", 3);
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        assertEquals(Problem.Kind.INVALID_PARAMETER, finish.result().problem().kind());
        assertTrue(finish.result().problem().message().contains("件数写在每一项里"));

        params.addProperty("item", "minecraft:coal");
        StepDecision.Finish both = assertInstanceOf(StepDecision.Finish.class, decide(params));
        assertTrue(both.result().problem().message().contains("item 与 items 只能给一样"));
    }

    @Test
    void 一次要几样_写岔的一项与超过上限一次报全() {
        JsonObject params = new JsonObject();
        JsonArray items = new JsonArray();
        for (int i = 0; i < 17; i++) items.add(entry("minecraft:torch", 1));
        items.add(entry("minecraft:toch", 1));
        params.add("items", items);
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decide(params));
        String message = finish.result().problem().message();
        assertTrue(message.contains("最多 16 项"));
        assertTrue(message.contains("minecraft:toch 不存在"));
    }

    private static JsonObject entry(String item, int count) {
        JsonObject entry = new JsonObject();
        entry.addProperty("item", item);
        entry.addProperty("count", count);
        return entry;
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

    @Test
    void 预览取床时只把能拿够的床交给后面的步骤() {
        var module = ability();
        var params = new JsonObject();
        String bed = "minecraft:white_bed";
        params.addProperty("item", bed);
        var goal = obtainGoal(module, params);
        var before = EstimationState.empty();
        // 同样距离的两条路，未知箱子不能让后面的睡觉步骤省掉备床。
        for (boolean uncertain : List.of(true, false)) {
            var estimate = new GoalEstimate(GoalEstimate.Effort.NEARBY, bed, "取床", 15.0, 15,
                    List.of(), false, uncertain);
            assertEquals(uncertain ? 0 : 1, module.project(goal, estimate, before).extra(bed));
        }
    }

    @Test
    void 推演账按批量和扣料记账_用掉的原木不再留在包里() {
        var module = ability();
        var params = new JsonObject();
        String bed = "minecraft:white_bed";
        params.addProperty("item", bed);
        var goal = obtainGoal(module, params);
        var before = EstimationState.empty().plus("minecraft:oak_log", 1).plus("minecraft:torch", 1);
        var estimate = new GoalEstimate(GoalEstimate.Effort.NEARBY, bed, "自己做", 10.0, 15,
                List.of(), false, false, GoalEstimate.Ending.NONE,
                Map.of(bed, 4L, "minecraft:oak_log", -1L));

        EstimationState after = module.project(goal, estimate, before);

        assertEquals(4, after.extra(bed), "合一次多出的四件都算进推演");
        assertEquals(0, after.extra("minecraft:oak_log"), "合成用掉的那根原木被扣掉");
        assertEquals(1, after.extra("minecraft:torch"), "其它物品不受影响");
    }

    @Test
    void 放下就留着的设施记进推演_交给后面步骤复用() {
        var module = ability();
        var params = new JsonObject();
        String bed = "minecraft:white_bed";
        params.addProperty("item", bed);
        var goal = obtainGoal(module, params);
        var station = new EstimationState.Station("minecraft:furnace", WorldPosition.here(3, 64, 1));
        var estimate = new GoalEstimate(GoalEstimate.Effort.NEARBY, bed, "自己做", 10.0, 15,
                List.of(), new EstimateProjection(false, false, GoalEstimate.Ending.NONE, Map.of(),
                        List.of(station), Map.of(), Map.of(), null));

        EstimationState after = module.project(goal, estimate, EstimationState.empty());

        assertEquals(station, after.station("minecraft:furnace").orElseThrow());
    }
}
