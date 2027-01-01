// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CollectedRecords;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.SetsUpWorkstation;
import org.maiwithu.maicraft.behavior.acquire.cook.RecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsRecipes;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import static org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.NOW;
import static org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.craftingWhile;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.CapturingNeeds;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.FakeRuns;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.InventoryRuns;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.MakesPlanks;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.MakesPlanksAndSticks;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.MemoryBackedRuns;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.PricedNeeds;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.PlacesWorkstation;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSourceTestDoubles.TakeBackEnding;

/**
 * 做出来的来源：配方从读配方的接口来（真实配方在游戏接口层读），设施从世界记忆找；
 * 缺的原料与燃料按用途标签递归回引擎；报价带着备料清单，动手时按报价认的那条配方做。
 */
class RecipeSourceTest {

    private static final WorldPosition TABLE_AT = new WorldPosition(8, 64, -2, null);
    private static final SourceContext CONTEXT = SourceContext.unscoped(
            WorldPosition.here(0, 64, 0), Permissions.DEFAULT);

    @TempDir Path temp;

    private final FakeBackpack backpack = new FakeBackpack(36);
    private final FakeOffhand offhand = new FakeOffhand();
    private final FakeTags tags = new FakeTags();

    private WorldMemory memory() {
        return new WorldMemory(new DocumentStore(temp.resolve("state.sqlite")), "world-1");
    }

    private WorkstationRecipe plankRecipe() {
        return new WorkstationRecipe("minecraft:oak_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:oak_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:oak_log"), 1)));
    }

    private RecipeSource source(WorldMemory memory, ReadsRecipes recipes, ItemNeeds needs) {
        return new RecipeSource(recipes, memory,
                itemId -> switch (itemId) { case "minecraft:coal" -> 1600; case "minecraft:coal_block" -> 16000; default -> 0; },
                FakeRuns.READY, backpack, offhand, tags, needs);
    }

    @Test
    void 游戏里没有配方_如实回答给不了() {
        SourceQuote quote = source(memory(), wanted -> List.of(), new CapturingNeeds())
                .quote(new ItemRequest(WantedItem.ofItem("minecraft:bedrock"), 1, "施工备料"), CONTEXT);
        assertInstanceOf(SourceQuote.Unavailable.class, quote);
    }

    @Test
    void 有配方但没记得工作台_如实说先用过一次才会记得() {
        SourceQuote quote = source(memory(), wanted -> List.of(plankRecipe()), new CapturingNeeds())
                .quote(new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "施工备料"), CONTEXT);
        SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class, quote);
        assertTrue(unavailable.reason().contains("工作台"));
    }

    @Test
    void 记得工作台_报价带备料清单() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        SourceQuote quote = source(memory, wanted -> List.of(plankRecipe()), new CapturingNeeds())
                .quote(new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "施工备料"), CONTEXT);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, quote);
        assertEquals("minecraft:oak_planks", offer.hint());
        assertTrue(offer.risk().contains("minecraft:oak_log"));
        assertTrue(offer.risk().contains("×1"), "做一次要一根木头");
    }

    private WorkstationRecipe smallPlankRecipe() {
        return new WorkstationRecipe("minecraft:oak_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:oak_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:oak_log"), 1)), true);
    }

    @Test
    void 摆得进两格乘两格的合成_没有工作台也能报价_在背包合成格里做() {
        // 新世界开局：附近没有工作台、身上也没有，做木板不能卡在"先要一张工作台"上。
        InventoryRuns runs = new InventoryRuns();
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = new RecipeSource(recipes -> List.of(smallPlankRecipe()), memory(),
                itemId -> 0, runs, backpack, offhand, tags, needs);
        ItemRequest planks = new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "做工作台");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(planks, CONTEXT));
        assertEquals(0, offer.cost().distanceBlocks(), "在背包里做，不用走去哪");
        assertTrue(offer.risk().contains("背包"), offer.risk());

        recipeSource.begin(planks, offer, CONTEXT).orElseThrow();
        assertEquals(1, runs.inInventory, "走背包合成格这条路");
        assertEquals(0, runs.atStation);
        assertEquals(1, needs.asked.size(), "原料照样回引擎去弄");
        assertTrue(needs.asked.stream().noneMatch(ask -> ask.wanted().specifier().equals("minecraft:crafting_table")),
                "不去弄工作台");
    }

    @Test
    void 动手时把发起任务的记账口交给现场动作() {
        // 自制了几件东西由现场动作逐笔记进发起任务的结果（要的那件引擎已替它滤掉），结果里的变化能和背包净变化对得上。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        InventoryRuns runs = new InventoryRuns();
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(plankRecipe()), memory,
                itemId -> 0, runs, backpack, offhand, tags, new CapturingNeeds());
        CollectedRecords records = new CollectedRecords();
        SourceContext booked = SourceContext.booked(WorldPosition.here(0, 64, 0), Permissions.DEFAULT, records);
        ItemRequest planks = new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 8, "施工备料");
        backpack.add("minecraft:oak_log", 2);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(planks, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class,
                runToEnd(recipeSource.begin(planks, offer, booked).orElseThrow()));
        assertEquals(records, runs.recordsSeen, "现场动作拿到的就是发起任务的那份记账口");
    }

    @Test
    void 按标签要东西_挑身上原料缺得最少的那条配方() {
        // 要"任意木板"、背包里有云杉原木：做云杉木板，不去找竹子做竹板。
        backpack.add("minecraft:spruce_log", 3);
        WorkstationRecipe bamboo = new WorkstationRecipe("minecraft:bamboo_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:bamboo_planks"), 2,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:bamboo_block"), 1)), true);
        WorkstationRecipe spruce = new WorkstationRecipe("minecraft:spruce_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:spruce_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:spruce_log"), 1)), true);
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(bamboo, spruce), memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, new CapturingNeeds());
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(
                new ItemRequest(WantedItem.ofTag("minecraft:planks"), 4, "做工作台"), CONTEXT));
        assertEquals("minecraft:spruce_planks", offer.hint());
    }

    @Test
    void 记得的工作台在几十格外_能就地摆就不跑过去() {
        // 做石镐要工作台：记得的那张在 40 格外的崖底，就地摆一张（四块木板）比走回去省事，也不用一路搭路。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(new WorldPosition(40, 64, 0, null), "minecraft:crafting_table", NOW);
        WorkstationRecipe pickaxe = new WorkstationRecipe("minecraft:stone_pickaxe", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:stone_pickaxe"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofTag("minecraft:stone_tool_materials"), 3),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:stick"), 2)));
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING), wanted -> List.of(pickaxe),
                memory, itemId -> 0, FakeRuns.READY, backpack, offhand, tags, new CapturingNeeds(),
                (blockType, placedAt) -> Optional.empty(), null);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(
                new ItemRequest(WantedItem.ofItem("minecraft:stone_pickaxe"), 1, "开局"), CONTEXT));
        assertTrue(offer.risk().contains("放一个"), offer.risk());
        assertEquals(0, offer.cost().distanceBlocks(), "就地摆，不走去 40 格外");
    }

    @Test
    void 要任意床_不挑拿床换颜色的配方() {
        // 实机：夜里备床挑了"白床加绿染料做绿床"，缺的件数看着最少，可做它先得有一张床，还去烧仙人掌弄染料。
        tags.put("minecraft:white_bed", "minecraft:beds");
        tags.put("minecraft:green_bed", "minecraft:beds");
        WorkstationRecipe dyed = new WorkstationRecipe("minecraft:dye_green_bed", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:green_bed"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:white_bed"), 1),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:green_dye"), 1)), true);
        WorkstationRecipe white = new WorkstationRecipe("minecraft:white_bed", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:white_bed"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:white_wool"), 3),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofTag("minecraft:planks"), 3)));
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(dyed, white), memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, new CapturingNeeds());
        SourceQuote quote = recipeSource.quote(new ItemRequest(WantedItem.ofTag("minecraft:beds"), 1, "睡觉"), CONTEXT);
        // 白床要工作台、附近又没记得的：报价可以是"做不了"，但绝不能是绿床那条。
        if (quote instanceof SourceQuote.Offer offer) {
            assertEquals("minecraft:white_bed", offer.hint());
        } else {
            SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class, quote);
            assertTrue(unavailable.reason().contains("minecraft:white_bed"), unavailable.reason());
        }
    }

    @Test
    void 动手时缺的原料按用途标签递归回引擎() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(plankRecipe()), needs);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 8, "施工备料"),
                        CONTEXT));
        recipeSource.begin(new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 8, "施工备料"),
                offer, CONTEXT).orElseThrow();

        // 8 块板做两次，身上一根木头都没有：缺 2 根，用途写清是为做板子备的。
        assertEquals(1, needs.asked.size());
        ItemRequest ingredientNeed = needs.asked.getFirst();
        assertEquals("minecraft:oak_log", ingredientNeed.wanted().specifier());
        assertEquals(2, ingredientNeed.count());
        assertTrue(ingredientNeed.purpose().contains("做minecraft:oak_planks"));
    }

    @Test
    void 原料弄不全_身上够做一份就先做_一份都不够才以备料原因失败() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        ItemNeeds failing = (request, permissions) -> new Action() {
            @Override public ActionStatus tick(TickContext context) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND, "附近没有橡木"));
            }
            @Override public String describe() {
                return "备" + request.wanted().describe();
            }
        };
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(plankRecipe()), memory, itemId -> 0,
                FakeRuns.READY, backpack, offhand, tags, failing);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 8, "施工备料");

        // 要 8 块板（两根木头），身上只有一根：备料弄不来，但一根够做一份，照样去做。
        backpack.add("minecraft:oak_log", 1);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));

        // 一根都没有：一份都做不了，失败原因写弄不来的那一样。
        FakeBackpack empty = new FakeBackpack(36);
        RecipeSource bare = new RecipeSource(wanted -> List.of(plankRecipe()), memory, itemId -> 0,
                FakeRuns.READY, empty, offhand, tags, failing);
        SourceQuote.Offer bareOffer = assertInstanceOf(SourceQuote.Offer.class, bare.quote(request, CONTEXT));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class,
                runToEnd(bare.begin(request, bareOffer, CONTEXT).orElseThrow()));
        assertTrue(failed.problem().message().contains("附近没有橡木"), failed.problem().message());
    }

    @Test
    void 任意木板_头一种木头弄不来就换下一种() {
        WorldMemory memory = memory();
        WorkstationRecipe cherry = new WorkstationRecipe("minecraft:cherry_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:cherry_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:cherry_log"), 1)), true);
        WorkstationRecipe spruce = new WorkstationRecipe("minecraft:spruce_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:spruce_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:spruce_log"), 1)), true);
        List<String> asked = new ArrayList<>();
        // 樱桃原木弄不来；云杉原木弄得来（替身把一根云杉原木放进背包）。
        ItemNeeds needs = (request, permissions) -> new Action() {
            @Override public ActionStatus tick(TickContext context) {
                asked.add(request.wanted().specifier());
                if (request.wanted().specifier().equals("minecraft:cherry_log")) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND, "附近没有樱桃原木"));
                }
                backpack.add("minecraft:spruce_log", 1);
                return ActionStatus.done();
            }
            @Override public String describe() {
                return "备" + request.wanted().describe();
            }
        };
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(cherry, spruce), memory, itemId -> 0,
                new MakesPlanks(backpack), backpack, offhand, tags, needs);
        ItemRequest request = new ItemRequest(WantedItem.ofTag("minecraft:planks"), 4, "做木斧");
        tags.put("minecraft:cherry_planks", "minecraft:planks");
        tags.put("minecraft:spruce_planks", "minecraft:planks");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertEquals(List.of("minecraft:cherry_log", "minecraft:spruce_log"), asked, "樱桃不成换云杉");
    }

    private static ActionStatus runToEnd(Action action) {
        for (long t = 0; t < 100; t++) {
            ActionStatus status = action.tick(new StubTick(t));
            if (!(status instanceof ActionStatus.Running)) return status;
        }
        throw new AssertionError("没收场");
    }

    @Test
    void 烧炼身上没燃料_先去弄煤_用途写明是燃料() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        WorkstationRecipe smelting = new WorkstationRecipe("minecraft:iron_ingot", WorkstationRecipe.Kind.SMELTING,
                WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:raw_iron"), 1)));
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(smelting), needs);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"),
                        CONTEXT));
        assertTrue(offer.risk().contains("燃料"));
        recipeSource.begin(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"),
                offer, CONTEXT).orElseThrow();

        // 8 次烧炼备 1 块煤的整数倍：这里 1 次，规划按一块煤 1600 刻取整。
        ItemRequest fuelNeed = needs.asked.stream()
                .filter(asked -> asked.purpose().contains("燃料"))
                .findFirst().orElseThrow();
        assertEquals("minecraft:coal", fuelNeed.wanted().specifier());
        assertEquals(1, fuelNeed.count());
    }

    @Test
    void 估算时问还缺哪几样_原料与燃料都列出来_不去备料() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(ironSmelting()), needs);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 2, "工具准备");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        List<ItemRequest> missing = recipeSource.missingIngredients(request, offer, CONTEXT);

        assertEquals(List.of("minecraft:raw_iron", "minecraft:coal"),
                missing.stream().map(ingredient -> ingredient.wanted().specifier()).toList());
        assertEquals(2, missing.getFirst().count());
        assertTrue(needs.asked.isEmpty(), "估算只问不备料");

        // 身上原料、燃料都够：没有要先去弄的。
        backpack.add("minecraft:raw_iron", 2);
        backpack.add("minecraft:coal", 1);
        assertTrue(recipeSource.missingIngredients(request, offer, CONTEXT).isEmpty());
    }

    @Test
    void 推演里已经备好原料就不再去弄_合成按批量算出成品并扣掉原料() {
        RecipeSource recipeSource = new RecipeSource(recipes -> List.of(smallPlankRecipe()), memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, new CapturingNeeds());
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 1, "做工作台");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        EstimationState before = EstimationState.empty().plus("minecraft:oak_log", 1);

        assertTrue(recipeSource.missingIngredients(request, offer, CONTEXT, before).isEmpty(),
                "推演里那根原木够做一次，不用再去弄");
        Map<String, Long> changes = recipeSource.estimatedStockChanges(request, offer, CONTEXT).orElseThrow();
        assertEquals(4L, changes.get("minecraft:oak_planks"), "要 1 块也要合一次，四块都进包");
        assertFalse(changes.containsKey("minecraft:crafting_table"), "手搓木板不消耗工作台");
        assertEquals(-1L, changes.get("minecraft:oak_log"), "合成会扣掉那根原木");
    }

    @Test
    void 推演里的具体原木能顶上标签原料_被前面用掉的原料要照实补上() {
        tags.put("minecraft:oak_log", "minecraft:oak_logs");
        WorkstationRecipe tagged = new WorkstationRecipe("minecraft:oak_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:oak_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofTag("minecraft:oak_logs"), 1)), true);
        RecipeSource recipeSource = new RecipeSource(recipes -> List.of(tagged), memory(), itemId -> 0,
                new InventoryRuns(), backpack, offhand, tags, new CapturingNeeds());
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "做工作台");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        backpack.add("minecraft:oak_log", 1);
        EstimationState used = EstimationState.empty().change("minecraft:oak_log", -1, String::equals);

        List<ItemRequest> missing = recipeSource.missingIngredients(request, offer, CONTEXT, used);

        assertEquals(1, missing.size(), "身上的原木会被前面步骤用掉，这一步要补一根");
        assertEquals(1, missing.getFirst().count());
    }

    @Test
    void 配方推演把返还的容器也记回库存_不只是扣掉原料() {
        WorkstationRecipe cake = new WorkstationRecipe("test:milk_cake", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:cake"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:milk_bucket"), 3,
                        List.of(), "minecraft:bucket")), true);
        RecipeSource recipeSource = new RecipeSource(recipes -> List.of(cake), memory(), itemId -> 0,
                new InventoryRuns(), backpack, offhand, tags, new CapturingNeeds());
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:cake"), 1, "吃");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        Map<String, Long> changes = recipeSource.estimatedStockChanges(request, offer, CONTEXT).orElseThrow();
        assertEquals(1L, changes.get("minecraft:cake"));
        assertEquals(-3L, changes.get("minecraft:milk_bucket"));
        assertEquals(3L, changes.get("minecraft:bucket"), "三个牛奶桶合成后返还三个空桶");
    }

    private static WorkstationRecipe ironSmelting() {
        return new WorkstationRecipe("minecraft:iron_ingot", WorkstationRecipe.Kind.SMELTING,
                WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:raw_iron"), 1)));
    }

    private static WorkstationRecipe ironBlasting() {
        return new WorkstationRecipe("minecraft:iron_ingot_from_blasting_raw_iron", WorkstationRecipe.Kind.BLASTING,
                WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:raw_iron"), 1)));
    }

    @Test
    void 记得高炉_矿石拿去高炉烧而不是熔炉() {
        // 有高炉时铁在高炉里烧快一倍；熔炉和高炉都记得时挑高炉，不再去熔炉慢慢烧。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        memory.rememberWorkstationUsed(new WorldPosition(3, 64, 1, null), "minecraft:blast_furnace", NOW);
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(ironSmelting(), ironBlasting()), needs);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"), CONTEXT));
        assertEquals("minecraft:iron_ingot_from_blasting_raw_iron", offer.hint(), "记得高炉就在高炉烧");
        assertTrue(offer.risk().contains("高炉"), offer.risk());
        assertEquals(100, offer.cost().waitTicks(), "高炉烧一件 100 刻，报价算上站着等炉子的时间");
    }

    @Test
    void 高炉烧得快燃料也耗得快_备煤按熔炉口径一件二百刻() {
        // 原版高炉、烟熏炉一件烧 100 刻，但燃料时长减半：一块煤在哪种炉子里都只烧 8 件，烧 16 件照样备 2 块煤。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:blast_furnace", NOW);
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(ironBlasting()), needs);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 16, "工具准备");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        recipeSource.begin(request, offer, CONTEXT).orElseThrow();
        ItemRequest fuelNeed = needs.asked.stream()
                .filter(asked -> asked.purpose().contains("燃料"))
                .findFirst().orElseThrow();
        assertEquals("minecraft:coal", fuelNeed.wanted().specifier());
        assertEquals(2, fuelNeed.count(), "16 件要 3200 刻熔炉口径的燃料，两块煤");
    }

    @Test
    void 没记得高炉_照旧用熔炉_不为了高炉摆一台() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        RecipeSource recipeSource = source(memory, wanted -> List.of(ironBlasting(), ironSmelting()), new CapturingNeeds());
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"), CONTEXT));
        assertEquals("minecraft:iron_ingot", offer.hint(), "没有高炉就用熔炉，不把高炉配方当做法");
    }

    @Test
    void 只有高炉配方又没记得高炉_说清是没记得炉子不是没配方() {
        RecipeSource recipeSource = source(memory(), wanted -> List.of(ironBlasting()), new CapturingNeeds());
        SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"), CONTEXT));
        assertTrue(unavailable.reason().contains("高炉"), unavailable.reason());
        assertTrue(unavailable.reason().contains("没记得"), unavailable.reason());
    }

    @Test
    void 烧木炭没燃料_揣着原木就拿原木做木板烧() {
        // 实机（全量测试 10-12）：做火把缺木炭，身上 16 根原木，烧木炭时"身上没有能烧的燃料"，再去弄煤又转回木炭。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        tags.put("minecraft:oak_log", "minecraft:logs", "minecraft:logs_that_burn");
        backpack.add("minecraft:oak_log", 16);
        WorkstationRecipe charcoal = new WorkstationRecipe("minecraft:charcoal", WorkstationRecipe.Kind.SMELTING,
                WantedItem.ofItem("minecraft:charcoal"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofTag("minecraft:logs_that_burn"), 1)));
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(charcoal), needs);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:charcoal"), 2, "火把");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        recipeSource.begin(request, offer, CONTEXT).orElseThrow();

        ItemRequest fuel = needs.asked.stream().filter(asked -> asked.purpose().contains("燃料")).findFirst().orElseThrow();
        assertTrue(fuel.wanted().isTag() && fuel.wanted().tagId().equals("minecraft:planks"), fuel.toString());
        assertEquals(2, fuel.count(), "烧两块木炭 400 刻，两块木板 600 刻够");
    }

    @Test
    void 身上的木板加起来够烧_不去弄煤() {
        // 烤 4 块牛肉要 800 刻，一块木板只烧 300 刻，十块加起来够：不能因为最耐烧的一件不够就去找煤。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        backpack.add("minecraft:oak_planks", 10);
        WorkstationRecipe cooking = new WorkstationRecipe("minecraft:cooked_beef", WorkstationRecipe.Kind.SMELTING,
                WantedItem.ofItem("minecraft:cooked_beef"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:beef"), 1)));
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(cooking), memory,
                itemId -> itemId.equals("minecraft:oak_planks") ? 300 : 0,
                FakeRuns.READY, backpack, offhand, tags, needs);
        ItemRequest beef = new ItemRequest(WantedItem.ofItem("minecraft:cooked_beef"), 4, "吃");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(beef, CONTEXT));
        recipeSource.begin(beef, offer, CONTEXT).orElseThrow();
        assertTrue(needs.asked.stream().noneMatch(asked -> asked.purpose().contains("燃料")), needs.asked.toString());
    }

    @Test
    void 身上有烧得久的燃料_不再去弄() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        backpack.add("minecraft:coal_block", 2);
        WorkstationRecipe smelting = new WorkstationRecipe("minecraft:iron_ingot", WorkstationRecipe.Kind.SMELTING,
                WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:raw_iron"), 1)));
        CapturingNeeds needs = new CapturingNeeds();
        RecipeSource recipeSource = source(memory, wanted -> List.of(smelting), needs);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"),
                        CONTEXT));
        recipeSource.begin(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"),
                offer, CONTEXT).orElseThrow();
        assertTrue(needs.asked.stream().noneMatch(asked -> asked.purpose().contains("燃料")));
    }

    @Test
    void 记得几台熔炉_烧炉子的动作拿到全部_近的在前() {
        // 近的那台点开发现在烧别人的东西时要换下一台：动手时把记得的熔炉都按离角色远近交过去，挑中的那台排第一。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(new WorldPosition(30, 64, 0, null), "minecraft:furnace", NOW);
        memory.rememberWorkstationUsed(new WorldPosition(5, 64, 0, null), "minecraft:furnace", NOW);
        memory.rememberWorkstationUsed(new WorldPosition(12, 64, 0, null), "minecraft:furnace", NOW);
        memory.rememberWorkstationUsed(new WorldPosition(2, 64, 0, null), "minecraft:smoker", NOW);
        backpack.add("minecraft:raw_iron", 1);
        backpack.add("minecraft:coal", 1);
        List<List<WorldPosition>> handed = new ArrayList<>();
        RecipeRuns runs = new RecipeRuns() {
            @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                    Permissions permissions, TaskRecords records) {
                throw new AssertionError("烧炉子要把几台都交过去");
            }

            @Override public Optional<Action> runAtAnyOf(WorkstationRecipe recipe, List<WorldPosition> stations,
                    int times, Permissions permissions, TaskRecords records) {
                handed.add(stations);
                return FakeRuns.READY.run(recipe, stations.getFirst(), times, permissions, records);
            }
        };
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(ironSmelting()), memory,
                itemId -> "minecraft:coal".equals(itemId) ? 1600 : 0, runs, backpack, offhand, tags,
                new CapturingNeeds());
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        recipeSource.begin(request, offer, CONTEXT).orElseThrow();

        assertEquals(List.of(new WorldPosition(5, 64, 0, null), new WorldPosition(12, 64, 0, null),
                new WorldPosition(30, 64, 0, null)), handed.getFirst(), "只交熔炉，烟熏炉不算；近的在前");
    }

    @Test
    void 报价认的配方没了_交回空由引擎换路() {
        SourceQuote.Offer stale = new SourceQuote.Offer("自己做", 4,
                new AcquisitionCost(5, 6), null, "minecraft:gone_recipe");
        assertTrue(source(memory(), wanted -> List.of(), new CapturingNeeds())
                .begin(new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "施工备料"),
                        stale, CONTEXT).isEmpty());
    }

    /** 木镐那条配方：三块木板两根木棍，摆不进背包合成格，得上工作台。 */
    private static WorkstationRecipe pickaxeRecipe() {
        return new WorkstationRecipe("minecraft:wooden_pickaxe", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:wooden_pickaxe"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:oak_planks"), 3),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:stick"), 2)));
    }

    @Test
    void 就地摆下的台子_摆完才认位置_照着做() {
        // 实机（208 现象一）：身上有台子、附近没有记过的台子，串动作还没跑就把"到新台上做"解析了，
        // 那时记忆里还没有这台台子，解析出来是空，于是只剩摆台、不做东西，结果还说做完了。
        WorldMemory memory = memory();
        MemoryBackedRuns runs = new MemoryBackedRuns();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING),
                wanted -> List.of(pickaxeRecipe()), memory, itemId -> 0, runs, backpack, offhand, tags,
                new CapturingNeeds(), placer, null);
        backpack.add("minecraft:oak_planks", 3);
        backpack.add("minecraft:stick", 2);
        backpack.add("minecraft:crafting_table", 1);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertEquals(1, placer.placed, "摆了一次台");
        assertEquals(PLACED_AT, runs.used);
        assertEquals(1, runs.crafted, "摆完就在新台上做了，不能只摆台不做东西");
    }

    @Test
    void 记得的台子已经没了_划掉记忆_放下身上那张照做() {
        // 实机（全量测试 10-12）：挖楼梯把刚用过的工作台挖走了，记忆里还记着它，石镐走过去点空地整件失败，
        // 身上明明揣着那张工作台。
        WorldMemory memory = memory();
        WorldPosition old = new WorldPosition(1, 64, 1, null);
        memory.rememberWorkstationUsed(old, "minecraft:crafting_table", NOW);
        MemoryBackedRuns runs = new MemoryBackedRuns();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        placer.goneAt = old;
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING),
                wanted -> List.of(pickaxeRecipe()), memory, itemId -> 0, runs, backpack, offhand, tags,
                new CapturingNeeds(), placer, null);
        backpack.add("minecraft:oak_planks", 3);
        backpack.add("minecraft:stick", 2);
        backpack.add("minecraft:crafting_table", 1);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, old).isEmpty(), "没了的台子从记忆里划掉");
        assertEquals(1, placer.placed, "放下身上那张");
        assertEquals(1, runs.crafted, "在新台上做成");
    }

    @Test
    void 摆下的台子没记下位置_动手如实失败_不冒充做成了() {
        WorldMemory memory = memory();
        // 施工现场没记清新台子的落点，也不能拿三千格外那张旧台当成本次放下的。
        memory.rememberWorkstationUsed(new WorldPosition(3000, 64, 0, null), "minecraft:crafting_table", NOW);
        MemoryBackedRuns runs = new MemoryBackedRuns();
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING),
                wanted -> List.of(pickaxeRecipe()), memory, itemId -> 0, runs, backpack, offhand, tags,
                new CapturingNeeds(), new PlacesWorkstation(memory, false, backpack), null);
        backpack.add("minecraft:oak_planks", 3);
        backpack.add("minecraft:stick", 2);
        backpack.add("minecraft:crafting_table", 1);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class,
                runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertTrue(failed.problem().message().contains("位置"), failed.problem().message());
        assertEquals(0, runs.crafted, "没认出位置就不动手");
    }

    /** 刚摆下的台子落在这一格（替身摆台的落点）。 */
    private static final WorldPosition PLACED_AT = new WorldPosition(3, 64, 3, null);

    // 做木镐的来源：只认合成，就地摆台用给定的替身；身上备好三块木板、两根木棍、一张工作台。
    private RecipeSource pickaxeSource(WorldMemory memory, RecipeRuns runs, SetsUpWorkstation placer) {
        backpack.add("minecraft:oak_planks", 3);
        backpack.add("minecraft:stick", 2);
        backpack.add("minecraft:crafting_table", 1);
        return new RecipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING), wanted -> List.of(pickaxeRecipe()), memory,
                itemId -> 0, runs, backpack, offhand, tags, new CapturingNeeds(), placer, null);
    }

    private int carriedTables() {
        return CarriedItems.matching(backpack, offhand, WantedItem.ofItem("minecraft:crafting_table"), tags);
    }

    // 报价、动手做一把木镐到收场；动手时接上给定的记账口。
    private ActionStatus makePickaxe(RecipeSource recipeSource, CollectedRecords records) {
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        SourceContext booked = SourceContext.booked(WorldPosition.here(0, 64, 0), Permissions.DEFAULT, records);
        return runToEnd(recipeSource.begin(request, offer, booked).orElseThrow());
    }

    @Test
    void 就地摆下的台子_做完挖回背包_记忆里划掉() {
        // 做完木镐就走、台子留在野外，世界记忆里多一台：真人做完会顺手挖起来揣回包里。
        WorldMemory memory = memory();
        MemoryBackedRuns runs = new MemoryBackedRuns();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        RecipeSource recipeSource = pickaxeSource(memory, runs, placer);
        SourceQuote quote = recipeSource.quote(
                new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局"), CONTEXT);
        assertTrue(assertInstanceOf(SourceQuote.Offer.class, quote).risk().contains("做完挖下来收回背包"),
                "报价说清做完会收回");
        CollectedRecords records = new CollectedRecords();

        assertInstanceOf(ActionStatus.Done.class, makePickaxe(recipeSource, records));
        assertEquals(1, runs.crafted, "先在台上做成");
        assertEquals(List.of(PLACED_AT), placer.takenBack, "做完挖的就是刚摆的那一格");
        assertEquals(1, carriedTables(), "台子回到背包");
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, PLACED_AT).isEmpty(), "记忆里不再记着这台");
        assertTrue(records.changes.stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_BROKEN
                && change.note().startsWith("收回了临时摆的工作台")), records.changes.toString());
        assertTrue(records.attempts.isEmpty(), records.attempts.toString());
    }

    @Test
    void 挖不下来_台子留着_如实记进试过的办法_合成照样算做成() {
        WorldMemory memory = memory();
        MemoryBackedRuns runs = new MemoryBackedRuns();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        placer.ending = TakeBackEnding.STUCK;
        CollectedRecords records = new CollectedRecords();

        assertInstanceOf(ActionStatus.Done.class, makePickaxe(pickaxeSource(memory, runs, placer), records));
        assertEquals(1, runs.crafted);
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, PLACED_AT).isPresent(), "台子还在原地，记忆照旧");
        assertEquals(List.of("收回临时摆的工作台：没收回，台子留在 3, 64, 3：挖了十五秒都没挖下来"), records.attempts);
        assertTrue(records.changes.stream().noneMatch(change -> change.kind() == Change.Kind.BLOCK_BROKEN));
    }

    @Test
    void 挖下来了掉的没捡到_记忆照样划掉_如实说没捡回() {
        WorldMemory memory = memory();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        placer.ending = TakeBackEnding.DROP_LEFT;
        CollectedRecords records = new CollectedRecords();

        assertInstanceOf(ActionStatus.Done.class,
                makePickaxe(pickaxeSource(memory, new MemoryBackedRuns(), placer), records));
        assertEquals(0, carriedTables());
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, PLACED_AT).isEmpty(), "那一格已经没有台子了");
        assertEquals(List.of("收回临时摆的工作台：挖下来了，掉出来的工作台没捡回背包：掉落物没捡到"), records.attempts);
    }

    @Test
    void 台子在做的时候被人挖走了_不去挖那一格_记忆划掉() {
        // 那一格现在可能是别人放的别的方块：不挖，只把记忆里这台划掉。
        WorldMemory memory = memory();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        CollectedRecords records = new CollectedRecords();

        assertInstanceOf(ActionStatus.Done.class, makePickaxe(
                pickaxeSource(memory, craftingWhile(() -> placer.goneAt = PLACED_AT), placer), records));
        assertTrue(placer.takenBack.isEmpty(), "台子不在了就不去挖那一格");
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, PLACED_AT).isEmpty());
        assertEquals(List.of("收回临时摆的工作台：台子已经不在 3, 64, 3 了（被挖走或换成了别的方块），没东西可收"),
                records.attempts);
    }

    @Test
    void 背包塞满了_台子留在原地_不挖成地上的掉落物() {
        WorldMemory memory = memory();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        CollectedRecords records = new CollectedRecords();
        Runnable fillUp = () -> {
            while (backpack.usedSlots() < backpack.totalSlots()) backpack.add("minecraft:dirt", 64);
        };

        assertInstanceOf(ActionStatus.Done.class, makePickaxe(pickaxeSource(memory, craftingWhile(fillUp), placer),
                records));
        assertTrue(placer.takenBack.isEmpty(), "装不下就不拆");
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, PLACED_AT).isPresent(), "留着的台子照样记着，下次还能用");
        assertEquals(List.of("收回临时摆的工作台：背包里没地方装，台子留在 3, 64, 3"), records.attempts);
    }

    @Test
    void 收回时被打断_回来接着收() {
        // 挖台子挖到一半肚子饿了：先去吃一口，回来接着挖，不把台子丢在原地。
        WorldMemory memory = memory();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        RecipeSource recipeSource = pickaxeSource(memory, new MemoryBackedRuns(), placer);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));
        Action action = recipeSource.begin(request, offer, CONTEXT).orElseThrow();
        ActionStatus status = ActionStatus.running();
        for (long t = 0; t < 100 && status instanceof ActionStatus.Running; t++) {
            status = action.tick(new StubTick(t));
            if (placer.pauses == 0 && action.describe().contains("收回临时摆的工作台")) action.pause();
        }

        assertInstanceOf(ActionStatus.Done.class, status);
        assertEquals(1, placer.pauses, "收回那一步被打断过");
        assertTrue(placer.ticksAfterPause > 0, "回来接着推进收回");
        assertEquals(List.of(PLACED_AT), placer.takenBack);
        assertEquals(1, carriedTables());
    }

    @Test
    void 本来就记得的台子_做完不收() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        CollectedRecords records = new CollectedRecords();

        assertInstanceOf(ActionStatus.Done.class,
                makePickaxe(pickaxeSource(memory, new MemoryBackedRuns(), placer), records));
        assertEquals(0, placer.placed, "用附近那台，不另摆");
        assertTrue(placer.takenBack.isEmpty(), "别人的、原来就在的台子不动");
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, TABLE_AT).isPresent());
    }

    @Test
    void 就地摆下的熔炉_烧完留着不收() {
        WorldMemory memory = memory();
        MemoryBackedRuns runs = new MemoryBackedRuns();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        backpack.add("minecraft:raw_iron", 1);
        backpack.add("minecraft:coal", 1);
        backpack.add("minecraft:furnace", 1);
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.SMELTING),
                wanted -> List.of(ironSmelting()), memory, itemId -> itemId.equals("minecraft:coal") ? 1600 : 0,
                runs, backpack, offhand, tags, new CapturingNeeds(), placer, null);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertEquals(1, runs.crafted, "在刚放下的熔炉里烧");
        assertTrue(placer.takenBack.isEmpty(), "熔炉要关着界面等它烧，放下就留着");
        assertTrue(memory.recordAt(MemoryKind.WORKSTATION, PLACED_AT).isPresent());
    }

    @Test
    void 没有炉子要就地摆时_估算把炉子算进缺料和消耗_留下位置供后面复用() {
        WorldMemory memory = memory();
        PlacesWorkstation placer = new PlacesWorkstation(memory, true, backpack);
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.SMELTING),
                wanted -> List.of(ironSmelting()), memory, itemId -> 0,
                FakeRuns.READY, backpack, offhand, tags, new CapturingNeeds(), placer, null);
        WorldPosition here = WorldPosition.here(0, 64, 0);
        SourceContext context = SourceContext.unscoped(here, Permissions.DEFAULT);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, context));

        List<ItemRequest> missing = recipeSource.missingIngredients(request, offer, context, EstimationState.empty());
        assertTrue(missing.stream().anyMatch(need -> need.wanted().specifier().equals("minecraft:furnace")),
                "身上没炉子要去弄一台");
        Map<String, Long> changes = recipeSource.estimatedStockChanges(request, offer, context).orElseThrow();
        assertEquals(-1L, changes.get("minecraft:furnace"), "炉子放下就留在世界，要从背包扣掉");
        List<EstimationState.Station> stations = recipeSource.estimatedStations(request, offer, context);
        assertEquals(1, stations.size());
        EstimationState projected = EstimationState.empty().withStation(stations.getFirst());

        SourceContext next = SourceContext.unscoped(here, Permissions.DEFAULT).withProjection(projected);
        SourceQuote.Offer reused = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, next));
        assertTrue(recipeSource.missingIngredients(request, reused, next, projected).stream()
                .noneMatch(need -> need.wanted().specifier().equals("minecraft:furnace")),
                "后面一步直接用留下的炉子");
        assertEquals(0L, recipeSource.estimatedStockChanges(request, reused, next).orElseThrow()
                .getOrDefault("minecraft:furnace", 0L), "复用不再扣第二台炉子");
    }

    @Test
    void 烧得久的炉子装炉先走_回来取按完成刻算还要等多久() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:furnace", NOW);
        RecipeSource recipeSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.SMELTING),
                wanted -> List.of(ironSmelting()), memory, itemId -> itemId.equals("minecraft:coal") ? 1600 : 0,
                FakeRuns.READY, backpack, offhand, tags, new CapturingNeeds(), null, null);
        WorldPosition here = WorldPosition.here(0, 64, 0);
        SourceContext starting = SourceContext.unscoped(here, Permissions.DEFAULT).withLeavesLongCooking(true);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 16, "工具准备");

        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, starting));
        assertEquals(0, offer.cost().waitTicks(), "装炉先走，不在炉边等烧完");
        assertTrue(offer.risk().contains("装炉先走"), offer.risk());
        Map<String, Long> changes = recipeSource.estimatedStockChanges(request, offer, starting).orElseThrow();
        assertFalse(changes.containsKey("minecraft:iron_ingot"), "还没烧好，不能算进包");
        assertEquals(-16L, changes.get("minecraft:raw_iron"), "原料已经放进炉子扣掉");

        EstimationState.Station station = recipeSource.estimatedStations(request, offer, starting).getFirst();
        assertTrue(station.making());
        assertEquals(16, station.batch().productCount());
        long stepTicks = Math.round(offer.cost().workBlocks() / GoalEstimate.BLOCKS_PER_SECOND * 20);
        assertEquals(stepTicks + 16L * 200, station.batch().readyAtElapsedTicks());
        EstimationState projected = EstimationState.empty().advance(GoalEstimate.Ending.at(here, stepTicks))
                .withStation(station);
        SourceContext later = SourceContext.unscoped(here, Permissions.DEFAULT)
                .withLeavesLongCooking(true).withProjection(projected);

        SourceQuote.Offer pick = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, later));
        long arrivalTicks = Math.round(new AcquisitionCost(pick.cost().distanceBlocks(), 7).workBlocks()
                / GoalEstimate.BLOCKS_PER_SECOND * 20);
        assertEquals(Math.max(0, station.batch().readyAtElapsedTicks() - (stepTicks + arrivalTicks)),
                pick.cost().waitTicks(), "额外等待按完成刻减到达刻算");
        assertTrue(pick.risk().contains("还在烧"), pick.risk());
        assertTrue(recipeSource.missingIngredients(request, pick, later, projected).isEmpty());
        assertEquals(16L, recipeSource.estimatedStockChanges(request, pick, later).orElseThrow()
                .get("minecraft:iron_ingot"));
        assertFalse(recipeSource.estimatedStations(request, pick, later).getFirst().making(), "取走后清掉这炉");
    }

    @Test
    void 先做的木棍吃掉了镐头要的木板_差一点回手再补_不说原料不够() {
        // 实机（208 现象二前半）：空手做木镐，先做 4 块木板，又被木棍用掉 2 块，剩 2 块不够 3 块，
        // 手上还有原木却报"身上的原料不够做一份"。关口现在把缺的再补一轮。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        MakesPlanksAndSticks needs = new MakesPlanksAndSticks(backpack);
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(pickaxeRecipe()), memory,
                itemId -> 0, FakeRuns.READY, backpack, offhand, tags, needs);
        backpack.add("minecraft:oak_log", 3);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertEquals(List.of("minecraft:oak_planks×3", "minecraft:stick×2", "minecraft:oak_planks×1"),
                needs.asked, "木棍用掉一块板后，缺的一块板回手补上");
        assertEquals(1, countOf("minecraft:oak_log"), "补板用的还是手上的原木，不出门找替代");
    }

    @Test
    void 缺得一样多的做法_缺的原料近的先试() {
        // 实机（208 现象二后半）：补一块木板，1 格外就有丛林树、11 格外才有竹子，
        // 两种做法缺料一样多时按原料远近排先后，不去十格外挖替代品。
        tags.put("minecraft:jungle_planks", "minecraft:planks");
        tags.put("minecraft:bamboo_planks", "minecraft:planks");
        WorkstationRecipe bamboo = new WorkstationRecipe("minecraft:bamboo_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:bamboo_planks"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:bamboo"), 2)), true);
        WorkstationRecipe jungle = new WorkstationRecipe("minecraft:jungle_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:jungle_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:jungle_log"), 1)), true);
        List<String> asked = new ArrayList<>();
        // 问价：竹子 11 格，丛林原木 1 格；动手时竹子那一做法当场失败，丛林原木给一根。
        ItemNeeds needs = new ItemNeeds() {
            @Override public Optional<Double> nearestDistanceBlocks(ItemRequest request, Permissions permissions) {
                return Optional.of(request.wanted().specifier().equals("minecraft:bamboo") ? 11d : 1d);
            }

            @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions,
                    boolean includeMaking) {
                // 价照远近折成同一把尺子：近的丛林原木便宜，排法把它的做法排到头里。
                return Optional.of(request.wanted().specifier().equals("minecraft:bamboo") ? 11d : 1d);
            }

            @Override public Action actionFor(ItemRequest request, Permissions permissions) {
                asked.add(request.wanted().specifier());
                boolean bambooRun = request.wanted().specifier().equals("minecraft:bamboo");
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        if (bambooRun) {
                            return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND, "竹子够不着"));
                        }
                        backpack.add("minecraft:jungle_log", 1);
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "备" + request.wanted().describe();
                    }
                };
            }
        };
        // 竹板排在前面（模拟登记顺序），近的丛林树要排到它前面去。
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(bamboo, jungle), memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, needs);
        ItemRequest request = new ItemRequest(WantedItem.ofTag("minecraft:planks"), 1, "补镐头的料");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertEquals(List.of("minecraft:jungle_log"), asked, "先试原料近的做法，没去碰十格外的竹子");
    }

    @Test
    void 做法多过十二种_先按远近排再取() {
        // 实机：装了加木头的模组，木板几十种，附近只有云杉；原先先截前十二种再排远近，云杉排不进去，
        // 木板说"哪儿都拿不到"。现在全拿来排，近的云杉先试。
        List<WorkstationRecipe> recipes = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            String planks = "modwood:wood" + i + "_planks";
            tags.put(planks, "minecraft:planks");
            recipes.add(new WorkstationRecipe(planks, WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem(planks), 4,
                    List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("modwood:wood" + i + "_log"), 1)), true));
        }
        tags.put("minecraft:spruce_planks", "minecraft:planks");
        recipes.add(new WorkstationRecipe("minecraft:spruce_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:spruce_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:spruce_log"), 1)), true));
        List<String> asked = new ArrayList<>();
        ItemNeeds needs = new ItemNeeds() {
            @Override public Optional<Double> nearestDistanceBlocks(ItemRequest request, Permissions permissions) {
                return request.wanted().specifier().equals("minecraft:spruce_log") ? Optional.of(3d) : Optional.empty();
            }

            @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions,
                    boolean includeMaking) {
                // 近处就有的云杉问得出价，别种木头问不出：可得性排序把云杉排到头里，动手先试它。
                return request.wanted().specifier().equals("minecraft:spruce_log") ? Optional.of(3d) : Optional.empty();
            }

            @Override public Action actionFor(ItemRequest request, Permissions permissions) {
                asked.add(request.wanted().specifier());
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        backpack.add(request.wanted().specifier(), 1);
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "备" + request.wanted().describe();
                    }
                };
            }
        };
        RecipeSource recipeSource = new RecipeSource(wanted -> recipes, memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, needs);
        ItemRequest request = new ItemRequest(WantedItem.ofTag("minecraft:planks"), 1, "做箱子");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(request, CONTEXT));

        assertInstanceOf(ActionStatus.Done.class, runToEnd(recipeSource.begin(request, offer, CONTEXT).orElseThrow()));
        assertEquals("minecraft:spruce_log", asked.getFirst(), "先试附近有的云杉：" + asked);
    }

    @Test
    void 外层正要的东西不拿来当原料() {
        // 实机：要安山合金，内层去弄"合金块"（拆块做法要它），做块的配方要 9 个合金——外层正要的东西，不算做法，
        // 不再把刚做好的合金压成块白白压掉。
        WorkstationRecipe block = new WorkstationRecipe("create:andesite_alloy_block", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("create:andesite_alloy_block"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("create:andesite_alloy"), 9)), false);
        ItemNeeds needs = (request, permissions) -> new Action() {
            @Override public ActionStatus tick(TickContext context) {
                return ActionStatus.done();
            }

            @Override public String describe() {
                return "替身";
            }
        };
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(block), memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, needs);
        recipeSource.watchChain(() -> List.of(new ItemRequest(WantedItem.ofItem("create:andesite_alloy"), 38, "做轴")));
        SourceQuote quote = recipeSource.quote(
                new ItemRequest(WantedItem.ofItem("create:andesite_alloy_block"), 1, "拆成合金"), CONTEXT);
        assertInstanceOf(SourceQuote.Unavailable.class, quote, "做块要用外层正要的合金：不算做法");

        // 接上引擎的两段时照旧：合金到合金块中间没有备工具，做法不吃的外层里有合金，做块仍不算做法。
        ItemRequest alloy = new ItemRequest(WantedItem.ofItem("create:andesite_alloy"), 38, "做轴");
        ItemRequest alloyBlock = new ItemRequest(WantedItem.ofItem("create:andesite_alloy_block"), 1, "拆成合金");
        recipeSource.watchChain(() -> List.of(alloy, alloyBlock), () -> List.of(alloy, alloyBlock));
        assertInstanceOf(SourceQuote.Unavailable.class, recipeSource.quote(alloyBlock, CONTEXT),
                "没有备工具的一串整串都不吃");
    }

    @Test
    void 为做工具可以花更外层正在拿的东西() {
        // 实机 11-04：海边要 6 根橡木，先备斧头，斧头要木板。做法不吃的外层只到斧头为止，身上的橡木能做木板；
        // 同一串没有备工具那一层时（外层整串都算），橡木照旧不拿来当原料。
        WorkstationRecipe planks = new WorkstationRecipe("minecraft:oak_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:oak_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:oak_log"), 1)), true);
        backpack.add("minecraft:oak_log", 4);
        ItemNeeds needs = (request, permissions) -> new Action() {
            @Override public ActionStatus tick(TickContext context) {
                return ActionStatus.done();
            }

            @Override public String describe() {
                return "替身";
            }
        };
        RecipeSource recipeSource = new RecipeSource(wanted -> List.of(planks), memory(),
                itemId -> 0, new InventoryRuns(), backpack, offhand, tags, needs);
        ItemRequest logs = new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 6, "砍树");
        ItemRequest axe = new ItemRequest(WantedItem.ofItem("minecraft:wooden_axe"), 1, "成批砍树前先备一把顺手的工具");
        ItemRequest wanted = new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 3, "斧头的木板");
        recipeSource.watchChain(() -> List.of(logs, axe, wanted), () -> List.of(axe, wanted));
        SourceQuote forAxe = recipeSource.quote(wanted, CONTEXT);
        assertInstanceOf(SourceQuote.Offer.class, forAxe, "为斧头做木板可以用身上的橡木：" + forAxe);

        recipeSource.watchChain(() -> List.of(logs, axe, wanted), () -> List.of(logs, axe, wanted));
        assertInstanceOf(SourceQuote.Unavailable.class, recipeSource.quote(wanted, CONTEXT),
                "没有备工具那一层时橡木照旧不吃");
    }

    @Test
    void 染成品配方还缺料时排在直配后面() {
        // 实机 10-15/10-16：要品红床，直配（3 品红羊毛+3 木板）缺 2 块羊毛、染床配方（染料+任一张别的床）
        // 只缺一张床，缺料数排序让引擎先去"弄一张白床再染色"，白床又要白羊毛、白染料、杀骷髅，整晚没做成。
        // 现在同类改造还缺料时排直配后面；身上的床现成能改时它照常最快（见下一个场景）。
        for (String color : List.of("white", "black", "red")) {
            tags.put("minecraft:" + color + "_bed", "minecraft:beds");
            tags.put("minecraft:" + color + "_wool", "minecraft:wool");
        }
        tags.put("minecraft:magenta_bed", "minecraft:beds");
        tags.put("minecraft:magenta_wool", "minecraft:wool");
        tags.put("minecraft:magenta_dye", "minecraft:dyes");
        WorkstationRecipe direct = new WorkstationRecipe("minecraft:magenta_bed", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:magenta_bed"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:magenta_wool"), 3),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:spruce_planks"), 3)));
        WorkstationRecipe dye = new WorkstationRecipe("minecraft:dye_magenta_bed", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:magenta_bed"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:magenta_dye"), 1),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:white_bed"), 1,
                                List.of("minecraft:white_bed", "minecraft:black_bed", "minecraft:red_bed"))));
        backpack.add("minecraft:magenta_wool", 1);
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        // 染床配方排在读取接口给出的第一位，排序要能把直配翻到前面。
        SourceQuote quote = source(memory, wanted -> List.of(dye, direct), new CapturingNeeds())
                .quote(new ItemRequest(WantedItem.ofItem("minecraft:magenta_bed"), 1, "睡觉"), CONTEXT);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, quote);
        assertEquals("minecraft:magenta_bed", offer.hint(), "直配优先，不先绕去弄一张别的颜色的床");
    }

    @Test
    void 身上的床现成能改时染色配方照常最快() {
        // 身上有一张白床和品红染料：染一下就是品红床，不必为"缺 3 块品红羊毛"的直配去打羊。
        for (String color : List.of("white", "black", "red")) {
            tags.put("minecraft:" + color + "_bed", "minecraft:beds");
        }
        tags.put("minecraft:magenta_bed", "minecraft:beds");
        tags.put("minecraft:magenta_dye", "minecraft:dyes");
        WorkstationRecipe direct = new WorkstationRecipe("minecraft:magenta_bed", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:magenta_bed"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:magenta_wool"), 3),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:spruce_planks"), 3)));
        WorkstationRecipe dye = new WorkstationRecipe("minecraft:dye_magenta_bed", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:magenta_bed"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:magenta_dye"), 1),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:white_bed"), 1,
                                List.of("minecraft:white_bed", "minecraft:black_bed", "minecraft:red_bed"))));
        backpack.add("minecraft:white_bed", 1);
        backpack.add("minecraft:magenta_dye", 1);
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        SourceQuote quote = source(memory, wanted -> List.of(direct, dye), new CapturingNeeds())
                .quote(new ItemRequest(WantedItem.ofItem("minecraft:magenta_bed"), 1, "睡觉"), CONTEXT);
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, quote);
        assertEquals("minecraft:dye_magenta_bed", offer.hint(), "身上的料现成能改，染色一步到位");
    }

    private int countOf(String itemId) {
        return backpack.stacks().stream()
                .filter(stack -> stack.itemId().equals(itemId))
                .mapToInt(BackpackStack::count)
                .sum();
    }

    /** 做镐的配方：镐头那格给什么、要三件，加两根木棍；摆得进合成格，测试里省去工作台。 */
    private static WorkstationRecipe pickaxe(String material, WantedItem head) {
        return new WorkstationRecipe("minecraft:" + material + "_pickaxe", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:" + material + "_pickaxe"), 1,
                List.of(new WorkstationRecipe.IngredientStack(head, 3),
                        new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:stick"), 2)), true);
    }

    @Test
    void 空背包要镐子_原料近的木镐排在金镐前面() {
        // 实机：空背包开局备工具，几种做法缺料一样多、报价分不出差别，捡了注册表靠前的金镐——
        // 而挖金矿又要铁镐，转回了圈。现在按材料可得性排：木镐的木板、木棍是近处树上就有的，
        // 金锭要从更深的金矿来，金镐整体排在后面。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        RecipeSource recipeSource = source(memory, wanted -> List.of(
                        pickaxe("golden", WantedItem.ofItem("minecraft:gold_ingot")),
                        pickaxe("wooden", WantedItem.ofTag("minecraft:planks"))),
                new PricedNeeds(Map.of("minecraft:gold_ingot", 41.0,
                                "#minecraft:planks", 36.0, "minecraft:stick", 36.0), Set.of()));
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(
                new ItemRequest(WantedItem.ofTag("minecraft:pickaxes"), 1, "挖石头"), CONTEXT));
        assertEquals("minecraft:wooden_pickaxe", offer.hint());
    }

    @Test
    void 原料已确认拿不到的做法跳过_排下一条() {
        // 实机：要铁锭，报了"备齐原料后在背包里做铁锭"，可原料是原铁——挖原铁本身要镐，这条路走不通。
        // 引擎问遍各来源确认原铁拿不到之后，这条做法整条让位给原料拿得到的下一条。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        WorkstationRecipe fromRaw = new WorkstationRecipe("minecraft:iron_ingot_from_raw_iron",
                WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:raw_iron"), 1)), true);
        WorkstationRecipe fromNuggets = new WorkstationRecipe("minecraft:iron_ingot_from_nuggets",
                WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:iron_nugget"), 9)), true);
        RecipeSource recipeSource = source(memory, wanted -> List.of(fromRaw, fromNuggets),
                new PricedNeeds(Map.of(), Set.of("minecraft:raw_iron")));
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"), CONTEXT));
        assertEquals("minecraft:iron_ingot_from_nuggets", offer.hint(), "原铁拿不到，不再报拿原铁来做的方案");
    }

    @Test
    void 唯一的做法原料拿不到_如实说配方原料无从取得() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        WorkstationRecipe fromRaw = new WorkstationRecipe("minecraft:iron_ingot_from_raw_iron",
                WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem("minecraft:iron_ingot"), 1,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:raw_iron"), 1)), true);
        RecipeSource recipeSource = source(memory, wanted -> List.of(fromRaw),
                new PricedNeeds(Map.of(), Set.of("minecraft:raw_iron")));
        SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class,
                recipeSource.quote(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"), CONTEXT));
        assertTrue(unavailable.reason().contains("配方原料无从取得"), unavailable.reason());
    }

    /** 任意木板的两条做法：竹木板排在前面（模拟注册顺序），原料是深箱里的竹子；樱桃木板原料是眼前的树。 */
    private static List<WorkstationRecipe> bambooAndCherryPlanks() {
        WorkstationRecipe bamboo = new WorkstationRecipe("minecraft:bamboo_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:bamboo_planks"), 2,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:bamboo_block"), 1)), true);
        WorkstationRecipe cherry = new WorkstationRecipe("minecraft:cherry_planks", WorkstationRecipe.Kind.CRAFTING,
                WantedItem.ofItem("minecraft:cherry_planks"), 4,
                List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:cherry_log"), 1)), true);
        return List.of(bamboo, cherry);
    }

    @Test
    void 有的原料附近的方块还没扫完_答还在看现场_不按注册顺序捡深箱那条() {
        // 实机：刚到樱桃林，方块扫描没扫完，樱桃原木问不出价；记得的深箱永远问得出价——
        // 原先"问不出按最贵垫底"让排不出先后的做法落到注册顺序上，捡了竹木板，
        // 为两块板去三百多格外深箱绕路，眼前满林的树不看。现在答还在看现场，让引擎等扫完再挑。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        RecipeSource recipeSource = source(memory, wanted -> bambooAndCherryPlanks(),
                new PricedNeeds(Map.of("minecraft:bamboo_block", 326.0), Set.of(), Set.of("minecraft:cherry_log")));
        SourceQuote.NotYet notYet = assertInstanceOf(SourceQuote.NotYet.class, recipeSource.quote(
                new ItemRequest(WantedItem.ofTag("minecraft:planks"), 2, "做木剑"), CONTEXT));
        assertTrue(notYet.reason().contains("还没扫完"), notYet.reason());
    }

    @Test
    void 扫完了_眼前樱桃树的做法排到深箱竹木板前面() {
        // 同一个现场的下一刻：扫描完了，樱桃原木就在几格外——材料可得性把竹木板（原料在三百格外）排到后面。
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        RecipeSource recipeSource = source(memory, wanted -> bambooAndCherryPlanks(),
                new PricedNeeds(Map.of("minecraft:bamboo_block", 326.0, "minecraft:cherry_log", 5.0), Set.of()));
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, recipeSource.quote(
                new ItemRequest(WantedItem.ofTag("minecraft:planks"), 2, "做木剑"), CONTEXT));
        assertEquals("minecraft:cherry_planks", offer.hint(), "眼前的树近，不再绕去深箱");
    }

    @Test
    void 问价预算耗尽后多候选标签立即停止继续展开剩余候选() {
        WorldMemory memory = memory();
        memory.rememberWorkstationUsed(TABLE_AT, "minecraft:crafting_table", NOW);
        List<WorkstationRecipe> candidates = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String out = "minecraft:food_" + i;
            String ing = "minecraft:raw_" + i;
            candidates.add(new WorkstationRecipe("recipe_" + i, WorkstationRecipe.Kind.CRAFTING,
                    WantedItem.ofItem(out), 1,
                    List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem(ing), 1)), true));
        }
        int[] asked = {0};
        boolean[] exhausted = {false};
        ItemNeeds budgetedNeeds = new ItemNeeds() {
            @Override public Action actionFor(ItemRequest request, Permissions permissions) {
                throw new UnsupportedOperationException();
            }
            @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions,
                    boolean includeMaking) {
                asked[0]++;
                if (asked[0] >= 2) exhausted[0] = true;
                return Optional.of(10.0);
            }
            @Override public boolean quoteBudgetExhausted() {
                return exhausted[0];
            }
        };
        RecipeSource recipeSource = source(memory, wanted -> candidates, budgetedNeeds);
        SourceQuote quote = recipeSource.quote(
                new ItemRequest(WantedItem.ofTag("maicraft:foods/edible"), 1, "找吃的"), CONTEXT);
        assertInstanceOf(SourceQuote.Offer.class, quote, () -> "实际返回: " + quote);
        assertEquals(2, asked[0], "预算耗尽后不得继续对剩余 4 条候选发起原料问价");
    }

    @Test
    void 预计临时摆工作台做镐_用完收回不扣工作台() {
        WorldMemory memory = memory();
        var source = pickaxeSource(memory, FakeRuns.READY, new PlacesWorkstation(memory, true, backpack));
        var want = new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "做镐");
        var offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(want, CONTEXT));
        var stock = source.estimatedStockChanges(want, offer, CONTEXT).orElseThrow();
        assertEquals(0L, stock.getOrDefault("minecraft:crafting_table", 0L));
        assertEquals(1L, stock.get("minecraft:wooden_pickaxe"));
    }
}
