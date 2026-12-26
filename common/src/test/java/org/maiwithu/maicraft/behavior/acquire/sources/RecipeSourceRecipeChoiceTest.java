// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.RecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 配方选择权：obtain 的 recipe 参数点名硬选择（缺料按它报、不换别的做法）；没点名时原料可得性档位参与排序，
 * 排头失败自动降级试下一条做法，全败才报总失败。场景取自场107：下界合金锭总走块拆锭深链，
 * 原料就在网里的"4 碎片 + 4 金锭"直配方排不上也轮不到。
 */
class RecipeSourceRecipeChoiceTest {

    private static final SourceContext CONTEXT = SourceContext.unscoped(WorldPosition.here(0, 64, 0), Permissions.DEFAULT);

    /** 块拆锭深链：1 个下界合金块拆 9 锭，块本身要 9 个锭合成——循环链，实机上确认拿不到。 */
    private static final WorkstationRecipe FROM_BLOCK = new WorkstationRecipe("minecraft:netherite_ingot_from_netherite_block",
            WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem("minecraft:netherite_ingot"), 9,
            List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:netherite_block"), 1)), true);

    /** 直配方：4 碎片加 4 金锭出 1 锭，原料在 ME 网络里现成。 */
    private static final WorkstationRecipe DIRECT = new WorkstationRecipe("minecraft:netherite_ingot",
            WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem("minecraft:netherite_ingot"), 1,
            List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:netherite_scrap"), 4),
                    new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:gold_ingot"), 4)), true);

    @TempDir Path temp;

    private final FakeBackpack backpack = new FakeBackpack(36);
    private final FakeOffhand offhand = new FakeOffhand();
    private final FakeTags tags = new FakeTags();
    /** 引擎的两种"拿不到"分开：knownUnobtainable 是问价阶段确认没来路（会把配方整个划掉），
     * failsProvision 是动手备料时才失败的（配方留在候选里，失败后轮到下一条）。 */
    private final Set<String> unobtainable = new HashSet<>();
    private final Set<String> failsProvision = new HashSet<>();
    private final Map<String, Double> prices = new HashMap<>();
    private final List<String> made = new ArrayList<>();
    private final List<String> attemptedProvision = new ArrayList<>();

    private RecipeSource source() {
        return source(Set.of(WorkstationRecipe.Kind.CRAFTING, WorkstationRecipe.Kind.SMELTING,
                WorkstationRecipe.Kind.BLASTING, WorkstationRecipe.Kind.SMOKING, WorkstationRecipe.Kind.STONECUTTING));
    }

    private RecipeSource source(Set<WorkstationRecipe.Kind> kinds) {
        ItemNeeds needs = new ItemNeeds() {
            @Override public Action actionFor(ItemRequest request, Permissions permissions) {
                attemptedProvision.add(request.wanted().specifier() + "×" + request.count());
                boolean impossible = failsProvision.contains(request.wanted().specifier());
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        if (impossible) {
                            return ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM,
                                    request.wanted().specifier() + " 哪个来路都没有"));
                        }
                        backpack.add(request.wanted().itemId(), request.count());
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "弄" + request.wanted().describe();
                    }
                };
            }

            @Override public boolean knownUnobtainable(WantedItem wanted) {
                return unobtainable.contains(wanted.specifier());
            }

            @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions,
                    boolean includeMaking) {
                Double price = prices.get(request.wanted().itemId());
                return Optional.ofNullable(price);
            }
        };
        RecipeRuns runs = new RecipeRuns() {
            @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                    Permissions permissions, TaskRecords records) {
                return Optional.empty();
            }

            @Override public boolean craftsInInventory() {
                return true;
            }

            @Override public Optional<Action> runInInventory(WorkstationRecipe recipe, int times, TaskRecords records) {
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        made.add(recipe.id());
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "做" + recipe.id();
                    }
                });
            }
        };
        return new RecipeSource(kinds, wanted -> wanted.matches("minecraft:netherite_ingot", Set.of())
                ? List.of(FROM_BLOCK, DIRECT) : List.of(),
                new WorldMemory(new DocumentStore(temp.resolve("state.sqlite")), "world-1"),
                itemId -> 0, runs, backpack, offhand, tags, needs, null, null);
    }

    private ActionStatus runToEnd(Action action) {
        ActionStatus status = ActionStatus.running();
        for (int tick = 0; tick < 50 && status instanceof ActionStatus.Running; tick++) {
            status = action.tick(null);
        }
        return status;
    }

    @Test
    void 没点名时_缺的弄不来的深链排到缺得多但来路现成的后面() {
        // 块问不出价（引擎确认不了也问不出来），碎片金锭问得出价：直配方排前，哪怕缺 8 件比深链的缺 1 件多。
        Map<String, Double> priced = Map.of("minecraft:netherite_scrap", 5.0, "minecraft:gold_ingot", 2.0);
        withPrices(priced);
        RecipeSource source = source();
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "做下界合金锭");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(request, CONTEXT));
        assertEquals("minecraft:netherite_ingot", offer.hint());
    }

    @Test
    void 排头的深链缺料失败_自动降级试下一条直配方() {
        // 两样的价都问不出，深链缺 1 件排头；动手备料时块弄不来，自动换直配方，碎片金锭当场备齐做出来。
        withPrices(Map.of());
        failsProvision.add("minecraft:netherite_block");
        RecipeSource source = source();
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "做下界合金锭");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(request, CONTEXT));
        Action action = source.begin(request, offer, CONTEXT).orElseThrow();
        assertInstanceOf(ActionStatus.Done.class, runToEnd(action));
        assertEquals(List.of("minecraft:netherite_ingot"), made, "深链失败后应轮到直配方");
        assertTrue(attemptedProvision.contains("minecraft:netherite_block×1"), "排头的深链先试过");
    }

    @Test
    void 全部候选都缺料才报总失败_每条差什么一并交代() {
        withPrices(Map.of());
        failsProvision.add("minecraft:netherite_block");
        failsProvision.add("minecraft:netherite_scrap");
        failsProvision.add("minecraft:gold_ingot");
        RecipeSource source = source();
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "做下界合金锭");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(request, CONTEXT));
        Action action = source.begin(request, offer, CONTEXT).orElseThrow();
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, runToEnd(action));
        assertTrue(failed.problem().headline().contains("种做法都没做成"), failed.problem().headline());
        assertTrue(failed.problem().message().contains("minecraft:netherite_ingot_from_netherite_block"),
                failed.problem().message());
        assertTrue(made.isEmpty());
    }

    @Test
    void 点名的配方缺料_按它报缺什么_不换别的做法() {
        failsProvision.add("minecraft:netherite_scrap");
        failsProvision.add("minecraft:gold_ingot");
        RecipeSource source = source();
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "照查到的配方做",
                List.of(), "minecraft:netherite_ingot");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(request, CONTEXT));
        assertEquals("minecraft:netherite_ingot", offer.hint());
        Action action = source.begin(request, offer, CONTEXT).orElseThrow();
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, runToEnd(action));
        assertTrue(failed.problem().headline().contains("点名要做的配方 minecraft:netherite_ingot"),
                failed.problem().headline());
        assertTrue(made.isEmpty(), "硬选择不降级：别的做法不该被试");
    }

    @Test
    void 点名的配方原料齐_照它做() {
        RecipeSource source = source();
        backpack.add("minecraft:netherite_scrap", 8);
        backpack.add("minecraft:gold_ingot", 8);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "照查到的配方做",
                List.of(), "minecraft:netherite_ingot");
        SourceQuote.Offer offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(request, CONTEXT));
        Action action = source.begin(request, offer, CONTEXT).orElseThrow();
        assertInstanceOf(ActionStatus.Done.class, runToEnd(action));
        assertEquals(List.of("minecraft:netherite_ingot"), made);
    }

    @Test
    void 点名的配方不存在_报原因不静默换() {
        RecipeSource source = source();
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "照查到的配方做",
                List.of(), "minecraft:no_such_recipe");
        SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class,
                source.quote(request, CONTEXT));
        assertTrue(unavailable.reason().contains("minecraft:no_such_recipe"), unavailable.reason());
        assertTrue(unavailable.reason().contains("不存在"), unavailable.reason());
    }

    @Test
    void 点名的配方不产出该物品_报原因() {
        RecipeSource source = source();
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:gold_ingot"), 1, "照查到的配方做",
                List.of(), "minecraft:netherite_ingot");
        SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class,
                source.quote(request, CONTEXT));
        assertTrue(unavailable.reason().contains("不做出"), unavailable.reason());
    }

    @Test
    void 点名的配方属于别的设施种类_报原因() {
        // 这条来源只认烧炼（via=smelt 的那一份）：点名合成台的配方，报清是设施种类对不上，不冒充没有配方。
        RecipeSource source = source(Set.of(WorkstationRecipe.Kind.SMELTING));
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:netherite_ingot"), 1, "照查到的配方做",
                List.of(), "minecraft:netherite_ingot");
        SourceQuote.Unavailable unavailable = assertInstanceOf(SourceQuote.Unavailable.class,
                source.quote(request, CONTEXT));
        assertTrue(unavailable.reason().contains("工作台"), unavailable.reason());
        assertTrue(unavailable.reason().contains("途径"), unavailable.reason());
    }

    private void withPrices(Map<String, Double> priced) {
        prices.putAll(priced);
    }
}
