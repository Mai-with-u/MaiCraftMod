// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.DIM;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Fake;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Immediate;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.STONE;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 砌墙留出口的挑格与出列：四面墙的蓝图放哪块都围死人，全部排后按施工顺序从外面砌完；
 * 三面墙的蓝图没有出口格，照常退着铺；人被关在屋里时最后一面照实记「从外面够不着要贴的那一面」。
 */
class PlacingWorkWayOutTest {

    private static final int WALL_Y = 64;

    @BeforeAll
    static void bootMinecraft() {
        ConstructionTaskTestDoubles.bootMinecraft();
    }

    /** 替身封死的坑：按水平位置铺开（测试里的墙都贴地，一层就够），已砌的墙与 extra 一起当障碍，铺出四格算出得去。 */
    private static SealedPocket floodPocket(Fake fake) {
        return (feet, extra, maxDrop) -> {
            Set<Long> blocked = new HashSet<>();
            for (Map.Entry<BlockPos, BlockState> cell : fake.world.entrySet()) {
                if (cell.getKey().getY() == WALL_Y && !cell.getValue().isAir()) blocked.add(key(cell.getKey()));
            }
            for (BlockPos pos : extra) blocked.add(key(pos));
            Deque<BlockPos> queue = new ArrayDeque<>();
            Set<Long> seen = new HashSet<>();
            seen.add(key(feet));
            queue.add(feet);
            while (!queue.isEmpty()) {
                BlockPos at = queue.removeFirst();
                if (Math.abs(at.getX() - feet.getX()) > 4 || Math.abs(at.getZ() - feet.getZ()) > 4) return false;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    BlockPos next = at.relative(side);
                    if (!blocked.contains(key(next)) && seen.add(key(next))) queue.add(next);
                }
            }
            return true;
        };
    }

    private static long key(BlockPos pos) {
        return (((long) pos.getX()) << 32) | (pos.getZ() & 0xFFFFFFFFL);
    }

    /** 五乘五的一圈墙（十六格，y=64），按施工顺序排好。 */
    private static List<PlannedCell> wallRing() {
        Set<BlockPos> ring = new HashSet<>();
        for (int i = -2; i <= 2; i++) {
            ring.add(new BlockPos(i, WALL_Y, -2));
            ring.add(new BlockPos(i, WALL_Y, 2));
            ring.add(new BlockPos(-2, WALL_Y, i));
            ring.add(new BlockPos(2, WALL_Y, i));
        }
        List<PlannedCell> cells = new ArrayList<>();
        for (BlockPos pos : ring) cells.add(PlannedCell.block(pos, STONE, Set.of()));
        cells.sort(BuildOrder.lowToHigh(cell -> false));
        return cells;
    }

    /** 三面墙（西、东、南三排，北面整面开着），九格，按施工顺序排好。 */
    private static List<PlannedCell> threeWalls() {
        List<PlannedCell> cells = new ArrayList<>();
        for (int i = 0; i <= 2; i++) {
            cells.add(PlannedCell.block(new BlockPos(-2, WALL_Y, i), STONE, Set.of()));
            cells.add(PlannedCell.block(new BlockPos(2, WALL_Y, i), STONE, Set.of()));
        }
        for (int i = -1; i <= 1; i++) cells.add(PlannedCell.block(new BlockPos(i, WALL_Y, 2), STONE, Set.of()));
        cells.sort(BuildOrder.lowToHigh(cell -> false));
        return cells;
    }

    /** 走近时把人挪到被点的那一格（墙格脚下的地面格，就在墙的外圈上）：演人跟着走近到了站位。 */
    private static BringsPlayerClose walkToClicked(Fake fake) {
        return new BringsPlayerClose() {
            @Override public Action toward(ApproachTarget target, Permissions permissions) {
                fake.feet = target.block();
                return new Immediate(() -> { });
            }

            @Override public Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid) {
                return toward(target, permissions);
            }
        };
    }

    /** 跑一遍砌筑：放块的先后在替身工地的 placedOrder 里，收场看工地账。 */
    private static final class Rig {
        final Fake fake;
        final ConstructionSite site;
        final PlacingWork work;
        /** 记账口收到确认变化，按"类型 物品 说明"逐条攒下来给用例断言。 */
        final List<String> changes = new ArrayList<>();

        Rig(Fake fake, List<PlannedCell> cells, BringsPlayerClose close, SealedPocket pockets) {
            this.fake = fake;
            Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, WALL_Y, 0), cells);
            this.site = new ConstructionSite(blueprint);
            this.site.check(fake);
            ConstructionServices services = new ConstructionServices(fake, close, fake, fake, fake, fake, fake, fake,
                    fake, fake.travel, pockets, List.of(), List.of(), AttemptCollector.disabled());
            this.work = new PlacingWork(services, site, plainRecords(), Permissions.DEFAULT, "测试砌筑", cells);
        }

        ActionStatus run(int maxTicks) {
            ActionStatus status = ActionStatus.running();
            for (int i = 1; i <= maxTicks && !(status instanceof ActionStatus.Done); i++) {
                long tick = i;
                status = work.tick(new TickContext() {
                    @Override public long gameTick() { return tick; }
                    @Override public PlayerContext player() { return null; }
                });
            }
            return status;
        }

        private TaskRecords plainRecords() {
            return new TaskRecords() {
                @Override public void change(Change change) {
                    changes.add(change.kind() + " " + change.what() + " " + change.note());
                }

                @Override public void unconfirmed(Change change) { }

                @Override public void attempt(String tried, String whatHappened) { }
            };
        }
    }

    private static Fake carriedFake(BlockPos feet) {
        Fake fake = new Fake();
        fake.ground(63);
        fake.feet = feet;
        fake.carried.put("minecraft:stone", 99);
        return fake;
    }

    @Test
    void 四面墙的蓝图放哪块都围死人_全部排后按施工顺序从外面砌完() {
        List<PlannedCell> cells = wallRing();
        Fake fake = carriedFake(new BlockPos(0, WALL_Y, 0));
        Rig rig = new Rig(fake, cells, walkToClicked(fake), floodPocket(fake));
        assertTrue(rig.run(500) instanceof ActionStatus.Done, "十六块全从外面砌完收场");
        assertTrue(rig.site.allSettled(), "全部放成：" + rig.site.problemGroups());
        // 出列的格按施工顺序拿队头：放块的先后就是施工顺序（低层先、层内蛇形），断言逐格对上。
        List<BlockPos> expected = new ArrayList<>();
        for (PlannedCell cell : cells) expected.add(cell.pos());
        assertEquals(expected, fake.placedOrder);
    }

    @Test
    void 三面墙的蓝图没有出口格_照常退着铺() {
        Fake fake = carriedFake(new BlockPos(0, WALL_Y, -1));
        Rig rig = new Rig(fake, threeWalls(), walkToClicked(fake), floodPocket(fake));
        assertTrue(rig.run(500) instanceof ActionStatus.Done, "九块照常砌完收场");
        assertTrue(rig.site.allSettled(), "北面开着围不死人，没有格被排后或放弃：" + rig.site.problemGroups());
    }

    @Test
    void 人被困在屋里时最后一面照实记从外面够不着() {
        // 人始终在屋里（走近不挪脚）：前十五块放完，最后一块放好就把人关死，站在屋里点哪一面都不放，
        // 垫办法也不上（出口格是留给人出去的门），照实记「从外面够不着要贴的那一面」等下次。
        List<PlannedCell> cells = wallRing();
        Fake fake = carriedFake(new BlockPos(0, WALL_Y, 0));
        Rig rig = new Rig(fake, cells, new Fake(), floodPocket(fake));
        assertTrue(rig.run(500) instanceof ActionStatus.Done, "砌筑收场");
        assertEquals(15, fake.placedOrder.size(), "十五块放成，最后一块不硬砌");
        assertEquals(1, rig.site.notDone());
        assertEquals("从外面够不着要贴的那一面", rig.site.problemGroups().getFirst().reason());
        assertEquals(Problem.Kind.UNREACHABLE, rig.site.reasonCounts().kind());
    }

    /** 走近替身：把人挪到被点的那格，只第一趟走近报"垫了一块"，之后各趟不垫。 */
    private static BringsPlayerClose walkToClickedPlacingOnce(Fake fake, BlockPos placed) {
        return new BringsPlayerClose() {
            int walks;

            @Override public Action toward(ApproachTarget target, Permissions permissions) {
                fake.feet = target.block();
                return new Immediate(() -> { });
            }

            @Override public Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid) {
                return toward(target, permissions);
            }

            @Override public List<BlockPos> placedDuringCurrentApproach() {
                return ++walks == 1 ? List.of(placed) : List.of();
            }
        };
    }

    @Test
    void 走近垫的方块记进目标结算() {
        // 走近要爬高、够悬空站位时，带人走位的走路引擎会自己垫方块：第一趟走近垫了一块石头，走近收场后
        // 砌筑把它记进结算（按现场认方块、交代是走近垫的），之后各走近没垫就不再记。
        List<PlannedCell> cells = wallRing();
        BlockPos placed = new BlockPos(4, WALL_Y - 1, 0);
        Fake fake = carriedFake(new BlockPos(0, WALL_Y, 0));
        fake.world.put(placed, STONE);
        Rig rig = new Rig(fake, cells, walkToClickedPlacingOnce(fake, placed), floodPocket(fake));
        assertTrue(rig.run(500) instanceof ActionStatus.Done, "十六块照常从外面砌完收场");
        List<String> approachPlaced = rig.changes.stream().filter(c -> c.contains("走近垫的临时方块")).toList();
        assertEquals(1, approachPlaced.size(), "只记第一趟走近垫的那一块：" + rig.changes);
        assertTrue(approachPlaced.getFirst().contains("minecraft:stone"), "方块按现场认：" + approachPlaced.getFirst());
    }
}
