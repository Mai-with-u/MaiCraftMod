// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.acquire.mining.MinableSpot;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.mining.ScansMinables;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.permission.ReadsOwnHome;
import org.maiwithu.maicraft.behavior.permission.SeesVillagers;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 采掘的同一趟顺手采：主需求挖煤时，同一张要货单里还缺的铁、预留还差的铁，现场看得见、
 * 许可准挖、判断说划算，才并进同一批挖；够不着、没带预算账、落在建筑档案图上、耐久不够的
 * 都不顺手采，主需求照常。判断的刻数与预算规则在 AlongTheWayMiningTest 里验，这里只验来源这一侧的接法。
 */
class MiningAlongTheWayTest {

    private static final WorldPosition HERE = new WorldPosition(0, 64, 0, "minecraft:overworld");
    private static final String COAL = "minecraft:coal";
    private static final String IRON = "minecraft:raw_iron";

    private final FakeBackpack backpack = new FakeBackpack(36);
    private final FakeOffhand offhand = new FakeOffhand();
    private final FakeTags tags = new FakeTags();
    private final List<String> attempts = new ArrayList<>();
    /** 结果句带上的完整说明（重复尝试的合并计数在里面），与 attempts 一一对应。 */
    private final List<String> attemptNotes = new ArrayList<>();
    private final List<List<BlockPos>> batches = new ArrayList<>();
    private Predicate<BlockPos> mayChain;
    private final TaskRecords records = new TaskRecords() {
        @Override public void change(Change change) {}

        @Override public void unconfirmed(Change change) {}

        @Override public void attempt(String tried, String whatHappened) {
            attempts.add(tried);
            attemptNotes.add(whatHappened);
        }
    };

    private final List<MinableSpot> visible = new ArrayList<>();

    // 掉落按这批现场的方块来，移动测试里的矿也能核对收到的物品。
    private void pickUp(BlockPos cell) {
        visible.stream().filter(spot -> spot.pos().equals(cell)).findFirst()
                .ifPresent(spot -> backpack.add(spot.droppedItem(), 1));
    }

    /** 会掉想掉的东西的方块：按掉落物对上想要的东西才算候选，别的来源问它只回自己的矿。 */
    private final class ByDrop implements ScansMinables {
        private final List<MinableSpot> spots;
        private final ReadsItemTags tags;

        ByDrop(List<MinableSpot> spots, ReadsItemTags tags) {
            this.spots = spots;
            visible.addAll(spots);
            this.tags = tags;
        }

        private boolean drops(WantedItem wanted, MinableSpot spot) {
            return wanted.matches(spot.droppedItem(), tags.tagsOf(spot.droppedItem()));
        }

        @Override public List<MinableSpot> minable(WantedItem wanted, DropsFrom dropsFrom,
                WorldPosition center, int radiusBlocks) {
            return spots.stream().filter(spot -> drops(wanted, spot)).toList();
        }

        @Override public boolean anyBlockDrops(WantedItem wanted, DropsFrom dropsFrom) {
            return spots.stream().anyMatch(spot -> drops(wanted, spot));
        }

        @Override public boolean scanComplete() {
            return true;
        }

        @Override public boolean buriedUnderfoot(WantedItem wanted) {
            return false;
        }

        @Override public boolean dropsWanted(WantedItem wanted, DropsFrom dropsFrom, String blockTypeId) {
            return spots.stream().anyMatch(spot -> spot.blockType().equals(blockTypeId));
        }

        @Override public Optional<String> depositOre(WantedItem wanted) {
            return Optional.empty();
        }

        @Override public Optional<String> minableAt(WantedItem wanted, DropsFrom dropsFrom, BlockPos pos) {
            return spots.stream().filter(spot -> spot.pos().equals(pos) && drops(wanted, spot))
                    .map(MinableSpot::blockType).findFirst();
        }
    }

    /** 挖一格记一格：一批记一次，好核对主需求与顺手采的是不是同一批。 */
    private final class Digs implements CollectsBlocks {
        @Override public Optional<Action> collect(BlockPos target, Permissions permissions) {
            return collectBatch(List.of(target), permissions);
        }

        // 一起核对要挖的格和允许连锁的范围，防止未选中的矿从连锁判断混进来。
        @Override public Optional<Action> collectBatch(List<BlockPos> cells, Permissions permissions,
                Predicate<BlockPos> chainable) {
            mayChain = chainable;
            return collectBatch(cells, permissions);
        }

        @Override public Optional<Action> collectBatch(List<BlockPos> cells, Permissions permissions) {
            batches.add(List.copyOf(cells));
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    cells.forEach(MiningAlongTheWayTest.this::pickUp);
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "收 " + cells.size() + " 格";
                }
            });
        }
    }

    /** 挖的时候某些格走不到或挖不下来：把跳过的格报给调用方（记进刚试过做不成的账），其余照常收完、整批算成。 */
    private final class DigsAndGivesUp implements CollectsBlocks {
        private final List<BlockPos> givenUpCells;

        DigsAndGivesUp(List<BlockPos> givenUpCells) {
            this.givenUpCells = givenUpCells;
        }

        @Override public Optional<Action> collect(BlockPos target, Permissions permissions) {
            return collectBatch(List.of(target), permissions);
        }

        @Override public Optional<Action> collectBatch(List<BlockPos> cells, Permissions permissions,
                Predicate<BlockPos> chainable, Consumer<BlockPos> givenUp) {
            mayChain = chainable;
            batches.add(List.copyOf(cells));
            return Optional.of(new Action() {
                private boolean given;

                @Override public ActionStatus tick(TickContext context) {
                    // 像真实现一样在挖的那一步里才报跳过的格（调用方这时才接得上），报完这一批就算收场成。
                    if (!given) {
                        given = true;
                        for (BlockPos cell : givenUpCells) {
                            if (cells.contains(cell)) givenUp.accept(cell);
                        }
                        // 让背包反映捡回的铁，没挖下来的格子不会产生物品。
                        for (BlockPos cell : cells) {
                            if (!givenUpCells.contains(cell)) pickUp(cell);
                        }
                    }
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "收 " + cells.size() + " 格";
                }
            });
        }
    }

    private boolean sharedChest;

    /** 问价不拿的替身：以后专门补齐一样东西约走 100 格。 */
    private final ItemNeeds needs = new ItemNeeds() {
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

        @Override public PriceQuote priceOf(ItemRequest request, Permissions permissions, boolean includeMaking) {
            if (!sharedChest) return ItemNeeds.super.priceOf(request, permissions, includeMaking);
            // 要多拿的两样都在同一箱，路远，单独取一件划算顺手采，仍要跑这趟时就不划算。
            var cost = new AcquisitionCost(100, 4);
            var offer = new SourceQuote.Offer("仓库", request.count(), cost, null)
                    .at(new WorldPosition(100, 64, 0, HERE.dimension()));
            return new PriceQuote(Optional.of(cost.total()), false, offer);
        }

        @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions,
                boolean includeMaking) {
            return Optional.of(100.0);
        }
    };

    /** 全空的替身保护：本场景里没有任何受保护的东西，挡路的只有许可档位。 */
    private MiningSource source(ScansMinables minables) {
        return source(minables, new Digs());
    }

    private MiningSource source(ScansMinables minables, CollectsBlocks collects) {
        return source(minables, collects, null);
    }

    private MiningSource source(ScansMinables minables, CollectsBlocks collects, AttemptCollector collector) {
        PermissionCheck check = new PermissionCheck(
                new Protection((dimension, x, y, z) -> Optional.empty(), () -> List.of(),
                        name -> Optional.empty(), "self"),
                new ReadsCreatureSituation() {
                    @Override public Optional<ReadsCreatureSituation.CreatureSituation> situationOf(UUID entityId) {
                        return Optional.empty();
                    }
                });
        return collector == null
                ? new MiningSource(minables, collects, new MiningSourceTestDoubles.FakeStairs(),
                        new MiningSourceTestDoubles.FakeTools(), check, backpack, offhand, tags, needs, null)
                : new MiningSource(minables, collects, new MiningSourceTestDoubles.FakeStairs(),
                        new MiningSourceTestDoubles.FakeTools(), check, backpack, offhand, tags, needs, null,
                        System::currentTimeMillis, collector);
    }

    /** 带一栋建筑档案的保护：x 在 0 到 4 之间、y 是 64 的格都在「小屋」图上（与 MiningSourceTest 同一栋）。 */
    private MiningSource sourceWithHut(ScansMinables minables) {
        PermissionCheck check = new PermissionCheck(
                new Protection((dimension, x, y, z) -> Optional.empty(), () -> List.of(),
                        name -> Optional.empty(), "self", SeesVillagers.NOBODY,
                        new ReadsOwnHome() {
                            @Override public Optional<WorldPosition> sleptBed() {
                                return Optional.empty();
                            }

                            @Override public List<ReadsOwnHome.Building> ownBuildings() {
                                return List.of();
                            }

                            @Override public Optional<String> archivedBuildingAt(WorldPosition position) {
                                return position.x() >= 0 && position.x() <= 4 && position.y() == 64
                                        ? Optional.of("小屋") : Optional.empty();
                            }
                        }, id -> id),
                new ReadsCreatureSituation() {
                    @Override public Optional<ReadsCreatureSituation.CreatureSituation> situationOf(UUID entityId) {
                        return Optional.empty();
                    }
                });
        return new MiningSource(minables, new Digs(), new MiningSourceTestDoubles.FakeStairs(),
                new MiningSourceTestDoubles.FakeTools(), check, backpack, offhand, tags, needs, null);
    }

    private void holdPickaxe() {
        backpack.stacks.add(new BackpackStack("minecraft:iron_pickaxe", 1, 1, true, false, false, false, null, 80, 100));
    }

    private static ItemRequest order(String item, int count, String purpose) {
        return new ItemRequest(WantedItem.ofItem(item), count, purpose);
    }

    private SourceContext miningContext(List<ItemRequest> gaps, AlongTheWaySpending spending) {
        return new SourceContext(HERE, Permissions.DEFAULT, null, null, records, gaps, null, null, false)
                .withAlongTheWay(spending);
    }

    private static SourceQuote.Offer coalOffer() {
        return new SourceQuote.Offer("采掘", 2, new AcquisitionCost(2, 2), null);
    }

    private static void runAll(Action action) {
        for (int tick = 1; tick <= 100; tick++) {
            if (!(action.tick(new StubTick(tick)) instanceof ActionStatus.Running)) return;
        }
        throw new AssertionError("一百刻还没做完");
    }

    @Test
    void 粗铁和原料标签同时要同一格矿也只挖一次() {
        tags.put(IRON, "test:raw");
        holdPickaxe();
        var coalAt = new BlockPos(14, 64, 0);
        var ironAt = new BlockPos(4, 64, 0);
        var seen = new ByDrop(List.of(new MinableSpot(coalAt, "minecraft:coal_ore", COAL),
                new MinableSpot(ironAt, "minecraft:iron_ore", IRON)), tags);
        var gaps = List.of(order(IRON, 1, "铁"), new ItemRequest(WantedItem.ofTag("test:raw"), 1, "备料"));
        runAll(source(seen).begin(order(COAL, 1, "火把"), coalOffer(),
                miningContext(gaps, new AlongTheWaySpending(10000L))).orElseThrow());
        assertEquals(List.of(List.of(ironAt, coalAt)), batches);
        assertEquals(List.of("顺路采了" + IRON + " ×1"), attempts);
    }

    @Test
    void 只有铁能补足时_没选中的金不交给挖掘也不记为采到() {
        // 金在手边但只见一格，补不齐两件。把金排在铁前面，避免按选中数量截取候选也能过关。
        String gold = "minecraft:raw_gold";
        BlockPos coalAt = new BlockPos(2, 64, 0);
        BlockPos ironAt = new BlockPos(4, 64, 0);
        ByDrop seen = new ByDrop(List.of(
                new MinableSpot(coalAt, "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(3, 64, 0), "minecraft:gold_ore", gold),
                new MinableSpot(ironAt, "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        AlongTheWaySpending spending = new AlongTheWaySpending(10000L);
        List<ItemRequest> gaps = List.of(order(gold, 2, "备料"), order(IRON, 1, "备料"));
        runAll(source(seen).begin(order(COAL, 1, "火把"), coalOffer(),
                miningContext(gaps, spending)).orElseThrow());

        assertEquals(List.of("顺路采了" + IRON + " ×1"), attempts);
        assertTrue(spending.usedTicks() > 0);
        assertEquals(List.of(List.of(ironAt, coalAt)), batches, "动手只带选中的矿");
        assertTrue(mayChain.test(ironAt));
        assertFalse(mayChain.test(new BlockPos(3, 64, 0)), "没选中的金也不能连锁挖");
    }

    @Test
    void 主需求挖煤_同一趟里看得见的铁补得上单子里还缺的铁_并进同一批采() {
        // 主需求要 2 块煤、现场看得见 1 格（x=2）；同一张单子里还缺 3 件粗铁，铁在 x=4、5、6 三格，
        // 看得见、许可准挖、判断说顺手采比以后专门补齐省（出行刻按直线折刻再乘保守放大）：并进同一批。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 1, "火把");
        ItemRequest iron = order(IRON, 3, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(iron), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        // 同一批里煤与铁一起挖；预算账记上了这次顺手采的绕行；结果里多一条「顺路采了」。
        assertEquals(1, batches.size());
        assertEquals(4, batches.getFirst().size(), "主需求的 1 格加顺手采的 3 格同一批");
        assertTrue(batches.getFirst().stream().anyMatch(pos -> pos.getX() >= 4 && pos.getX() <= 6),
                "铁的格子并进来了：" + batches.getFirst());
        assertEquals("顺路采了" + IRON + " ×3", attempts.getFirst(), String.join("；", attempts));
    }

    @Test
    void 顺路合批缺回接点时只留不可归因的整批观测_不改变原结果() {
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        var history = new ActionExperience(() -> 0L, () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> 0L, ExperienceMode.OBSERVE);
        MiningSource source = source(minables, new Digs(), collector);
        ItemRequest coal = order(COAL, 1, "火把");
        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());
        assertEquals(1, batches.size());
        assertEquals(4, batches.getFirst().size());
        assertEquals("顺路采了" + IRON + " ×3", attempts.getFirst());
        assertEquals(1, history.size());
        var observed = history.snapshot().getFirst();
        assertEquals(AttemptEnd.DONE, observed.end());
        assertFalse(observed.attributable());
        assertEquals("along_way", observed.key().task());
        assertEquals("missing_return_anchor", observed.successor());
        assertTrue(observed.activeTicks() > 0);
    }

    @Test
    void 同一来源连两次拿东西都顺手采同一片_第二次的次数重新数() {
        // 两次不相干的拿东西各自一本预算账：第一次试过这片几次不带到第二次，第二次的第一句不带「共试了」；
        // 同一次拿东西里再次动手（同一本账）重试同一片，仍合并计数。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 1, "火把");
        ItemRequest iron = order(IRON, 3, "火把");

        Optional<Action> first = source.begin(coal, coalOffer(),
                miningContext(List.of(iron), new AlongTheWaySpending(10000L)));
        assertTrue(first.isPresent());
        runAll(first.get());
        AlongTheWaySpending secondBook = new AlongTheWaySpending(10000L);
        Optional<Action> second = source.begin(coal, coalOffer(),
                miningContext(List.of(iron), secondBook));
        assertTrue(second.isPresent());
        runAll(second.get());

        assertEquals("顺路采了" + IRON + " ×3", attempts.get(1), String.join("；", attempts));
        assertFalse(attemptNotes.get(1).contains("共试了"), attemptNotes.get(1));

        // 同一本账再试一次同一片：结果句带上「共试了 2 次」。
        Optional<Action> again = source.begin(coal, coalOffer(),
                miningContext(List.of(iron), secondBook));
        assertTrue(again.isPresent());
        runAll(again.get());
        assertTrue(attemptNotes.get(2).contains("同样的顺路采这一片共试了 2 次"), attemptNotes.get(2));
    }

    @Test
    void 预留还差的几样_采掘这一趟也算进缺口() {
        // 没有要货单，只有预留还差 3 件粗铁（引擎会把预留缺口放进缺口清单）：主需求挖煤这一趟顺手采齐。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 1, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "顺路补预留还差的")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(4, batches.getFirst().size(), "主需求 1 格加预留缺口的 3 格");
        assertEquals("顺路采了" + IRON + " ×3", attempts.getFirst(), String.join("；", attempts));
    }

    @Test
    void 够不着_要单独走一趟才够得着_不顺手采_主需求照常() {
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:coal_ore", COAL)), tags);
        holdPickaxe();
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 2, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(1, batches.getFirst().size(), "只挖主需求的煤");
        assertTrue(attempts.isEmpty(), String.join("；", attempts));
    }

    @Test
    void 没带预算账_不做顺路采集() {
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(10, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(11, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(12, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 2, "火把");

        // 问价与别的来源走的现场不带预算账（alongTheWay 为 null）：来源不做顺路采集。
        Optional<Action> begun = source.begin(coal, coalOffer(),
                new SourceContext(HERE, Permissions.DEFAULT, null, null, null,
                        List.of(order(IRON, 3, "火把")), null, null, false));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(1, batches.getFirst().size(), "只挖主需求的煤");
        assertTrue(attempts.isEmpty(), String.join("；", attempts));
    }

    @Test
    void 手上两把镐合计耐久够_但动手磨的第一把只够主需求_不顺路采() {
        // 动手时磨的是第一把够格的镐：第一把剩 2 点、主需求挖完就用光，第二把再满也轮不到它先磨。
        // 顺路的取舍按同一把尺子（第一件够格的工具）算，不把两把的耐久合起来高估富余。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(10, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(11, 64, 0), "minecraft:iron_ore", IRON)), tags);
        backpack.stacks.add(new BackpackStack("minecraft:iron_pickaxe", 1, 1, true, false, false, false, null, 2, 100));
        backpack.stacks.add(new BackpackStack("minecraft:iron_pickaxe", 1, 1, true, false, false, false, null, 131, 131));
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 2, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(1, batches.getFirst().size(), "耐久按第一把镐算，留给主需求，不顺手采");
        assertTrue(attempts.isEmpty(), String.join("；", attempts));
    }

    @Test
    void 顺路的铁在建筑档案图上_不采_主需求照常() {
        // 煤在房外（x=6、7），铁在房子墙上（x=1、3）：铁一格都不挖，主需求的煤照挖。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(7, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(1, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(3, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = sourceWithHut(minables);
        ItemRequest coal = order(COAL, 2, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(2, batches.getFirst().size(), "房子图上的铁不挖，主需求的煤照挖");
        assertTrue(attempts.isEmpty(), String.join("；", attempts));
    }

    @Test
    void 手上的镐耐久只够主需求挖_不顺手采() {
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(10, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(11, 64, 0), "minecraft:iron_ore", IRON)), tags);
        // 镐只剩 2 点可用耐久：主需求要挖的 2 格就把它用完，留给顺路的没有了。
        backpack.stacks.add(new BackpackStack("minecraft:iron_pickaxe", 1, 1, true, false, false, false, null, 2, 100));
        MiningSource source = source(minables);
        ItemRequest coal = order(COAL, 2, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(1, batches.getFirst().size(), "耐久留给主需求，不顺手采");
        assertTrue(attempts.isEmpty(), String.join("；", attempts));
    }

    @Test
    void 顺路矿有一格没挖下来_说法带实际挖成的件数与没挖下来的那句() {
        // 主需求的煤照挖成；顺路的铁三格里有一格（x=6）走不到挖不下来，整批仍算收场。
        // 结果句按实绩说 ×2，不按取舍判断的保底产出冒充三件都拿到了；试过的办法不多不少就这一条。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = source(minables, new DigsAndGivesUp(List.of(new BlockPos(6, 64, 0))));
        ItemRequest coal = order(COAL, 1, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(List.of("顺路采了" + IRON + " ×2（有一格没挖下来）"), attempts, String.join("；", attempts));
    }

    @Test
    void 顺路矿整片都没挖下来_说法明说没采到_预算账照现行口径记() {
        // 顺路的铁三格全都没挖下来，整批仍收场成：结果句不冒充采到了，预算账按现行规则
        // 整批 Done 全额记取舍判断算出的绕行刻。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        AlongTheWaySpending spending = new AlongTheWaySpending(10000L);
        MiningSource source = source(minables, new DigsAndGivesUp(
                List.of(new BlockPos(4, 64, 0), new BlockPos(5, 64, 0), new BlockPos(6, 64, 0))));
        ItemRequest coal = order(COAL, 1, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), spending));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(List.of("想顺路采 " + IRON + "，3 格都没挖下来"), attempts, String.join("；", attempts));
        assertTrue(spending.usedTicks() > 0, "整批收场成，绕行刻照现行口径全额记账");
    }

    @Test
    void 没挖下来的是主需求的格_顺路格全成_说法按顺路实绩全额记() {
        // 主需求那格煤挖不下来，顺路的铁三格全成：顺路的实绩不打折，结果句仍按三格全额说。
        ByDrop minables = new ByDrop(List.of(
                new MinableSpot(new BlockPos(2, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(5, 64, 0), "minecraft:iron_ore", IRON),
                new MinableSpot(new BlockPos(6, 64, 0), "minecraft:iron_ore", IRON)), tags);
        holdPickaxe();
        MiningSource source = source(minables, new DigsAndGivesUp(List.of(new BlockPos(2, 64, 0))));
        ItemRequest coal = order(COAL, 1, "火把");

        Optional<Action> begun = source.begin(coal, coalOffer(),
                miningContext(List.of(order(IRON, 3, "火把")), new AlongTheWaySpending(10000L)));
        assertTrue(begun.isPresent());
        runAll(begun.get());

        assertEquals(List.of("顺路采了" + IRON + " ×3"), attempts, String.join("；", attempts));
    }

    /** 逐格采掘按生产动作推进，靠近、方块消失和拾取由现场替身给出。 */
    private List<Integer> collectOnRoute(boolean gone, boolean pickupFailed, int gained) {
        return collectOnRoute(gone, pickupFailed, gained, false);
    }

    private List<Integer> collectOnRoute(boolean gone, boolean pickupFailed, int gained, boolean interrupt) {
        holdPickaxe();
        backpack.add(IRON, 7);
        ByDrop seen = new ByDrop(List.of(
                new MinableSpot(new BlockPos(14, 64, 0), "minecraft:coal_ore", COAL),
                new MinableSpot(new BlockPos(4, 64, 0), "minecraft:iron_ore", IRON)), tags);
        List<Integer> dug = new ArrayList<>();
        Action done = new Action() {
            @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
            @Override public String describe() { return "靠近或挖掘"; }
        };
        DigsBlocks digs = new DigsBlocks() {
            @Override public boolean gone(TickContext context, BlockPos cell) {
                return gone && cell.getX() == 4;
            }

            @Override public Optional<Action> dig(BlockPos target) {
                dug.add(target.getX());
                return Optional.of(done);
            }
        };
        PicksUpDrops drops = new PicksUpDrops() {
            @Override public Set<Integer> nearby() { return Set.of(); }

            @Override public Action pickUpNewSince(Set<Integer> before) {
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        // 角色实际捡了几件与计划打碎的格数分开，测试只在拾取时改变背包。
                        if (gained > 0) backpack.add(IRON, gained);
                        if (pickupFailed) {
                            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "掉落物够不着", null));
                        }
                        backpack.add(COAL, 1);
                        return ActionStatus.done();
                    }
                    @Override public String describe() { return "捡掉落物"; }
                };
            }
        };
        CollectsBlocks collect = new ClientCollectsBlocks((target, permissions) -> done, digs, drops);
        var spending = new AlongTheWaySpending(10000L);
        Action trip = source(seen, collect).begin(order(COAL, 1, "火把"), coalOffer(), miningContext(
                List.of(order(IRON, 1, "备料")), spending)).orElseThrow();
        if (interrupt) {
            // 临时任务插入时身上多了两件，恢复后只知道净增，不能说这两件都是挖的。
            assertTrue(trip.tick(new StubTick(0)) instanceof ActionStatus.Running);
            trip.pause();
            backpack.add(IRON, 2);
        }
        runAll(trip);
        if (!pickupFailed) {
            long spent = spending.usedTicks();
            assertTrue(spent > 0);
            trip.tick(new StubTick(101));
            assertEquals(spent, spending.usedTicks(), "完成后重复读状态不重复占预算");
        }
        assertEquals(1, attempts.size());
        return dug;
    }

    @Test
    void 中断期间收到的铁_恢复后只报身上净增() {
        collectOnRoute(false, false, 1, true);
        assertEquals(List.of("顺路采集期间身上新增" + IRON + " ×3"), attempts);
    }

    @Test
    void 走近前铁矿已消失_没有新增不能声称收到了铁() {
        assertEquals(List.of(14), collectOnRoute(true, false, 0));
        assertFalse(attempts.getFirst().contains("顺路采了"), attempts.toString());
    }

    @Test
    void 挖成但拾取失败_没有新增不能声称收到了铁() {
        assertEquals(2, collectOnRoute(false, true, 0).size());
        assertFalse(attempts.getFirst().contains("顺路采了"), attempts.toString());
    }

    @Test
    void 一格实际捡回三件_按新增报告且不混入原有七件() {
        collectOnRoute(false, false, 3);
        assertEquals(List.of("顺路采了" + IRON + " ×3"), attempts);
    }

    @Test
    void 顺路矿在主矿前面_执行按报价先经过顺路矿再到主矿() {
        // 两点都在去程线上，按 0→4→14 折算只多花挖掘时间，反向走会多走十格。
        assertEquals(List.of(4, 14), collectOnRoute(false, false, 1));
    }

    @Test
    void 看不见另一种材料但同箱还要取它_别把这段路算成省下() {
        // 五格铁要挖约 233 刻。箱子还得去拿木板，只省铁的四次操作约 186 刻。
        sharedChest = true;
        holdPickaxe();
        List<MinableSpot> spots = new ArrayList<>();
        spots.add(new MinableSpot(new BlockPos(14, 64, 0), "minecraft:coal_ore", COAL));
        for (int i = 4; i < 9; i++) {
            spots.add(new MinableSpot(new BlockPos(i, 64, 0), "minecraft:iron_ore", IRON));
        }
        ItemRequest iron = order(IRON, 5, "备料");
        ItemRequest wood = order("minecraft:oak_planks", 2, "备料");
        var mining = source(new ByDrop(spots, tags));
        var main = order(COAL, 1, "火把");
        runAll(mining.begin(main, coalOffer(), miningContext(List.of(iron, wood),
                new AlongTheWaySpending(10000L))).orElseThrow());
        assertEquals(1, batches.getFirst().size());
        // 木板只欠预留，不会为这一张单子开箱去取，铁仍值得采。
        var context = SourceContext.alsoWanting(HERE, Permissions.DEFAULT, List.of(iron))
                .withAlongTheWay(new AlongTheWaySpending(10000L), List.of(iron, wood));
        runAll(mining.begin(main, coalOffer(), context).orElseThrow());
        assertEquals(6, batches.getLast().size());
    }
}
