// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.interaction.InteractionVerdict;
import org.maiwithu.maicraft.behavior.interaction.ItemUseAim;
import org.maiwithu.maicraft.behavior.interaction.SignEditor;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ReadsBlockTags;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsBlockTypes;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.sources.ReclaimSource;
import org.maiwithu.maicraft.behavior.permission.ContainerWhose;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsBlockOwnership;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.perception.FakeBlockTags;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用东西的任务：找目标、备手、靠近、出手、结论怎么变成结果，都对着离线替身跑。 */
class UseTaskTest {

    private static final BlockPos LEVER = new BlockPos(1, 64, 1);
    private static final String OVERWORLD = "minecraft:overworld";

    /** 世界记忆存盘用的临时目录：只有补账的测试真正用到。 */
    @TempDir
    Path temp;

    @Test
    void 放下一张床_世界记忆补上自己放下的账_收回来源认得领() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        // 与实机现场一致：床放在被点草地上面的那格，确认生效靠手上少了一张。
        rig.interactions.placed("minecraft:white_bed", "床放下了",
                () -> rig.world.blocks.put(LEVER.above(), "minecraft:white_bed"));
        rig.memory = new WorldMemory(new DocumentStore(temp.resolve("state")), "world-1");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:white_bed", "minecraft:grass_block", null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        WorldPosition at = new WorldPosition(LEVER.above().getX(), LEVER.above().getY(), LEVER.above().getZ(),
                OVERWORLD);
        assertTrue(rig.memory.recordAt(MemoryKind.WORKSTATION, at).isPresent(), "放下的床该记成自己放下的账");
        // 收回来源认的就是这条账：现场还是那张床、不在家附近，按路程报价去挖，不再说"没有记得的"。
        ReclaimSource reclaim = reclaimOver(rig);
        SourceQuote quote = reclaim.quote(new ItemRequest(WantedItem.ofTag("minecraft:beds"), 1, "睡觉"),
                SourceContext.unscoped(WorldPosition.here(3, 64, 3), Permissions.DEFAULT));
        assertInstanceOf(SourceQuote.Offer.class, quote);
    }

    @Test
    void 放下火把这类不补账() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.interactions.placed("minecraft:torch", "火把插上了",
                () -> rig.world.blocks.put(LEVER.above(), "minecraft:torch"));
        rig.memory = new WorldMemory(new DocumentStore(temp.resolve("state-torch")), "world-1");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:torch", "minecraft:grass_block", null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(rig.memory.allRecords().isEmpty(), "火把不是放下来用的设施，不往世界记忆补账");
    }

    @Test
    void 持物对原版炉类右键只开界面未放入物品时明确失败提示改用烧炼能力_空手查看照常成功() {
        for (String furnace : List.of("minecraft:furnace", "minecraft:smoker", "minecraft:blast_furnace")) {
            Rig rig = new Rig();
            rig.world.blocks.put(LEVER, furnace);
            rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:raw_iron", 8);
            // 非潜行右键原版炉只打开空界面，主手物品件数未减少。
            rig.interactions.outcome(InteractionResult.applied("打开了界面"), () -> { });
            rig.menus.look = new FakeLook(Map.of());

            TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:raw_iron", null, null, 3));
            assertEquals(TaskResult.Status.FAILED, result.status(), furnace + " 持物只开界面不应误报成功");
            assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
            assertTrue(result.problem().message().contains("原版炉类不支持 use 直接投料"), result.problem().message());
            assertTrue(result.problem().message().contains("obtain(via=\"smelt\")")
                    && result.problem().message().contains("machine_run"), result.problem().message());
            assertEquals(1, rig.interactions.builds, "第 1 次确认只开了界面就应停下，不再连开 3 次");
            UseDetails details = assertInstanceOf(UseDetails.class, result.details());
            assertEquals(0L, details.appliedTimes(), "未投入任何物品不应记生效次数");
            assertEquals(List.of("还有 3 次没做"), result.remaining(), "扣回误加计数后剩余次数应保持完整");
        }

        // 空手右键原版熔炉：只为查看炉内内容，照常返回 DONE 并列出内容。
        Rig emptyHand = new Rig();
        emptyHand.world.blocks.put(LEVER, "minecraft:furnace");
        emptyHand.interactions.applied("打开了界面");
        emptyHand.menus.look = new FakeLook(Map.of("minecraft:coal", 4));
        TaskResult looked = emptyHand.run(emptyHand.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, looked.status(), looked.summary());
        assertTrue(looked.summary().contains("minecraft:coal ×4"), looked.summary());

        // 潜行持漏斗贴在原版熔炉侧面放置：属于潜行贴方块而不是企图右键投料，照常放行。
        Rig sneakPlace = new Rig();
        sneakPlace.world.blocks.put(LEVER, "minecraft:furnace");
        sneakPlace.world.held = new UseSeams.ReadsWorld.Held("minecraft:hopper", 1);
        sneakPlace.interactions.placed("minecraft:hopper", "放下了漏斗", () -> sneakPlace.world.held = null);
        UseInput sneakHopper = new UseInput(position(LEVER), "minecraft:hopper", null, null, 1, 32,
                List.of(), Permissions.DEFAULT, Direction.EAST, 0, true);
        TaskResult placed = sneakPlace.run(sneakHopper);
        assertEquals(TaskResult.Status.DONE, placed.status(), placed.summary());
        assertEquals(1L, assertInstanceOf(UseDetails.class, placed.details()).appliedTimes());
    }

    @Test
    void 机械动力合成器未指定点击面时自动瞄准正面_显式传面或潜行时尊重调用方指定() {
        // 1. 持物品指向动力合成器、未传 face：自动锁定正面 SOUTH 靠近并右键投料，绝不乱点侧面。
        Rig crafter = new Rig();
        crafter.world.blocks.put(LEVER, "create:mechanical_crafter");
        crafter.world.preferredFaces.put(LEVER, Direction.SOUTH);
        crafter.world.held = new UseSeams.ReadsWorld.Held("minecraft:iron_ingot", 4);
        crafter.interactions.placed("minecraft:iron_ingot", "放进合成器",
                () -> crafter.world.held = new UseSeams.ReadsWorld.Held("minecraft:iron_ingot", 3));

        TaskResult frontHit = crafter.run(crafter.input(position(LEVER), "minecraft:iron_ingot", null, null, 1));
        assertEquals(TaskResult.Status.DONE, frontHit.status(), frontHit.summary());
        assertEquals(Direction.SOUTH, crafter.interactions.lastTarget.face(), "未指定 face 时应自动锁定合成器正面");
        assertEquals(Direction.SOUTH, crafter.close.lastTarget.face(), "靠近站位也应朝合成器正面");

        // 2. 调用方显式传了 face=EAST：保留 EAST，不覆盖。
        Rig explicitFace = new Rig();
        explicitFace.world.blocks.put(LEVER, "create:mechanical_crafter");
        explicitFace.world.preferredFaces.put(LEVER, Direction.SOUTH);
        explicitFace.interactions.applied("点东面");
        UseInput withEast = new UseInput(position(LEVER), "minecraft:iron_ingot", null, null, 1, 32,
                List.of(), Permissions.DEFAULT, Direction.EAST, 0, false);
        assertEquals(TaskResult.Status.DONE, explicitFace.run(withEast).status());
        assertEquals(Direction.EAST, explicitFace.interactions.lastTarget.face());

        // 3. 潜行操作（例如潜行把漏斗贴在合成器侧面）：不强制改写正面。
        Rig sneaking = new Rig();
        sneaking.world.blocks.put(LEVER, "create:mechanical_crafter");
        sneaking.world.preferredFaces.put(LEVER, Direction.SOUTH);
        sneaking.interactions.applied("潜行贴方块");
        UseInput sneakInput = new UseInput(position(LEVER), "minecraft:hopper", null, null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 0, true);
        assertEquals(TaskResult.Status.DONE, sneaking.run(sneakInput).status());
        assertNull(sneaking.interactions.lastTarget.face());
    }

    @Test
    void 判断_放下的床落在被点面的邻居格() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.world.blocks.put(LEVER.above(), "minecraft:white_bed");
        var ready = readyHolding(new UseSeams.ReadsWorld.Held("minecraft:white_bed", 1));
        var placed = PlacedFacility.judge(rig.world, ready,
                ResolvedTarget.block(LEVER, "minecraft:grass_block", "草地"), rig.facilities);
        assertEquals(LEVER.above(), placed.orElseThrow().cell());
    }

    @Test
    void 判断_放进可替换的目标格就落在目标格本身() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:white_bed");
        var ready = readyHolding(new UseSeams.ReadsWorld.Held("minecraft:white_bed", 1));
        var placed = PlacedFacility.judge(rig.world, ready,
                ResolvedTarget.block(LEVER, "minecraft:short_grass", "草"), rig.facilities);
        assertEquals(LEVER, placed.orElseThrow().cell());
    }

    @Test
    void 判断_现场找不到放下的方块就不记() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        var ready = readyHolding(new UseSeams.ReadsWorld.Held("minecraft:white_bed", 1));
        assertTrue(PlacedFacility.judge(rig.world, ready,
                ResolvedTarget.block(LEVER, "minecraft:grass_block", "草地"), rig.facilities).isEmpty());
    }

    @Test
    void 判断_手上不是设施不找落格() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.world.blocks.put(LEVER.above(), "minecraft:dirt");
        var ready = readyHolding(new UseSeams.ReadsWorld.Held("minecraft:bone_meal", 1));
        assertTrue(PlacedFacility.judge(rig.world, ready,
                ResolvedTarget.block(LEVER, "minecraft:grass_block", "草地"), rig.facilities).isEmpty());
    }

    /** 只带出手前那只手的交互结论，给判断与放置测试用。 */
    private static UseSeams.Built.Ready readyHolding(UseSeams.ReadsWorld.Held heldBefore) {
        return new UseSeams.Built.Ready(
                new Scripted(1, ActionStatus.done(), () -> { }), () -> null, ItemUseAim.Gesture.EMPTY_HAND,
                heldBefore, 0, null);
    }

    /** 在替身世界那张床的位置上拼一个收回来源：归属记录空着（睡过的床这条路不看归属）。 */
    private ReclaimSource reclaimOver(Rig rig) {
        ReadsBlockTypes blocks = at -> {
            String type = rig.world.blocks.get(new BlockPos(at.x(), at.y(), at.z()));
            return type == null || type.equals("minecraft:air") ? Optional.empty() : Optional.of(type);
        };
        ReadsBlockOwnership ownership = new ReadsBlockOwnership() {
            @Override public Optional<PlacedBy> whoPlaced(String dimension, int x, int y, int z) {
                return Optional.empty();
            }
            @Override public boolean known(String dimension, int x, int y, int z) {
                return true;
            }
        };
        Protection protection = new Protection(ownership, () -> List.of(), name -> Optional.empty(),
                "self");
        PermissionCheck check = new PermissionCheck(protection, new ReadsCreatureSituation() {
            @Override public Optional<CreatureSituation> situationOf(UUID entityId) {
                return Optional.empty();
            }
        });
        CollectsBlocks collects = (cell, permissions) -> Optional.of(new Action() {
            @Override public ActionStatus tick(TickContext context) {
                return ActionStatus.done();
            }
            @Override public String describe() {
                return "收 " + cell.toShortString();
            }
        });
        ReadsItemTags tags = item -> item.endsWith("_bed") ? Set.of("minecraft:beds") : Set.of();
        return new ReclaimSource(rig.memory, blocks, protection, check, collects, tags);
    }

    @Test
    void 对拉杆用一下_确认生效记变化后完成() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.applied("拉杆扳动了");
        TaskResult result = rig.run(rig.input(position(LEVER), null, "minecraft:lever", null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(1L, ((UseDetails) result.details()).appliedTimes());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_CHANGED
                && change.what().equals("minecraft:lever")));
    }

    @Test
    void 开关门_结果写明门现在开着还是关着_别的方块不加() {
        Rig rig = new Rig();
        BlockPos door = new BlockPos(3, 64, 0);
        rig.world.blocks.put(door, "minecraft:oak_door");
        // 点了一下门：门打开了，结果里写明现在开着。
        rig.interactions.outcome(InteractionResult.applied("门开了"), () -> rig.world.doors.put(door, true));
        TaskResult opened = rig.run(rig.input(position(door), null, "minecraft:oak_door", null, 1));
        assertTrue(opened.summary().contains("；门现在开着"), opened.summary());
        // 再点一下关上：照现场写现在关着。
        Rig again = new Rig();
        again.world.blocks.put(door, "minecraft:oak_door");
        again.world.doors.put(door, true);
        again.interactions.outcome(InteractionResult.applied("门关了"), () -> again.world.doors.put(door, false));
        TaskResult closed = again.run(again.input(position(door), null, "minecraft:oak_door", null, 1));
        assertTrue(closed.summary().contains("；门现在关着"), closed.summary());
        // 拉杆不是门：不加门的状态。
        Rig lever = new Rig();
        lever.world.blocks.put(LEVER, "minecraft:lever");
        lever.interactions.applied("拉杆扳动了");
        TaskResult pulled = lever.run(lever.input(position(LEVER), null, "minecraft:lever", null, 1));
        assertTrue(!pulled.summary().contains("门现在"), pulled.summary());
    }

    @Test
    void 潜行右键_整一下出手都按着潜行() {
        // 潜行右键自己的狼让它坐下：出手的那个动作交给按住潜行包一层，靠近时不潜行。
        Rig rig = new Rig();
        rig.seen.put("e1", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:wolf", 7));
        rig.world.entities.put(7, new UseSeams.ReadsWorld.SeenEntity("minecraft:wolf", new BlockPos(2, 64, 2), true));
        rig.interactions.applied("狼坐下了");
        TaskResult result = rig.run(new UseInput(new Target.Seen("e1"), null, null, null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 0, true));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, rig.sneaked.size());
    }

    @Test
    void 要潜行却按不了潜行_如实说做不了_不改成直接右键() {
        Rig rig = new Rig();
        rig.sneak = null;
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.applied("不该点到这一下");
        TaskResult result = rig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 0, true));
        assertProblem(result, Problem.Kind.UNSUPPORTED);
    }

    @Test
    void 指定点哪一面_出手只认那一面() {
        // 用扳手转机器：点哪一面决定绕哪根轴转，交给出手的目标带上这一面。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.applied("拉杆扳动了");
        TaskResult result = rig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, Direction.EAST));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(Direction.EAST, rig.interactions.lastTarget.face());
    }

    @Test
    void 要求连着点时_没点中就接着点_点中就停() {
        // 抓传送带上跑着的东西：前两下没点中（没反应、说不清），第三下手里有了。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.outcome(InteractionResult.notApplied("没反应"), () -> { });
        rig.interactions.outcome(InteractionResult.unconfirmed("说不清"), () -> { });
        rig.interactions.applied("手里有了");
        TaskResult result = rig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 3));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1L, ((UseDetails) result.details()).appliedTimes());
        assertEquals(3, rig.interactions.builds);
        assertTrue(rig.interactions.lastTarget.quick(), "连着点的每一下只等几刻");
    }

    @Test
    void 不要求连着点时_没反应就停() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.outcome(InteractionResult.notApplied("没反应"), () -> { });
        rig.interactions.applied("不该点到这一下");
        rig.run(rig.input(position(LEVER), null, "minecraft:lever", null, 1));
        assertEquals(1, rig.interactions.builds);
    }

    @Test
    void 方块不对_按目标没了并写明应为与现为() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:barrel");
        TaskResult result = rig.run(rig.input(position(LEVER), null, "minecraft:chest", null, 1));
        assertProblem(result, Problem.Kind.TARGET_GONE);
        assertTrue(result.problem().message().contains("minecraft:chest")
                && result.problem().message().contains("minecraft:barrel"));
        assertEquals(0, rig.interactions.builds);
    }

    @Test
    void 观察编号指的实体类型对不上_按目标没了() {
        Rig rig = new Rig();
        rig.seen.put("e1", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:sheep", 7));
        rig.world.entities.put(7, new UseSeams.ReadsWorld.SeenEntity("minecraft:sheep", new BlockPos(2, 64, 2), true));
        TaskResult result = rig.run(rig.input(new Target.Seen("e1"), null, null, "minecraft:cow", 1));
        assertProblem(result, Problem.Kind.TARGET_GONE);
        assertTrue(result.problem().message().contains("现在是 minecraft:sheep"));
    }

    @Test
    void 掉落物准星选不中_如实说用不了() {
        Rig rig = new Rig();
        rig.seen.put("e3", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:item", 5));
        rig.world.entities.put(5, new UseSeams.ReadsWorld.SeenEntity("minecraft:item", new BlockPos(2, 64, 2), false));
        TaskResult result = rig.run(rig.input(new Target.Seen("e3"), null, null, null, 1));
        assertProblem(result, Problem.Kind.UNSUPPORTED);
        assertTrue(result.problem().suggestion().contains("gather"));
    }

    @Test
    void 范围内没有_按没找到并写明范围() {
        Rig rig = new Rig();
        TaskResult result = rig.run(rig.input(new Target.Here(), null, "minecraft:lever", null, 1));
        assertProblem(result, Problem.Kind.NOT_FOUND);
        assertTrue(result.problem().message().contains("32 格"));
    }

    @Test
    void 已经骑在马上_直接完成() {
        Rig rig = new Rig();
        rig.seen.put("e2", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:horse", 9));
        rig.world.entities.put(9, new UseSeams.ReadsWorld.SeenEntity("minecraft:horse", new BlockPos(2, 64, 2), true));
        rig.world.ridingId = 9;
        TaskResult result = rig.run(rig.input(new Target.Seen("e2"), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals("minecraft:horse", ((UseDetails) result.details()).riding());
        assertEquals(0, rig.interactions.builds);
    }

    @Test
    void 下界的床_不点按危险() {
        Rig rig = new Rig();
        rig.world.dimension = "minecraft:the_nether";
        rig.world.blocks.put(LEVER, "minecraft:red_bed");
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertProblem(result, Problem.Kind.DANGER);
        assertEquals(0, rig.interactions.builds);
    }

    @Test
    void 带维度的坐标就在本维度_照常去用() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.applied("拉杆扳动了");
        TaskResult result = rig.run(rig.input(new Target.Position(1, 64, 1, OVERWORLD), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void 身上没有_先去拿一件再用() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:dirt");
        rig.hand.plans.add(new UseSeams.HandPlan.NotCarried());
        rig.interactions.applied("耕成了耕地");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:wooden_hoe", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(1, rig.needs.requests.size());
        assertEquals(1, rig.needs.requests.get(0).count());
    }

    @Test
    void 有提示语的没生效_按游戏拒绝附原话() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:chest");
        rig.refusal.message = "上一次的旧话";
        rig.interactions.outcome(InteractionResult.notApplied("箱子没开"), () -> rig.refusal.message = "箱子已上锁");
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertProblem(result, Problem.Kind.REFUSED_BY_GAME);
        assertTrue(result.problem().message().contains("箱子已上锁"));
    }

    @Test
    void 没生效时聊天栏里说了话_按游戏拒绝附原话() {
        // 右键别人的女仆：模组在聊天栏里说这不是你的女仆，动作栏什么都没有。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.refusal.chat.add("出手前别人进服的提示");
        rig.interactions.outcome(InteractionResult.notApplied("没反应"), () -> rig.refusal.chat.add("这不是你的女仆"));
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertProblem(result, Problem.Kind.REFUSED_BY_GAME);
        assertTrue(result.problem().message().contains("这不是你的女仆"));
        assertFalse(result.problem().message().contains("别人进服"), "出手前收到的旧消息不算");
    }

    @Test
    void 确认等满了却在聊天栏收到话_按游戏拒绝不报说不清() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.outcome(InteractionResult.unconfirmed("确认没等到"), () -> rig.refusal.chat.add("名额已满"));
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertProblem(result, Problem.Kind.REFUSED_BY_GAME);
        assertTrue(result.unconfirmed().isEmpty());
    }

    @Test
    void 生效了聊天栏里也说了话_照常生效并附上原话() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.outcome(InteractionResult.applied("扳动了"), () -> rig.refusal.chat.add("某某加入了游戏"));
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(List.of("某某加入了游戏"), ((UseDetails) result.details()).gameMessages());
    }

    @Test
    void 点击方块后收到成就进度播报不再误判为游戏拒绝() {
        // 复现点神龛触发进度播报时的场景：chat.type.advancement.task / goal / challenge 不得当成 REFUSED_BY_GAME。
        for (String key : List.of("chat.type.advancement.task", "chat.type.advancement.goal",
                "chat.type.advancement.challenge")) {
            Rig rig = new Rig();
            rig.refusal.useTypedChat = true;
            rig.world.blocks.put(LEVER, "touhou_little_maid:shrine");
            rig.interactions.outcome(InteractionResult.unconfirmed("确认没等到"),
                    () -> rig.refusal.addServerChat("玩家甲达成了目标[我又复活啦!]", key));
            TaskResult unconfirmedResult = rig.run(rig.input(position(LEVER), null, null, null, 1));
            assertEquals(TaskResult.Status.PARTIAL, unconfirmedResult.status(),
                    "进度播报不应把未确认交互改判为 REFUSED_BY_GAME：" + key);
            assertEquals(1, unconfirmedResult.unconfirmed().size());

            Rig notAppliedRig = new Rig();
            notAppliedRig.refusal.useTypedChat = true;
            notAppliedRig.world.blocks.put(LEVER, "touhou_little_maid:shrine");
            notAppliedRig.interactions.outcome(InteractionResult.notApplied("现场没变"),
                    () -> notAppliedRig.refusal.addServerChat("玩家甲达成了目标[我又复活啦!]", key));
            TaskResult notAppliedResult = notAppliedRig.run(notAppliedRig.input(position(LEVER), null, null, null, 1));
            assertProblem(notAppliedResult, Problem.Kind.NOT_POSSIBLE_HERE);
        }
    }

    @Test
    void 游戏什么都没说的没生效_按这样用没有效果() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:stone");
        rig.refusal.message = "出手前就挂着的话";
        rig.interactions.outcome(InteractionResult.notApplied("石头没变"), () -> { });
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertProblem(result, Problem.Kind.NOT_POSSIBLE_HERE);
    }

    @Test
    void 没能确认_部分完成且不再出手() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.outcome(InteractionResult.unconfirmed("确认没等到"), () -> { });
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 3));
        assertEquals(TaskResult.Status.PARTIAL, result.status());
        assertEquals(1, result.unconfirmed().size());
        assertEquals(1, rig.interactions.builds);
    }

    @Test
    void 做三次第二次没效果_部分完成写明做成一次() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.applied("拉杆扳动了");
        rig.interactions.outcome(InteractionResult.notApplied("拉杆没动"), () -> { });
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 3));
        assertEquals(TaskResult.Status.PARTIAL, result.status());
        assertTrue(result.summary().contains("确认生效了 1 次"));
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.remaining().stream().anyMatch(left -> left.contains("2 次")));
    }

    @Test
    void 空桶点到流动的水_改舀附近的源格() {
        Rig rig = new Rig();
        BlockPos source = new BlockPos(3, 64, 3);
        rig.world.blocks.put(LEVER, "minecraft:water");
        rig.world.fluids.put(LEVER, UseSeams.ReadsWorld.Fluid.FLOWING);
        rig.world.sources.put(LEVER, source);
        rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:bucket", 1);
        rig.interactions.applied("舀满了");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:bucket", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(source, rig.interactions.lastTarget.cell());
        assertEquals(source, rig.close.lastTarget.block());
    }

    @Test
    void 够不着_换个站位再试一次() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.interactions.aimFails(Problem.of(Problem.Kind.UNREACHABLE, "被挡住了", null));
        rig.interactions.applied("拉杆扳动了");
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(2, rig.close.calls);
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result().contains("换个站位")));
        // 换站位时把被挡的那一格排除：不然靠近一核对就原地不动、又被挡。
        assertTrue(rig.close.lastAvoid != null && rig.close.lastAvoid.contains(BlockPos.ZERO), "换站位不再站被挡的那一格");
    }

    @Test
    void 要空手却背包满了_先腾一格再备手() {
        // 从机械手上拿东西要空手，快捷栏和背包都满：先腾一格，再回头腾空手，照常出手。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.hand.plans.add(new UseSeams.HandPlan.Cannot(Problem.of(Problem.Kind.INVENTORY_FULL, "腾不出空手")));
        rig.space = new InventorySpace(ItemsToKeep.NOTHING, new BackpackView() {
            @Override public List<BackpackStack> stacks() { return List.of(); }
            @Override public int usedSlots() { return 35; }
            @Override public int totalSlots() { return 36; }
        }, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
        rig.interactions.applied("拉杆扳动了");
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
    }

    @Test
    void 被打断与被取消时_交给基类的交互动作跟着暂停与收尾() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        Scripted pending = rig.interactions.forever();
        UseTask task = rig.task(rig.input(position(LEVER), null, null, null, 1));
        for (int i = 0; i < 5; i++) task.tick(rig.tick());
        task.pause();
        assertTrue(pending.paused);
        task.close(CloseReason.CANCELLED);
        assertTrue(pending.closed);
    }

    @Test
    void 坐标没加载_先走过去_加载出来再找() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.world.unloaded.add(LEVER);
        rig.interactions.applied("拉杆扳动了");
        UseTask task = rig.task(rig.input(position(LEVER), null, null, null, 1));
        task.tick(rig.tick());
        task.tick(rig.tick());
        assertTrue(rig.travel.walk != null && !rig.travel.walk.closed);
        rig.world.unloaded.clear();
        TaskResult result = rig.finish(task);
        assertEquals(TaskResult.Status.DONE, result.status());
        assertTrue(rig.travel.walk.closed);
    }

    @Test
    void 点开了箱子_列出里面有什么再关上() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:chest");
        rig.interactions.applied("界面开了");
        rig.menus.look = new FakeLook(Map.of("minecraft:apple", 3));
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        UseDetails details = (UseDetails) result.details();
        assertEquals("minecraft:apple ×3", details.opened());
        assertTrue(result.summary().contains("确认生效了 1 次（里面有：minecraft:apple ×3）"), result.summary());
        assertEquals("unknown", details.whose());
        assertEquals(false, details.openedBySelf());
        assertEquals(null, details.lastModifiedBy(), "归属没问到就不带字段，替身没实现 lastModifiedBy");
        assertTrue(rig.menus.look.closed);
    }

    @Test
    void 点开压印器等非容器机器界面_一句话摘要透出槽内物品且不污染容器记忆() {
        Rig rig = new Rig();
        rig.memory = new WorldMemory(new DocumentStore(temp.resolve("state-inscriber")), "world-1");
        rig.world.blocks.put(LEVER, "ae2:inscriber");
        rig.interactions.applied("压印器界面开了");
        rig.menus.look = new FakeLook(Map.of("ae2:silicon_press", 1));

        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertTrue(result.summary().contains("确认生效了 1 次（里面有：ae2:silicon_press ×1）"), result.summary());
        assertTrue(rig.memory.allRecords().isEmpty(), "压印器不是储物箱，不写进世界记忆容器表");
    }

    @Test
    void 点开战利品与玩家容器_如实报五态来源和点开前是否开过() {
        Rig rig = new Rig();
        rig.memory = new WorldMemory(new DocumentStore(temp.resolve("state-loot")), "world-1");
        rig.facilities = new FacilityKinds(
                FakeBlockTags.vanilla().tag("lootr:containers", "lootr:lootr_chest"));
        rig.world.blocks.put(LEVER, "lootr:lootr_chest");

        // 第一次点开战利品箱：此前没开过（opened_by_self=false），写进世界记忆后第二次再开就是 true。
        rig.interactions.applied("战利品箱开了");
        rig.menus.look = new FakeLook(Map.of("minecraft:emerald", 5));
        UseDetails firstOpen = (UseDetails) rig.run(rig.input(position(LEVER), null, null, null, 1)).details();
        assertEquals("natural_loot", firstOpen.whose());
        assertEquals(false, firstOpen.openedBySelf());
        assertNull(firstOpen.lastModifiedBy());

        rig.interactions.applied("战利品箱又开了");
        rig.menus.look = new FakeLook(Map.of("minecraft:emerald", 5));
        UseDetails secondOpen = (UseDetails) rig.run(rig.input(position(LEVER), null, null, null, 1)).details();
        assertEquals("natural_loot", secondOpen.whose());
        assertEquals(true, secondOpen.openedBySelf());

        // 容器名后缀：战利品容器与玩家放的容器各自给出准确说明。
        assertEquals("（自然生成的战利品容器）",
                new ContainerWhose(ContainerWhose.Kind.NATURAL_LOOT, null, false).labelSuffix());
        assertEquals("（最后由 玩家甲 放下）",
                new ContainerWhose(ContainerWhose.Kind.PLAYER, "玩家甲", false).labelSuffix());
        assertEquals("", new ContainerWhose(ContainerWhose.Kind.SELF, null, true).labelSuffix());
    }

    @Test
    void 往不认识的加工容器塞进物品或点开不认识界面_明说不确认会不会做出东西() {
        // 第 61 场 C12 回归 1：拿着生鸡肉往未知模组煎锅/砧板上右键塞了进去（带方块实体，手中物品减少，方块未变）。
        Rig skilletRig = new Rig();
        skilletRig.world.blocks.put(LEVER, "farmersdelight:skillet");
        skilletRig.world.blockEntities.add(LEVER);
        skilletRig.world.held = new UseSeams.ReadsWorld.Held("minecraft:chicken", 1);
        skilletRig.interactions.placed("minecraft:chicken", "放上了东西",
                () -> skilletRig.world.held = null);
        TaskResult placedResult = skilletRig.run(skilletRig.input(position(LEVER), "minecraft:chicken", null, null, 1));
        assertEquals(TaskResult.Status.DONE, placedResult.status());
        assertTrue(placedResult.summary().contains("放进去了，不确认会不会做出东西"), placedResult.summary());
        UseDetails placedDetails = (UseDetails) placedResult.details();
        assertEquals(Boolean.TRUE, placedDetails.unrecognizedProcessor());

        // 第 61 场 C12 回归 2：拿着生鸡肉点开不认识的厨锅界面，手上的鸡肉一丁点都没少。
        Rig potRig = new Rig();
        potRig.world.blocks.put(LEVER, "farmersdelight:cooking_pot");
        potRig.world.blockEntities.add(LEVER);
        potRig.world.held = new UseSeams.ReadsWorld.Held("minecraft:chicken", 1);
        potRig.interactions.placed("minecraft:chicken", "点开了界面", () -> { });
        FakeLook unknownLook = new FakeLook(null);
        unknownLook.unrecognized = true;
        potRig.menus.look = unknownLook;
        TaskResult menuResult = potRig.run(potRig.input(position(LEVER), "minecraft:chicken", null, null, 1));
        assertEquals(TaskResult.Status.DONE, menuResult.status());
        assertTrue(menuResult.summary().contains("点开了不认识的加工或容器界面")
                && menuResult.summary().contains("没有放进去"), menuResult.summary());
        assertEquals(Boolean.TRUE, ((UseDetails) menuResult.details()).unrecognizedProcessor());
        assertTrue(unknownLook.closed, "不认识的界面照样关上");

        // 对照：往原版唱片机放唱片属于纯摆设交互，不标成未知加工容器。
        Rig jukeboxRig = new Rig();
        jukeboxRig.world.blocks.put(LEVER, "minecraft:jukebox");
        jukeboxRig.world.blockEntities.add(LEVER);
        jukeboxRig.interactions.placed("minecraft:music_disc_13", "塞进了唱片", () -> jukeboxRig.world.held = null);
        TaskResult discResult = jukeboxRig.run(jukeboxRig.input(position(LEVER), "minecraft:music_disc_13", null, null, 1));
        assertNull(((UseDetails) discResult.details()).unrecognizedProcessor());
    }

    @Test
    void 手持物品点开不在支持布局里的界面_关窗并按不支持失败_不静默报完成() {
        Rig rig = new Rig();
        rig.world.held = new UseSeams.ReadsWorld.Held("sophisticatedbackpacks:diamond_backpack", 1);
        rig.interactions.outcome(InteractionResult.applied("打开了随身界面"), () -> { });
        FakeLook unknownLook = new FakeLook(null);
        unknownLook.unrecognized = true;
        rig.menus.look = unknownLook;

        TaskResult result = rig.run(rig.input(null, "sophisticatedbackpacks:diamond_backpack", null, null, 2));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertProblem(result, Problem.Kind.UNSUPPORTED);
        assertTrue(result.problem().message().contains("不在支持布局里的界面"), result.problem().message());
        assertTrue(unknownLook.closed, "不在支持布局里的界面同样必须关上");
    }

    @Test
    void 点开界面但内容一直没同步完_如实附注未能列出内容() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:chest");
        rig.interactions.applied("打开了箱子");
        rig.menus.look = new FakeLook(null);

        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains("内容未同步完") && result.summary().contains("未能列出里面有什么"),
                result.summary());
    }

    @Test
    void 写告示牌_字写上去才算做成一次() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:oak_sign");
        rig.world.signs.put(LEVER, UseSeams.ReadsWorld.Sign.WRITABLE);
        rig.interactions.applied("编辑界面开了");
        TaskResult result = rig.run(new UseInput(position(LEVER), null, null, null, 1, 32,
                List.of("你好", "世界"), Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(List.of("你好", "世界"), ((UseDetails) result.details()).signText());
        assertEquals(1L, ((UseDetails) result.details()).appliedTimes());
    }

    @Test
    void 写告示牌_靠近目标只带正面那一侧_普通用法不带() {
        // 面朝西的告示牌（正面水平朝向角 90）：写字路径给靠近的目标带上正面那一侧，站位因此只挑西边；
        // 不写字的普通用法不带这个约束，站位不受正背限制。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:oak_sign");
        rig.world.signs.put(LEVER, UseSeams.ReadsWorld.Sign.WRITABLE);
        rig.world.signFronts.put(LEVER, 90.0);
        rig.interactions.applied("编辑界面开了");
        TaskResult result = rig.run(new UseInput(position(LEVER), null, null, null, 1, 32,
                List.of("你好"), Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(90.0, rig.close.lastTarget.frontYaw());
        Rig plain = new Rig();
        plain.world.blocks.put(LEVER, "minecraft:lever");
        plain.interactions.applied("拉杆扳动了");
        TaskResult plainResult = plain.run(plain.input(position(LEVER), null, "minecraft:lever", null, 1));
        assertEquals(TaskResult.Status.DONE, plainResult.status());
        assertNull(plain.close.lastTarget.frontYaw());
    }

    @Test
    void 上过蜡的告示牌_不点按游戏拒绝() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:oak_sign");
        rig.world.signs.put(LEVER, UseSeams.ReadsWorld.Sign.WAXED);
        TaskResult result = rig.run(new UseInput(position(LEVER), null, null, null, 1, 32,
                List.of("你好"), Permissions.DEFAULT));
        assertProblem(result, Problem.Kind.REFUSED_BY_GAME);
        assertEquals(0, rig.interactions.builds);
    }

    @Test
    void 只捡这一下新掉出来的东西() {
        Rig rig = new Rig();
        rig.seen.put("e4", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:sheep", 11));
        rig.world.entities.put(11, new UseSeams.ReadsWorld.SeenEntity("minecraft:sheep", new BlockPos(2, 64, 2), true));
        rig.drops.before = Set.of(1);
        rig.interactions.applied("剪下了羊毛");
        TaskResult result = rig.run(rig.input(new Target.Seen("e4"), "minecraft:shears", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(Set.of(1), rig.drops.askedSince);
        assertTrue(rig.drops.pickUp.closed);
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ENTITY_AFFECTED));
    }

    @Test
    void 坐标落在圈起来的格子上_会改动它的用法要点名() {
        // 拿打火石对着圈起来的地板点：不是点名的目标，不碰，说清要用观察编号点名。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:oak_planks");
        rig.others.fenced.add(LEVER);
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:flint_and_steel", null, null, 1));
        assertProblem(result, Problem.Kind.NEED_APPROVAL);
        assertTrue(result.problem().suggestion().contains("观察编号"));
        assertEquals(0, rig.interactions.builds);
    }

    @Test
    void 圈起来的拉杆空手扳一下_不算改动照常用() {
        // 按按钮、扳拉杆不算改动世界：圈起来的也可以。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.others.fenced.add(LEVER);
        rig.interactions.applied("拉杆扳动了");
        TaskResult result = rig.run(rig.input(position(LEVER), null, "minecraft:lever", null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
    }

    @Test
    void 按类型找到的都受保护_要点名而不是说没有() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.others.fenced.add(LEVER);
        rig.nearestBlocks.add(LEVER);
        TaskResult result = rig.run(rig.input(new Target.Here(), "minecraft:wooden_hoe", "minecraft:grass_block", null, 1));
        assertProblem(result, Problem.Kind.NEED_APPROVAL);
        assertTrue(result.problem().message().contains("都受保护"), result.problem().message());
    }

    @Test
    void 坐标指着别人放的一格_照常用() {
        // 别人放的地板：归属不拦，给了坐标就是指着这一格，照常点。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:oak_planks");
        rig.interactions.applied("火点着了");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:flint_and_steel", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
    }

    @Test
    void 按类型找到圈起来的_照旧不碰() {
        // 按类型找是角色自己挑的：圈起来的也跳过，要点名才动。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.others.fenced.add(LEVER);
        rig.nearestBlocks.add(LEVER);
        TaskResult result = rig.run(rig.input(new Target.Here(), "minecraft:wooden_hoe", "minecraft:grass_block", null, 1));
        assertProblem(result, Problem.Kind.NEED_APPROVAL);
    }

    @Test
    void 对着空气用没生效_结果细节标air并说明要对着什么用() {
        Rig rig = new Rig();
        rig.interactions.outcome(InteractionResult.notApplied("手上物品没少、现场没变"), () -> { });
        TaskResult result = rig.run(rig.input(new Target.Here(), "minecraft:bone_meal", null, null, 1));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertProblem(result, Problem.Kind.NOT_POSSIBLE_HERE);
        assertTrue(result.problem().message().startsWith("对着空气用了 minecraft:bone_meal 没有效果"),
                result.problem().message());
        assertTrue(result.problem().suggestion().contains("face=up"), result.problem().suggestion());
        UseDetails details = (UseDetails) result.details();
        assertEquals("air", details.usedOn());
    }

    @Test
    void 对着方块或实体用_结果细节标block与entity() {
        Rig blockRig = new Rig();
        blockRig.world.blocks.put(LEVER, "minecraft:lever");
        blockRig.interactions.applied("拉杆扳动了");
        TaskResult onBlock = blockRig.run(blockRig.input(position(LEVER), null, null, null, 1));
        assertEquals("block", ((UseDetails) onBlock.details()).usedOn());

        Rig entityRig = new Rig();
        entityRig.seen.put("e4", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:sheep", 11));
        entityRig.world.entities.put(11, new UseSeams.ReadsWorld.SeenEntity("minecraft:sheep", new BlockPos(2, 64, 2), true));
        entityRig.interactions.applied("剪下了羊毛");
        TaskResult onEntity = entityRig.run(entityRig.input(new Target.Seen("e4"), "minecraft:shears", null, null, 1));
        assertEquals("entity", ((UseDetails) onEntity.details()).usedOn());
    }

    @Test
    void 脚边目标配朝向面_自动点脚下地面方块而非对着空气() {
        // 站在完整方块上且脚踝长着短草（可替换）：穿过短草点脚下 (0, -1, 0) 的草地 UP 面（魂符放女仆）。
        Rig onGrass = new Rig();
        onGrass.world.blocks.put(BlockPos.ZERO, "minecraft:short_grass");
        onGrass.world.replaceables.add(BlockPos.ZERO);
        onGrass.world.blocks.put(BlockPos.ZERO.below(), "minecraft:grass_block");
        onGrass.interactions.applied("女仆放出来了");
        TaskResult grassResult = onGrass.run(new UseInput(new Target.Here(),
                "touhou_little_maid:smart_slab_has_maid", null, null, 1, 32, List.of(),
                Permissions.DEFAULT, Direction.UP));
        assertEquals(TaskResult.Status.DONE, grassResult.status(), grassResult.summary());
        assertEquals(BlockPos.ZERO.below(), onGrass.interactions.lastTarget.cell());
        assertEquals(Direction.UP, onGrass.interactions.lastTarget.face());
        assertEquals("block", ((UseDetails) grassResult.details()).usedOn());

        // 站在下半砖上：feet 格本身就是非可替换地面，直接点 feet 的 UP 面。
        Rig onSlab = new Rig();
        onSlab.world.blocks.put(BlockPos.ZERO, "minecraft:oak_slab");
        onSlab.interactions.applied("女仆放出来了");
        TaskResult slabResult = onSlab.run(new UseInput(new Target.Here(),
                "touhou_little_maid:smart_slab_has_maid", null, null, 1, 32, List.of(),
                Permissions.DEFAULT, Direction.UP));
        assertEquals(TaskResult.Status.DONE, slabResult.status(), slabResult.summary());
        assertEquals(BlockPos.ZERO, onSlab.interactions.lastTarget.cell());
        assertEquals(Direction.UP, onSlab.interactions.lastTarget.face());

        // 角色正悬空（脚下两格都是空气）：如实报 NOT_POSSIBLE_HERE，不冒充对空使用。
        Rig midAir = new Rig();
        TaskResult airResult = midAir.run(new UseInput(new Target.Here(),
                "touhou_little_maid:smart_slab_has_maid", null, null, 1, 32, List.of(),
                Permissions.DEFAULT, Direction.UP));
        assertProblem(airResult, Problem.Kind.NOT_POSSIBLE_HERE);
        assertEquals("block", ((UseDetails) airResult.details()).usedOn());
    }

    @Test
    void 锄地被短草压着_先打掉草再锄() {
        // 草方块上长着短草：先过许可、打掉那一格草，记下拆掉了什么，再回来锄成耕地。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.interactions.clearAbove(LEVER.above(), "minecraft:short_grass");
        rig.interactions.applied("耕成了耕地");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:wooden_hoe", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of(LEVER.above()), rig.clears.cleared);
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_BROKEN
                && change.what().equals("minecraft:short_grass")), result.changes().toString());
        assertEquals(2, rig.interactions.builds);
    }

    @Test
    void 锄地被短草压着_许可不让就说压着什么() {
        // change_blocks 不够或草是别人种的：不打、不锄，说清目标上面压着什么和为什么不能动。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.clears.refusal = Problem.of(Problem.Kind.NEED_APPROVAL, "这次任务的 change_blocks=none", "提到 natural");
        rig.interactions.clearAbove(LEVER.above(), "minecraft:short_grass");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:wooden_hoe", null, null, 1));
        assertProblem(result, Problem.Kind.NEED_APPROVAL);
        assertTrue(result.problem().message().contains("上面压着 minecraft:short_grass"), result.problem().message());
        assertTrue(rig.clears.cleared.isEmpty());
    }

    @Test
    void 同一格草打过还压着_不打第二遍() {
        // 打完那一格还是压着（又长出来、被别人放回去）：不在同一格上来回打，如实说压着什么。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:grass_block");
        rig.interactions.clearAbove(LEVER.above(), "minecraft:short_grass");
        rig.interactions.clearAbove(LEVER.above(), "minecraft:short_grass");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:wooden_hoe", null, null, 1));
        assertProblem(result, Problem.Kind.NOT_POSSIBLE_HERE);
        assertTrue(result.problem().message().contains("上面压着 minecraft:short_grass"), result.problem().message());
        assertEquals(1, rig.clears.cleared.size());
    }

    @Test
    void 空手对工作盆取物_自动瞄准顶面盆口边沿避开侧面过滤框且不按潜行() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "create:basin");
        rig.interactions.applied("取出了盆里的铁锭");
        TaskResult result = rig.run(rig.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(Direction.UP, rig.interactions.lastTarget.face(),
                "未指定面时自动走顶面盆沿，不激活水平侧面的配方产物过滤框");
        assertTrue(rig.sneaked.isEmpty(), "空手取盆内物品不靠潜行，免得副手拿盾跳过方块交互");

        // 正上方被整格方块封死时，退回同样不激活过滤框的底面。
        Rig capped = new Rig();
        capped.world.blocks.put(LEVER, "create:basin");
        capped.world.blocks.put(LEVER.above(), "minecraft:stone");
        capped.interactions.applied("从盆底取出了东西");
        TaskResult cappedResult = capped.run(capped.input(position(LEVER), null, null, null, 1));
        assertEquals(TaskResult.Status.DONE, cappedResult.status(), cappedResult.summary());
        assertEquals(Direction.DOWN, capped.interactions.lastTarget.face());
    }

    @Test
    void 手持固体对工作盆调用use直接拦截说明_桶与扳手照常放行() {
        Rig solid = new Rig();
        solid.world.blocks.put(LEVER, "create:basin");
        TaskResult refused = solid.run(solid.input(position(LEVER), "minecraft:iron_nugget", null, null, 1));
        assertProblem(refused, Problem.Kind.NOT_POSSIBLE_HERE);
        assertTrue(refused.problem().message().contains("不能手持右键塞进工作盆"), refused.problem().message());
        assertTrue(refused.problem().suggestion().contains("machine_configure"), refused.problem().suggestion());
        assertEquals(0, solid.interactions.builds, "不点下去，避免把固体误挂上工作盆产物过滤框");
        assertEquals(0, solid.needs.requests.size(), "连去拿固体原料的一趟也省下");

        Rig bucket = new Rig();
        bucket.world.blocks.put(LEVER, "create:basin");
        bucket.interactions.applied("把水倒进了工作盆");
        TaskResult poured = bucket.run(bucket.input(position(LEVER), "minecraft:water_bucket", null, null, 1));
        assertEquals(TaskResult.Status.DONE, poured.status(), poured.summary());
    }

    @Test
    void 持水桶点工作盆直倒进目标本体_手桶变空正常结算不误报拆解或落旁格() {
        // 模拟实机：手持水桶右键工作盆本体（effectCell == 目标格），服务端确认后主手水桶变空桶，背包相应多 1 个空桶。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "create:basin");
        rig.world.blockEntities.add(LEVER);
        rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:water_bucket", 1);
        rig.world.backpackCounts.put("minecraft:water_bucket", 1);
        rig.interactions.scriptDirectPour("minecraft:water_bucket", "工作盆接收了水", () -> {
            rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:bucket", 1);
            rig.world.backpackCounts.clear();
            rig.world.backpackCounts.put("minecraft:bucket", 1);
        });

        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:water_bucket", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertFalse(result.summary().contains("拆解"), "空桶留存不是物品拆解：" + result.summary());
        assertFalse(result.summary().contains("不确认会不会做出东西"), "直倒流体进工作盆不按未知加工容器误报：" + result.summary());
        assertTrue(result.changes().stream().noneMatch(change -> change.kind() == Change.Kind.BLOCK_PLACED),
                "严禁把水泼进邻格并记为 BLOCK_PLACED：" + result.changes());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED
                && "minecraft:water_bucket".equals(change.what())), result.changes().toString());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_GAINED
                && "minecraft:bucket".equals(change.what())), result.changes().toString());
    }

    private static Target position(BlockPos cell) {
        return new Target.Position(cell.getX(), cell.getY(), cell.getZ(), null);
    }

    private static void assertProblem(TaskResult result, Problem.Kind kind) {
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(kind, result.problem().kind(), result.problem().message());
    }

    /** 一套离线替身：世界、交互、靠近、备手、去拿、观察编号、搜索、提示语、告示牌、捡东西、出行、看界面。 */
    private static final class Rig {
        final FakeWorld world = new FakeWorld();
        final FakeInteractions interactions = new FakeInteractions();
        final FakeClose close = new FakeClose();
        final FakeHand hand = new FakeHand();
        /** 背包空间：替身背包总是有一格空着，腾一格立刻做完。 */
        InventorySpace space;
        final FakeNeeds needs = new FakeNeeds();
        final Map<String, ResolvesSeen.Resolved> seen = new HashMap<>();
        final FakeRefusal refusal = new FakeRefusal();
        final FakeDrops drops = new FakeDrops();
        final FakeTravel travel = new FakeTravel();
        final FakeMenus menus = new FakeMenus();
        final FakeOthers others = new FakeOthers();
        /** 打掉压在目标上面的草木：默认放行，一刻打掉。 */
        final FakeClears clears = new FakeClears();
        /** 世界记忆：默认没接；补账的测试自己摆一份。 */
        WorldMemory memory;
        /** 设施分类：默认空标签的一套（床按种类认，原版工作台按 ID 表认）。 */
        FacilityKinds facilities = new FacilityKinds(new ReadsBlockTags() {
            @Override public Set<String> tagsOf(String blockType) {
                return Set.of();
            }
            @Override public Set<String> blocksIn(String tag) {
                return Set.of();
            }
            @Override public Set<String> allBlockTypes() {
                return Set.of();
            }
        });
        /** 附近搜索按由近到远给出的方块格子。 */
        final List<BlockPos> nearestBlocks = new ArrayList<>();
        /** 按住潜行：默认记下包过哪些动作、原样推进；测"没接上"时置空。 */
        final List<Action> sneaked = new ArrayList<>();
        HoldsSneak sneak = inner -> {
            sneaked.add(inner);
            return inner;
        };
        private long tick;

        UseInput input(Target target, String item, String block, String entity, long count) {
            return new UseInput(target, item, block, entity, count, 32, List.of(), Permissions.DEFAULT);
        }

        UseTask task(UseInput input) {
            SearchesNearby search = new SearchesNearby() {
                @Override public BlockResult nearestBlock(String blockOrTag, BlockPos center, int radius,
                        Predicate<BlockPos> skip) {
                    return new BlockResult(nearestBlocks.stream().filter(cell -> !skip.test(cell)).findFirst(), true);
                }

                @Override public EntityResult nearestEntity(String entityTypeId, BlockPos center, int radius,
                        IntPredicate skip) {
                    return new EntityResult(OptionalInt.empty(), true);
                }
            };
            UseServices services = new UseServices(world, interactions, close, hand, needs,
                    id -> Optional.ofNullable(seen.get(id)), search, refusal, FakeSignEditor::open,
                    drops, travel, menus, memory, others, space, facilities, sneak, clears);
            UseTask task = new UseTask(input, services);
            task.start(tick());
            return task;
        }

        TaskResult run(UseInput input) {
            return finish(task(input));
        }

        TaskResult finish(UseTask task) {
            for (int i = 0; i < 400; i++) {
                if (task.tick(tick()) instanceof TickResult.Finished finished) {
                    return finished.result();
                }
            }
            throw new AssertionError("任务四百刻都没结束：" + task.describe());
        }

        TickContext tick() {
            long now = ++tick;
            return new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            };
        }
    }

    /** 跑几刻后按给定结论收场的动作；记下有没有被暂停、被收尾。 */
    private static final class Scripted implements Action {
        private final int ticks;
        private final ActionStatus end;
        private final Runnable onEnd;
        private int ran;
        boolean paused;
        boolean closed;

        Scripted(int ticks, ActionStatus end, Runnable onEnd) {
            this.ticks = ticks;
            this.end = end;
            this.onEnd = onEnd;
        }

        @Override public ActionStatus tick(TickContext context) {
            if (ticks >= 0 && ++ran >= ticks) {
                onEnd.run();
                return end;
            }
            return ActionStatus.progressed();
        }

        @Override public void pause() { paused = true; }
        @Override public void close() { closed = true; }
        @Override public String describe() { return "替身动作"; }
    }

    private static final class FakeWorld implements UseSeams.ReadsWorld {
        String dimension = OVERWORLD;
        final Map<BlockPos, String> blocks = new HashMap<>();
        final Set<BlockPos> replaceables = new HashSet<>();
        final Set<BlockPos> unloaded = new HashSet<>();
        final Map<BlockPos, Fluid> fluids = new HashMap<>();
        final Map<BlockPos, BlockPos> sources = new HashMap<>();
        final Map<BlockPos, Sign> signs = new HashMap<>();
        /** 还能写的告示牌正面的水平朝向角（原版旋转角，南为 0）；没记的面朝南算。 */
        final Map<BlockPos, Double> signFronts = new HashMap<>();
        final Map<Integer, SeenEntity> entities = new HashMap<>();
        Integer ridingId;
        Held held;
        /** 门、活板门、栅栏门此刻开着没有：没记的不是门。 */
        final Map<BlockPos, Boolean> doors = new HashMap<>();
        /** 方块右键优先瞄准的面（如机械动力合成器正面 HORIZONTAL_FACING）。 */
        final Map<BlockPos, Direction> preferredFaces = new HashMap<>();

        @Override public String dimension() { return dimension; }
        BlockPos feet = BlockPos.ZERO;
        Vec3 position;
        @Override public BlockPos feet() { return feet; }
        @Override public Vec3 position() {
            return position != null ? position : Vec3.atBottomCenterOf(feet);
        }
        @Override public boolean loaded(BlockPos cell) { return !unloaded.contains(cell); }
        @Override public Optional<String> blockId(BlockPos cell) {
            return loaded(cell) ? Optional.of(blocks.getOrDefault(cell, "minecraft:air")) : Optional.empty();
        }
        @Override public boolean replaceable(BlockPos cell) {
            return air(cell) || replaceables.contains(cell);
        }
        @Override public boolean blockIs(BlockPos cell, String blockOrTag) {
            return blockId(cell).map(blockOrTag::equals).orElse(false);
        }
        @Override public Optional<BlockPos> ground(int x, int z) { return Optional.empty(); }
        final Set<BlockPos> blockEntities = new HashSet<>();
        final Map<String, Integer> backpackCounts = new HashMap<>();
        @Override public boolean hasBlockEntity(BlockPos cell) { return blockEntities.contains(cell); }
        @Override public Map<String, Integer> backpackCounts() { return Map.copyOf(backpackCounts); }
        @Override public Optional<Boolean> doorOpen(BlockPos cell) { return Optional.ofNullable(doors.get(cell)); }
        @Override public Optional<Direction> preferredInteractFace(BlockPos cell) {
            return Optional.ofNullable(preferredFaces.get(cell));
        }
        @Override public Fluid fluid(BlockPos cell) { return fluids.getOrDefault(cell, Fluid.NONE); }
        @Override public Optional<BlockPos> nearestSource(BlockPos near, int radius) {
            return Optional.ofNullable(sources.get(near));
        }
        @Override public Sign sign(BlockPos cell) { return signs.getOrDefault(cell, Sign.NOT_A_SIGN); }
        @Override public Optional<SeenEntity> entity(int entityId) { return Optional.ofNullable(entities.get(entityId)); }
        @Override public boolean riding(int entityId) { return ridingId != null && ridingId == entityId; }
        @Override public Optional<Held> heldItem() { return Optional.ofNullable(held); }
        // 与生产一致：写字的目标得是还能写的告示牌才带"只站正面那一侧"，不是告示牌给空，任务按目标没了收场；
        // 不写字的普通用法不带这个约束。
        @Override public Optional<ApproachTarget> approachTarget(ResolvedTarget target, boolean writesSign) {
            if (target.isEntity()) {
                return Optional.of(ApproachTarget.ofEntity(new AABB(target.cell())));
            }
            Double front = signs.getOrDefault(target.cell(), Sign.NOT_A_SIGN) == Sign.WRITABLE
                    ? signFronts.getOrDefault(target.cell(), 0.0) : null;
            if (writesSign && front == null) return Optional.empty();
            if (front != null) return Optional.of(ApproachTarget.onFrontSideOf(target.cell(), front));
            return Optional.of(target.face() != null
                    ? ApproachTarget.ofBlockFace(target.cell(), target.face())
                    : ApproachTarget.ofBlock(target.cell()));
        }
    }

    /** 按脚本一次次给出交互：生效、没生效、没能确认、瞄不准、一直等。 */
    private static final class FakeInteractions implements UseSeams.BuildsInteraction {
        private final Deque<UseSeams.Built> script = new ArrayDeque<>();
        int builds;
        ResolvedTarget lastTarget;

        void applied(String scene) {
            outcome(InteractionResult.applied(scene), () -> { });
        }

        /** 一次放东西的生效：出手前手上拿着它，动作收场时世界出现放下的方块。 */
        void placed(String itemId, String scene, Runnable onWorldChanged) {
            script(InteractionResult.applied(scene), onWorldChanged, new UseSeams.ReadsWorld.Held(itemId, 1));
        }

        /** 一次持流体桶直接右键目标方块本体倒流体的生效（effectCell 为目标格本身，手势为 POUR）。 */
        void scriptDirectPour(String bucketItemId, String scene, Runnable onEnd) {
            InteractionResult result = InteractionResult.applied(scene);
            UseSeams.ReadsWorld.Held held = new UseSeams.ReadsWorld.Held(bucketItemId, 1);
            InteractionResult[] settled = {null};
            Scripted action = new Scripted(2, ActionStatus.done(), () -> {
                settled[0] = result;
                onEnd.run();
            });
            script.add(new UseSeams.Built.Ready(action, () -> settled[0], ItemUseAim.Gesture.POUR, held, 0, LEVER));
        }

        // 动作结束时给出结论；没生效、没能确认的按交互动作的惯例报失败，结论照样读得到。
        void outcome(InteractionResult result, Runnable onEnd) {
            script(result, onEnd, null);
        }

        private void script(InteractionResult result, Runnable onEnd, UseSeams.ReadsWorld.Held heldBefore) {
            ActionStatus end = result.verdict() == InteractionVerdict.APPLIED
                    ? ActionStatus.done() : ActionStatus.failed(Problem.of(Problem.Kind.STUCK, result.scene(), null));
            InteractionResult[] settled = {null};
            Scripted action = new Scripted(2, end, () -> {
                settled[0] = result;
                onEnd.run();
            });
            script.add(new UseSeams.Built.Ready(action, () -> settled[0], ItemUseAim.Gesture.EMPTY_HAND,
                    heldBefore, 0, null));
        }

        /** 一次锄地被压在上面的草木挡着：要先打掉那一格。 */
        void clearAbove(BlockPos cell, String blockId) {
            script.add(new UseSeams.Built.ClearAbove(cell, blockId));
        }

        void aimFails(Problem problem) {
            script.add(new UseSeams.Built.Ready(new Scripted(1, ActionStatus.failed(problem), () -> { }),
                    () -> null, ItemUseAim.Gesture.EMPTY_HAND, null, 0, null));
        }

        Scripted forever() {
            Scripted action = new Scripted(-1, ActionStatus.done(), () -> { });
            script.add(new UseSeams.Built.Ready(action, () -> null, ItemUseAim.Gesture.EMPTY_HAND, null, 0, null));
            return action;
        }

        @Override public UseSeams.Built build(ResolvedTarget target, boolean writesSign) {
            builds++;
            lastTarget = target;
            return script.isEmpty() ? new UseSeams.Built.CannotAim(Problem.of(Problem.Kind.STUCK, "脚本用完了", null))
                    : script.poll();
        }
    }

    /** 打掉压着的草木的替身：记下打过哪几格；给了拒绝就不放行。 */
    private static final class FakeClears implements UseSeams.ClearsAbove {
        final List<BlockPos> cleared = new ArrayList<>();
        Problem refusal;

        @Override public Optional<Problem> allowed(Permissions permissions, BlockPos cell, String blockId) {
            return Optional.ofNullable(refusal);
        }

        @Override public Action clear(BlockPos cell, String blockId) {
            return new Scripted(1, ActionStatus.done(), () -> cleared.add(cell));
        }
    }

    private static final class FakeClose implements BringsPlayerClose {
        int calls;
        ApproachTarget lastTarget;

        ProtectedCells lastAvoid;

        @Override public Action toward(ApproachTarget target, Permissions permissions) {
            calls++;
            lastTarget = target;
            return new Scripted(1, ActionStatus.done(), () -> { });
        }

        @Override public Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid) {
            lastAvoid = avoid;
            return toward(target, permissions);
        }
    }

    /** 备手：按排好的打算依次回答，排完了就是已经拿好。 */
    private static final class FakeHand implements UseSeams.PreparesHand {
        final Deque<UseSeams.HandPlan> plans = new ArrayDeque<>();

        @Override public UseSeams.HandPlan hold(String item) {
            return plans.isEmpty() ? new UseSeams.HandPlan.Ready() : plans.poll();
        }
    }

    private static final class FakeNeeds implements ItemNeeds {
        final List<ItemRequest> requests = new ArrayList<>();

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            requests.add(request);
            return new Scripted(2, ActionStatus.done(), () -> { });
        }
    }

    private static final class FakeRefusal implements UseSeams.ReadsGameRefusal {
        String message;
        /** 聊天栏收到的服务端系统消息，按收到先后；记号就是条数。 */
        final List<String> chat = new ArrayList<>();
        /** 需要按翻译键走真实拒绝过滤时写进这条聊天日志。 */
        final ChatEventLog typedChat = new ChatEventLog();
        final ClientGameRefusals typedRefusals = new ClientGameRefusals(
                new OverlayMessages(), List::of, () -> 0L, typedChat);
        boolean useTypedChat;

        void addServerChat(String text, String translationKey) {
            useTypedChat = true;
            ReceivedChat base = ReceivedChat.fromServer(text, false).orElseThrow();
            typedChat.append(translationKey == null ? base : base.with(List.of(), translationKey));
        }

        @Override public Optional<String> latestMessage() { return Optional.ofNullable(message); }

        @Override public long chatMark() {
            return useTypedChat ? typedRefusals.chatMark() : chat.size();
        }

        @Override public List<String> systemMessagesSince(long mark) {
            if (useTypedChat) {
                return typedRefusals.systemMessagesSince(mark);
            }
            return List.copyOf(chat.subList((int) mark, chat.size()));
        }

        @Override public List<String> refusalMessagesSince(long mark) {
            if (useTypedChat) {
                return typedRefusals.refusalMessagesSince(mark);
            }
            return systemMessagesSince(mark);
        }
    }

    @Test
    void 对方块交互顺手捡掉落物时_扫描圆心锚定在目标方块并收窄半径与时长上限() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "create:mechanical_crafter");
        rig.world.preferredFaces.put(LEVER, Direction.NORTH);
        rig.interactions.applied("点中正面");
        TaskResult result = rig.run(rig.input(position(LEVER), "minecraft:oak_planks", null, null, 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(LEVER, rig.drops.askedScope.anchor(), "扫描圆心应锚定在被交互的目标方块坐标");
        assertTrue(rig.drops.askedScope.radiusBlocks() <= 4.0, "交互因果半径应收窄，避免吸走远处机器掉落物");
        assertTrue(rig.drops.askedScope.maxTotalTicks() > 0 && rig.drops.askedScope.maxTotalTicks() <= 160);
        assertTrue(rig.drops.askedScope.maxTargets() > 0);
    }

    @Test
    void 非潜行拿方块物品点带方块实体机器背面_邻格长出方块时失败并扣回计数且不再继续后续次数() {
        Rig rig = new Rig();
        BlockPos crafter = new BlockPos(4, 64, 4);
        BlockPos southNeighbor = crafter.relative(Direction.SOUTH);
        rig.world.blocks.put(crafter, "create:mechanical_crafter");
        rig.world.blockEntities.add(crafter);
        rig.world.preferredFaces.put(crafter, Direction.NORTH);
        rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:oak_planks", 1);
        // 显式指定南面（背面）：不覆盖调用方指定的面；交互后手里用完这 1 块、南面空气格长出橡木木板。
        rig.interactions.placed("minecraft:oak_planks", "放下了方块", () -> {
            rig.world.held = null;
            rig.world.blocks.put(southNeighbor, "minecraft:oak_planks");
        });

        TaskResult result = rig.run(new UseInput(position(crafter), "minecraft:oak_planks", null, null, 1, 32,
                List.of(), Permissions.DEFAULT, Direction.SOUTH));
        assertProblem(result, Problem.Kind.NOT_POSSIBLE_HERE);
        assertEquals(Direction.SOUTH, rig.interactions.lastTarget.face(), "显式指定面时尊重调用方，不强行覆盖");
        assertEquals(0, ((UseDetails) result.details()).appliedTimes(), "误放旁格时生效计数应扣回为 0，绝不虚计");
        assertTrue(result.remaining().stream().anyMatch(line -> line.contains("还有 1 次没做")),
                "应保留未完成剩余次数：" + result.remaining());
        assertTrue(result.problem().message().contains("未能放入目标方块")
                        && result.problem().message().contains("(4, 64, 5)"),
                "应如实报告落在了旁格而非误报进料：" + result.problem().message());
        assertFalse(result.summary().contains("放进去了"), result.summary());
        assertNull(((UseDetails) result.details()).unrecognizedProcessor(), "落块在旁格不是塞进未知加工容器");
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_PLACED
                && "minecraft:oak_planks".equals(change.what())));
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED
                && "minecraft:oak_planks".equals(change.what())));
    }

    @Test
    void 多次非潜行持方块物品点机器背面_首击落块旁格立刻停手不再继续乱放() {
        Rig rig = new Rig();
        BlockPos crafter = new BlockPos(4, 64, 4);
        BlockPos southNeighbor = crafter.relative(Direction.SOUTH);
        rig.world.blocks.put(crafter, "create:mechanical_crafter");
        rig.world.blockEntities.add(crafter);
        rig.world.preferredFaces.put(crafter, Direction.NORTH);
        rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:oak_planks", 1);
        rig.interactions.placed("minecraft:oak_planks", "放下了方块", () -> {
            rig.world.held = null;
            rig.world.blocks.put(southNeighbor, "minecraft:oak_planks");
        });

        TaskResult result = rig.run(new UseInput(position(crafter), "minecraft:oak_planks", null, null, 3, 32,
                List.of(), Permissions.DEFAULT, Direction.SOUTH));
        assertProblem(result, Problem.Kind.NOT_POSSIBLE_HERE);
        assertEquals(1, rig.interactions.builds, "首击误放旁格后应立刻停手，不再继续第 2~3 次乱放方块");
        assertEquals(0, ((UseDetails) result.details()).appliedTimes(), "首击误放不应计入生效次数");
        assertTrue(result.remaining().stream().anyMatch(line -> line.contains("还有 3 次没做")),
                "剩余次数应如实保留 3 次：" + result.remaining());
    }

    @Test
    void 潜行拿方块物品贴着机器放方块_正常按放方块记账不误报进料或未能放入() {
        Rig rig = new Rig();
        BlockPos crafter = new BlockPos(4, 64, 4);
        BlockPos southNeighbor = crafter.relative(Direction.SOUTH);
        rig.world.blocks.put(crafter, "create:mechanical_crafter");
        rig.world.blockEntities.add(crafter);
        rig.world.held = new UseSeams.ReadsWorld.Held("minecraft:cobblestone", 1);
        rig.interactions.placed("minecraft:cobblestone", "放下了方块", () -> {
            rig.world.held = null;
            rig.world.blocks.put(southNeighbor, "minecraft:cobblestone");
        });

        TaskResult result = rig.run(new UseInput(position(crafter), "minecraft:cobblestone", null, null, 1, 32,
                List.of(), Permissions.DEFAULT, Direction.SOUTH, 0, true));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertFalse(result.summary().contains("放进去了"), result.summary());
        assertFalse(result.summary().contains("未能放入目标方块"), result.summary());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_PLACED
                && "minecraft:cobblestone".equals(change.what())));
    }

    @Test
    void 连点期间发生单次大幅位置跳变时_立刻中止连点并如实回报() {
        // 模拟 use(keep_trying=10) 摇曲柄或连点时误触服务端瞬移：第 1 下后位置从 (0.5, 64, 0.5) 跳变 3 格到 (3.5, 64, 0.5)。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.world.feet = new BlockPos(0, 64, 0);
        rig.interactions.outcome(InteractionResult.notApplied("没反应"),
                () -> rig.world.position = new Vec3(3.5, 64.0, 0.5));
        rig.interactions.applied("不该继续点第 2 下");

        TaskResult result = rig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 10));
        assertProblem(result, Problem.Kind.STUCK);
        assertEquals(1, rig.interactions.builds, "发生大幅位置跳变后必须立刻中止连点，不得继续发送后续点击");
        assertTrue(result.problem().message().contains("意外位置跳变"), result.problem().message());
    }

    @Test
    void 连点期间连续两次异常位置跳动时_中止连点不再继续() {
        // 单次偏移未超 1.5 格（每次 0.7 格），但连续两次尝试间都发生异常位置跳动（且累计偏离仍未超 1.5 格）：第 2 下后中止。
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.world.position = new Vec3(0.5, 64.0, 0.5);
        rig.interactions.outcome(InteractionResult.notApplied("第 1 下没反应"),
                () -> rig.world.position = new Vec3(1.2, 64.0, 0.5));
        rig.interactions.outcome(InteractionResult.unconfirmed("第 2 下说不清"),
                () -> rig.world.position = new Vec3(0.5, 64.0, 0.5));
        rig.interactions.applied("不该继续点第 3 下");

        TaskResult result = rig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 10));
        assertProblem(result, Problem.Kind.STUCK);
        assertEquals(2, rig.interactions.builds, "连续两次异常位置跳动后应中止，不再继续第 3 下");
        assertTrue(result.problem().message().contains("连续 2 次发生异常位置跳动"), result.problem().message());
        assertTrue(result.problem().message().contains("位移 0.7 格"),
                "往返拉回时应报本次点击的实际位移而非相对起点的 0.0 格：" + result.problem().message());
    }

    @Test
    void 连点单次交互已生效且伴随合法骑乘或位置跳变时_不误杀并保留已确认变化() {
        // 1. 合法骑乘（keep_trying=10, count=1）：点中马匹后骑上并伴随 2 格位置变化，应正常 DONE 并记录骑乘变化。
        Rig mountRig = new Rig();
        mountRig.seen.put("e1", new ResolvesSeen.Resolved(WorldPosition.here(2, 64, 2), "minecraft:horse", 7));
        mountRig.world.entities.put(7, new UseSeams.ReadsWorld.SeenEntity("minecraft:horse", new BlockPos(2, 64, 2), true));
        mountRig.world.position = new Vec3(0.5, 64.0, 0.5);
        mountRig.interactions.outcome(InteractionResult.applied("骑上了马"), () -> {
            mountRig.world.ridingId = 7;
            mountRig.world.position = new Vec3(2.5, 64.0, 0.5);
        });
        TaskResult mounted = mountRig.run(new UseInput(new Target.Seen("e1"), null, null, null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 10));
        assertEquals(TaskResult.Status.DONE, mounted.status(), mounted.summary());
        assertEquals(1L, ((UseDetails) mounted.details()).appliedTimes());
        assertTrue(mounted.changes().stream().anyMatch(change -> change.kind() == Change.Kind.MOVED),
                "应保留已确认的骑乘变化：" + mounted.changes());

        // 2. 单次方块交互已生效且伴随位置跳变（keep_trying=10, count=1）：已做满次数，不误杀，保留已确认变化。
        Rig blockRig = new Rig();
        blockRig.world.blocks.put(LEVER, "minecraft:lever");
        blockRig.world.position = new Vec3(0.5, 64.0, 0.5);
        blockRig.interactions.outcome(InteractionResult.applied("拉杆生效"),
                () -> blockRig.world.position = new Vec3(3.5, 64.0, 0.5));
        TaskResult applied = blockRig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 10));
        assertEquals(TaskResult.Status.DONE, applied.status(), applied.summary());
        assertEquals(1L, ((UseDetails) applied.details()).appliedTimes());
        assertTrue(applied.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_CHANGED
                && "minecraft:lever".equals(change.what())), "应保留已确认的方块变化：" + applied.changes());
    }

    @Test
    void 连点多次交互首击生效但伴随非骑乘位置跳变时_保留首击变化并按部分完成中止后续点击() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.world.position = new Vec3(0.5, 64.0, 0.5);
        rig.interactions.outcome(InteractionResult.applied("第 1 下生效但发生位置跳变"),
                () -> rig.world.position = new Vec3(3.5, 64.0, 0.5));
        rig.interactions.applied("不该继续第 2 下");
        rig.interactions.applied("不该继续第 3 下");

        TaskResult result = rig.run(new UseInput(position(LEVER), null, "minecraft:lever", null, 3, 32,
                List.of(), Permissions.DEFAULT, null, 10));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(1L, ((UseDetails) result.details()).appliedTimes(), "应保留第 1 次已确认生效的计数");
        assertEquals(1, rig.interactions.builds, "首击发生非骑乘位置跳变后必须立即停手，不得继续第 2、3 下");
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_CHANGED
                && "minecraft:lever".equals(change.what())), "应保留第 1 次已确认变化：" + result.changes());
        assertEquals(Problem.Kind.STUCK, result.problem().kind());
        assertTrue(result.problem().message().contains("意外位置跳变"), result.problem().message());
    }

    @Test
    void 连点期间交互等待刻发生强制瞬移时_立刻中止并收尾当前动作() {
        Rig rig = new Rig();
        rig.world.blocks.put(LEVER, "minecraft:lever");
        rig.world.position = new Vec3(0.5, 64.0, 0.5);
        Scripted waiting = rig.interactions.forever();
        UseTask task = rig.task(new UseInput(position(LEVER), null, "minecraft:lever", null, 1, 32,
                List.of(), Permissions.DEFAULT, null, 10));
        // 推进到进入 INTERACT 等待刻。
        for (int i = 0; i < 4; i++) {
            TickResult step = task.tick(rig.tick());
            assertFalse(step instanceof TickResult.Finished);
        }
        // 等待确认期间角色突然被服务端强制瞬移 5 格。
        rig.world.position = new Vec3(5.5, 64.0, 0.5);
        TickResult stopped = task.tick(rig.tick());
        TaskResult result = assertInstanceOf(TickResult.Finished.class, stopped).result();
        assertProblem(result, Problem.Kind.STUCK);
        assertTrue(waiting.closed, "中止连点时应由任务基类收尾挂起的交互动作");
        assertEquals(1, rig.interactions.builds);
    }

    private static final class FakeDrops implements PicksUpDrops {
        Set<Integer> before = Set.of();
        Set<Integer> askedSince;
        PicksUpDrops.Scope askedScope;
        Scripted pickUp;

        @Override public Set<Integer> nearby() { return before; }

        @Override public Action pickUpNewSince(Set<Integer> since) {
            return pickUpNewSince(since, PicksUpDrops.Scope.DEFAULT);
        }

        @Override public Action pickUpNewSince(Set<Integer> since, PicksUpDrops.Scope scope) {
            askedSince = since;
            askedScope = scope;
            pickUp = new Scripted(2, ActionStatus.done(), () -> { });
            return pickUp;
        }
    }

    /** 受保护的格子：拿着东西用算改动世界、空手不算；fenced 里的格子圈起来了或点名保护着。 */
    private static final class FakeOthers implements UseSeams.OthersThings {
        final Set<BlockPos> fenced = new HashSet<>();

        @Override public boolean changesWorld(String heldItem, ResolvedTarget target) {
            return heldItem != null;
        }

        @Override public boolean someoneElses(ResolvedTarget target, Set<String> protectedLandmarks) {
            return fenced.contains(target.cell());
        }

        @Override public boolean someoneElsesPointedAt(ResolvedTarget target, Set<String> protectedLandmarks) {
            return fenced.contains(target.cell());
        }
    }

    private static final class FakeTravel implements UseSeams.TravelsTo {
        Scripted walk;

        @Override public Optional<Action> toward(WorldPosition where, boolean heightKnown, Permissions permissions) {
            walk = new Scripted(-1, ActionStatus.done(), () -> { });
            return Optional.of(walk);
        }
    }

    private static final class FakeMenus implements UseSeams.LooksInMenus {
        FakeLook look;

        @Override public Optional<UseSeams.MenuLook> opened(int menuBefore) {
            return Optional.ofNullable(look);
        }
    }

    private static final class FakeLook implements UseSeams.MenuLook {
        private final Map<String, Integer> contents;
        boolean unrecognized;
        boolean closed;
        private int ran;

        FakeLook(Map<String, Integer> contents) {
            this.contents = contents;
        }

        @Override public Optional<Map<String, Integer>> contents() {
            return ran >= 2 && contents != null ? Optional.of(contents) : Optional.empty();
        }
        @Override public boolean unrecognizedLayout() {
            return unrecognized;
        }
        @Override public ActionStatus tick(TickContext context) {
            return ++ran >= 2 ? ActionStatus.done() : ActionStatus.progressed();
        }
        @Override public void close() { closed = true; }
        @Override public String describe() { return "看界面替身"; }
    }

    /** 告示牌编辑界面替身：一直开着，写什么就留下什么。 */
    private static final class FakeSignEditor implements SignEditor {
        private final List<String> lines = new ArrayList<>(List.of("", "", "", ""));
        private boolean done;

        static Optional<SignEditor> open() {
            return Optional.of(new FakeSignEditor());
        }

        @Override public boolean editScreenOpen() { return true; }
        @Override public void typeLine(int lineIndex, String text) { lines.set(lineIndex, text); }
        @Override public void pressDone() { done = true; }
        @Override public Optional<List<String>> frontText() {
            return done ? Optional.of(lines.subList(0, 2)) : Optional.empty();
        }
    }
}
