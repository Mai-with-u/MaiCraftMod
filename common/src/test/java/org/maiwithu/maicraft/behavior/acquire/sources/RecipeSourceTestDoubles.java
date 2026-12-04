// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.ArrayList;
import java.util.function.Consumer;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.SetsUpWorkstation;
import org.maiwithu.maicraft.behavior.acquire.cook.RecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.cook.MenuRecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;

/** 做出来的来源测试（RecipeSourceTest）的离线替身：问价与备料、现场动手、摆台与收台都从这里拿，替身行为只在这一处定义。 */
final class RecipeSourceTestDoubles {

    static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    /** 替身：记下递归进来的内部需求，动作当场做完——只核对备料的用途与数量。 */
    static final class CapturingNeeds implements ItemNeeds {
        final List<ItemRequest> asked = new ArrayList<>();

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            asked.add(request);
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "备" + request.wanted().describe();
                }
            };
        }
    }

    /**
     * 替身：原料问价按用例配置的价目表答，没配的等于各来源都不应价；再记哪几样已确认拿不到。
     * 备料的动作照 CapturingNeeds 的样子当场做完、记下要了什么。
     */
    static final class PricedNeeds implements ItemNeeds {
        private final Map<String, Double> prices;
        private final Set<String> unobtainable;
        /** 价问不出来、且是"附近的方块还没扫完"的那几样：分辨"真没有来路"与"还没看完"。 */
        private final Set<String> stillLooking;

        PricedNeeds(Map<String, Double> prices, Set<String> unobtainable) {
            this(prices, unobtainable, Set.of());
        }

        PricedNeeds(Map<String, Double> prices, Set<String> unobtainable, Set<String> stillLooking) {
            this.prices = prices;
            this.unobtainable = unobtainable;
            this.stillLooking = stillLooking;
        }

        @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions,
                boolean includeMaking) {
            Double price = prices.get(request.wanted().specifier());
            return price == null ? Optional.empty() : Optional.of(price);
        }

        @Override public boolean priceStillLooking(ItemRequest request, Permissions permissions,
                boolean includeMaking) {
            return stillLooking.contains(request.wanted().specifier());
        }

        @Override public boolean knownUnobtainable(WantedItem wanted) {
            return unobtainable.contains(wanted.specifier());
        }

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "备" + request.wanted().describe();
                }
            };
        }
    }

    /** 替身：动手做的现场动作，永远接得上，一步做完。 */
    static final class FakeRuns implements RecipeRuns {
        static final FakeRuns READY = new FakeRuns();

        @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                Permissions permissions, TaskRecords records) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "做一次";
                }
            });
        }
    }

    /** 替身：会在背包合成格里做的现场动作，记下有没有走背包这条路、拿到了谁的记账口。 */
    static final class InventoryRuns implements RecipeRuns {
        int inInventory;
        int atStation;
        TaskRecords recordsSeen;

        @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                Permissions permissions, TaskRecords records) {
            atStation++;
            recordsSeen = records;
            return Optional.of(done("在工作台上做"));
        }

        @Override public boolean craftsInInventory() {
            return true;
        }

        @Override public Optional<Action> runInInventory(WorkstationRecipe recipe, int times, TaskRecords records) {
            inInventory++;
            recordsSeen = records;
            return Optional.of(done("在背包里做"));
        }

        private static Action done(String what) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return what;
                }
            };
        }
    }

    /** 替身：在背包里做木板——身上有哪种原木就扣一根、加四块那种木板，没有就说缺料。 */
    record MakesPlanks(FakeBackpack backpack) implements RecipeRuns {
        @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                Permissions permissions, TaskRecords records) {
            return runInInventory(recipe, times, records);
        }

        @Override public boolean craftsInInventory() {
            return true;
        }

        @Override public Optional<Action> runInInventory(WorkstationRecipe recipe, int times, TaskRecords records) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    String log = recipe.ingredients().getFirst().item().itemId();
                    if (!backpack.take(log, 1)) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM, "身上没有" + log));
                    }
                    backpack.add(recipe.result().itemId(), 4);
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "做" + recipe.result().describe();
                }
            });
        }
    }

    /** 收回台子时现场的三种结局：挖下来捡回包里、挖下来了掉的没捡到、挖不下来。 */
    enum TakeBackEnding { POCKETED, DROP_LEFT, STUCK }

    /**
     * 替身：摆工作台就是从背包扣一台、往世界记忆里记下它的位置（生产实现摆好并记，摆没记下等于白摆），
     * 落点照实告诉来源；收回按给定的结局改背包与"世界"。
     */
    static final class PlacesWorkstation implements SetsUpWorkstation {
        private final FakeBackpack backpack;
        private final WorldMemory memory;
        private final boolean remember;
        int placed;
        /** 这一格记着的台子在世界里已经没了。 */
        WorldPosition goneAt;
        /** 收回时的结局；收过哪几格。 */
        TakeBackEnding ending = TakeBackEnding.POCKETED;
        final List<WorldPosition> takenBack = new ArrayList<>();
        /** 收回那一步被打断过几次、打断后又推进了几刻。 */
        int pauses;
        int ticksAfterPause;

        @Override public boolean gone(WorldPosition at, String blockType) {
            return at.equals(goneAt);
        }

        PlacesWorkstation(WorldMemory memory, boolean remember, FakeBackpack backpack) {
            this.memory = memory;
            this.remember = remember;
            this.backpack = backpack;
        }

        @Override public Optional<Action> placeNearby(String blockType, Consumer<WorldPosition> placedAt) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    placed++;
                    backpack.take(blockType, 1);
                    WorldPosition at = new WorldPosition(3, 64, 3, null);
                    if (remember) {
                        memory.workstationSeen(at, blockType, NOW);
                    }
                    placedAt.accept(at);
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "在身边放下工作台";
                }
            });
        }

        // 收回要走两刻：第一刻走到跟前，第二刻挖下来、捡起掉落物（或按给定结局失败）。
        @Override public Optional<Action> takeBack(WorldPosition at, Permissions permissions) {
            return Optional.of(new Action() {
                private int ticks;

                @Override public ActionStatus tick(TickContext context) {
                    if (pauses > 0) ticksAfterPause++;
                    if (++ticks < 2) return ActionStatus.progressed();
                    takenBack.add(at);
                    switch (ending) {
                        case POCKETED -> {
                            goneAt = at;
                            backpack.add("minecraft:crafting_table", 1);
                            return ActionStatus.done();
                        }
                        case DROP_LEFT -> {
                            goneAt = at;
                            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "掉落物没捡到"));
                        }
                        default -> {
                            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "挖了十五秒都没挖下来"));
                        }
                    }
                }

                @Override public void pause() {
                    pauses++;
                }

                @Override public String describe() {
                    return "收回工作台";
                }
            });
        }
    }

    /** 替身：和生产实现一个规矩，动手那一刻才从记忆里找台子；找得到就做一次，找不到接不上。 */
    static final class MemoryBackedRuns implements RecipeRuns {
        private final WorldMemory memory;
        int crafted;

        MemoryBackedRuns(WorldMemory memory) {
            this.memory = memory;
        }

        @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                Permissions permissions, TaskRecords records) {
            return Optional.of(craftAction());
        }

        @Override public Optional<Action> runAtRememberedStation(WorkstationRecipe recipe, int times,
                Permissions permissions, TaskRecords records) {
            boolean remembered = memory.allRecords().stream()
                    .anyMatch(record -> record.kind() == MemoryKind.WORKSTATION
                            && MenuRecipeRuns.workstationBlockType(recipe.kind()).equals(record.blockType()));
            return remembered ? Optional.of(craftAction()) : Optional.empty();
        }

        private Action craftAction() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    crafted++;
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "在工作台上做";
                }
            };
        }
    }

    /** 替身：在刚摆的台上做一次，做的时候现场顺带变了（台子被人挖走、做出来的东西把背包塞满）。 */
    static RecipeRuns craftingWhile(Runnable meanwhile) {
        return new RecipeRuns() {
            @Override public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times,
                    Permissions permissions, TaskRecords records) {
                return Optional.empty();
            }

            @Override public Optional<Action> runAtRememberedStation(WorkstationRecipe recipe, int times,
                    Permissions permissions, TaskRecords records) {
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        meanwhile.run();
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "在工作台上做";
                    }
                });
            }
        };
    }

    /** 替身：备原料的动作照实改背包——做木板扣一根原木加四块板，做木棍扣两块板加四根棍；记下每回要了什么。 */
    static final class MakesPlanksAndSticks implements ItemNeeds {
        private final FakeBackpack backpack;
        final List<String> asked = new ArrayList<>();

        MakesPlanksAndSticks(FakeBackpack backpack) {
            this.backpack = backpack;
        }

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            asked.add(request.wanted().specifier() + "×" + request.count());
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    String wanted = request.wanted().specifier();
                    if (wanted.equals("minecraft:oak_planks")) {
                        backpack.take("minecraft:oak_log", 1);
                        backpack.add("minecraft:oak_planks", 4);
                    } else if (wanted.equals("minecraft:stick")) {
                        backpack.take("minecraft:oak_planks", 2);
                        backpack.add("minecraft:stick", 4);
                    }
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "备" + request.wanted().describe();
                }
            };
        }
    }
}
