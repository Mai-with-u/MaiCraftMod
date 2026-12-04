// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.BREAD;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.COBBLE;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.DIRT;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.OAK_LOG;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.PICKAXE;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.SAND;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.STICK;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.STONE;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.SWORD;
import static org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.stack;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.permission.OthersThingsTouched;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.StepDecision.Run;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TickContext;

import org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.BidirectionalChest;
import org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.FakeNetwork;
import org.maiwithu.maicraft.ability.deposit.DepositSourceTaskTestDoubles.SourceRig;

/**
 * {@code deposit} 带 {@code source} 参数从指定容器或区域箱子搬出并转存进终端或目标容器的单元测试。
 */
class DepositSourceTaskTest {

    private static final WorldPosition SOURCE_AT = WorldPosition.here(2, 64, 0);
    private static final WorldPosition TARGET_AT = WorldPosition.here(9, 64, 0);

    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void singleChestSourceEmptiesMultiRoundIntoNetworkWhilePreservingCarriedItems() {
        SourceRig rig = new SourceRig(tempDir);
        // 角色原本随身带铁镐、面包、圆石和 31 组木棍（占 34 格，只留 2 个空槽中转），副手还拿着沙子。
        rig.carry(PICKAXE, 1).carry(BREAD, 5).carry(COBBLE, 64);
        for (int i = 0; i < 31; i++) {
            rig.carry(STICK, 64);
        }
        rig.offhand = stack(SAND, 5);

        // 来源箱子里有 2 组泥土、1 把铁剑、3 个面包（共 4 格，超过角色背包仅剩的 2 个中转空格）。
        BidirectionalChest sourceChest = rig.chest(SOURCE_AT, "minecraft:chest", false);
        sourceChest.put(0, DIRT, 64);
        sourceChest.put(1, DIRT, 64);
        sourceChest.put(2, SWORD, 1);
        sourceChest.put(3, BREAD, 3);

        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        rig.network = network;

        DepositInput input = new DepositInput(
                null, new Target.Position(SOURCE_AT.x(), SOURCE_AT.y(), SOURCE_AT.z(), null),
                List.of(), null, 32, Permissions.DEFAULT, true);
        TaskResult result = rig.run(input);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, sourceChest.totalAll(), "来源箱子分两轮被彻底搬空");
        assertEquals(2, rig.opens, "只剩 2 个空格装 4 格物品，自动分两轮打开来源箱子");
        assertEquals(2, network.used.size(), "每一轮拿出的货都及时存进终端腾出空格");
        assertEquals(128, network.stored.getOrDefault(DIRT, 0));
        assertEquals(1, network.stored.getOrDefault(SWORD, 0), "来源箱子里的剑在整箱搬空时也照实存入网络");
        assertEquals(3, network.stored.getOrDefault(BREAD, 0), "来源箱子里的面包在整箱搬空时也照实存入网络");

        // 角色原本随身带的所有物品与副手物品一件不少。
        assertEquals(1, rig.carried(PICKAXE));
        assertEquals(5, rig.carried(BREAD));
        assertEquals(64, rig.carried(COBBLE));
        assertEquals(31 * 64, rig.carried(STICK));
        assertEquals(5, rig.offhand.getCount());

        DepositDetails details = assertInstanceOf(DepositDetails.class, result.details());
        assertNotNull(details.takenFrom());
        assertEquals(1, details.takenFrom().size());
        assertTrue(details.takenFrom().getFirst().contains(DIRT + " ×128"), details.takenFrom().toString());
    }

    @Test
    void areaLandmarkSourceEmptiesChestsInDistanceOrderIntoNetworkAndSkipsFurnace() {
        SourceRig rig = new SourceRig(tempDir);
        rig.carry(PICKAXE, 1).carry(COBBLE, 64);
        WorldPosition home = WorldPosition.here(10, 64, 10);
        rig.landmarks.put("家", home);

        // 熔炉离得最近（距离 1），近箱子距离 2，远箱子距离 8：熔炉必须跳过，两只箱子按由近到远依次搬空。
        BidirectionalChest furnace = rig.chest(WorldPosition.here(11, 64, 10), "minecraft:furnace", false);
        furnace.put(0, "minecraft:coal", 16);

        BidirectionalChest nearChest = rig.chest(WorldPosition.here(12, 64, 10), "minecraft:chest", false);
        nearChest.put(0, DIRT, 32);

        BidirectionalChest farBarrel = rig.chest(WorldPosition.here(18, 64, 10), "minecraft:barrel", false);
        farBarrel.put(0, SAND, 20);

        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        rig.network = network;

        DepositInput input = new DepositInput(
                null, new Target.Landmark("家"), List.of(), null, 16, Permissions.DEFAULT, true);
        TaskResult result = rig.run(input);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(16, furnace.total("minecraft:coal"), "熔炉是加工台子，按区域整理时不碰它");
        assertEquals(0, nearChest.totalAll());
        assertEquals(0, farBarrel.totalAll());
        assertEquals(List.of(nearChest.at, farBarrel.at), rig.openedPositions, "按离地标由近到远依次打开两只储物容器");
        assertEquals(32, network.stored.getOrDefault(DIRT, 0));
        assertEquals(20, network.stored.getOrDefault(SAND, 0));
        assertEquals(64, rig.carried(COBBLE), "角色原本随身带的圆石保留不动");
    }

    @Test
    void sourceWithItemsTagAndCountMovesOnlyMatchingItemsUpToCount() {
        SourceRig rig = new SourceRig(tempDir);
        rig.carry(DIRT, 10);

        BidirectionalChest sourceChest = rig.chest(SOURCE_AT, "minecraft:chest", false);
        sourceChest.put(0, OAK_LOG, 32);
        sourceChest.put(1, DIRT, 32);
        sourceChest.put(2, STONE, 64);

        BidirectionalChest targetChest = rig.chest(TARGET_AT, "minecraft:chest", false);

        DepositInput input = new DepositInput(
                new Target.Position(TARGET_AT.x(), TARGET_AT.y(), TARGET_AT.z(), null),
                new Target.Position(SOURCE_AT.x(), SOURCE_AT.y(), SOURCE_AT.z(), null),
                List.of("#minecraft:logs", DIRT), 40, 32, Permissions.DEFAULT, false);
        TaskResult result = rig.run(input);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(32, targetChest.total(OAK_LOG));
        assertEquals(8, targetChest.total(DIRT));
        assertEquals(0, targetChest.total(STONE));
        assertEquals(24, sourceChest.total(DIRT), "来源箱子里超出 count=40 的 24 件泥土留在原箱");
        assertEquals(64, sourceChest.total(STONE), "未匹配的石头留在原箱");
        assertEquals(10, rig.carried(DIRT), "角色原本随身带的 10 件泥土不混入搬运账");
    }

    @Test
    void targetFullMidwayStopsFurtherRoundsAndReportsRemainingInBackpack() {
        SourceRig rig = new SourceRig(tempDir);
        // 留 2 个空槽给中转，其余 34 格装满木棍。
        for (int i = 0; i < 34; i++) {
            rig.carry(STICK, 64);
        }

        BidirectionalChest sourceChest = rig.chest(SOURCE_AT, "minecraft:chest", false);
        sourceChest.put(0, DIRT, 64);
        sourceChest.put(1, DIRT, 64);
        sourceChest.put(2, DIRT, 64);

        // 目标箱子只留 1 格空位（只能装下 64 件），其余 26 格塞满石头。
        BidirectionalChest targetChest = rig.chest(TARGET_AT, "minecraft:chest", false);
        targetChest.fill(STONE);
        targetChest.slots.set(0, ItemStack.EMPTY);

        DepositInput input = new DepositInput(
                new Target.Position(TARGET_AT.x(), TARGET_AT.y(), TARGET_AT.z(), null),
                new Target.Position(SOURCE_AT.x(), SOURCE_AT.y(), SOURCE_AT.z(), null),
                List.of(), null, 32, Permissions.DEFAULT, false);
        TaskResult result = rig.run(input);

        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(64, stored(result));
        assertEquals(64, targetChest.total(DIRT));
        assertEquals(64, sourceChest.total(DIRT), "第一轮没存完就立即停止，不再回头开来源箱子搬第三组");
        assertEquals(64, rig.carried(DIRT), "第一轮没塞进目标箱子的 64 件留在背包并如实报余量");
        assertTrue(result.remaining().stream().anyMatch(line -> line.contains(DIRT) && line.contains("64")),
                result.remaining().toString());
    }

    @Test
    void fullBackpackCannotTransitAndFailsWithInventoryFull() {
        SourceRig rig = new SourceRig(tempDir);
        for (int i = 0; i < 36; i++) {
            rig.carry(STICK, 64);
        }
        BidirectionalChest sourceChest = rig.chest(SOURCE_AT, "minecraft:chest", false);
        sourceChest.put(0, DIRT, 32);

        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        rig.network = network;

        DepositInput input = new DepositInput(
                null, new Target.Position(SOURCE_AT.x(), SOURCE_AT.y(), SOURCE_AT.z(), null),
                List.of(), null, 32, Permissions.DEFAULT, true);
        TaskResult result = rig.run(input);

        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.INVENTORY_FULL, result.problem().kind());
        assertEquals(32, sourceChest.total(DIRT));
    }

    @Test
    void rejectsMalformedSourceAreaToAreaShufflingAndSameContainerSelfMove() {
        SourceRig rig = new SourceRig(tempDir);
        DepositModule module = new DepositModule(rig.services(), rig.backpack(), anythingRegistered());

        // 1. 模块层拒绝残缺坐标写法。
        ParamValues badParams = module.spec().paramSpecs()
                .parse(JsonParser.parseString("{\"source\":\"[1,2]\"}").getAsJsonObject())
                .params();
        StepDecision malformed = module.decide(stepOf(Goal.of("maicraft:deposit", null, badParams), rig.tick()));
        StepDecision.Finish malformedFinish = assertInstanceOf(StepDecision.Finish.class, malformed);
        assertEquals(Problem.Kind.INVALID_PARAMETER, malformedFinish.result().problem().kind());

        // 2. 区域 source 未配 into=network 也未点名单个目标容器：拒绝在同一片箱子之间倒腾。
        rig.landmarks.put("家", SOURCE_AT);
        rig.chest(SOURCE_AT, "minecraft:chest", false).put(0, DIRT, 16);
        TaskResult areaShuffle = rig.run(new DepositInput(
                null, new Target.Landmark("家"), List.of(), null, 32, Permissions.DEFAULT, false));
        assertEquals(TaskResult.Status.FAILED, areaShuffle.status());
        assertEquals(Problem.Kind.INVALID_PARAMETER, areaShuffle.problem().kind());

        // 3. source 与 target 指向同一格容器：拒绝自搬。
        Target sameCell = new Target.Position(SOURCE_AT.x(), SOURCE_AT.y(), SOURCE_AT.z(), null);
        TaskResult selfMove = rig.run(new DepositInput(
                sameCell, sameCell, List.of(), null, 32, Permissions.DEFAULT, false));
        assertEquals(TaskResult.Status.FAILED, selfMove.status());
        assertEquals(Problem.Kind.INVALID_PARAMETER, selfMove.problem().kind());
    }

    @Test
    void namedForeignSourceChestReportsOthersTookAndUpdatesWorldMemory() {
        SourceRig rig = new SourceRig(tempDir);
        rig.foreignOwnerUuid = "00000000-0000-0000-0000-000000000099";
        rig.foreignOwnerName = "玩家甲";

        BidirectionalChest sourceChest = rig.chest(SOURCE_AT, "minecraft:chest", true);
        sourceChest.put(0, DIRT, 16);

        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        rig.network = network;

        DepositInput input = new DepositInput(
                null, new Target.Position(SOURCE_AT.x(), SOURCE_AT.y(), SOURCE_AT.z(), null),
                List.of(), null, 32, Permissions.DEFAULT, true);
        TaskResult result = rig.run(input);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(16, network.stored.getOrDefault(DIRT, 0));
        assertTrue(rig.memory.recordAt(MemoryKind.CONTAINER, SOURCE_AT)
                .map(record -> record.openedBefore() && record.contents().isEmpty())
                .orElse(false), "搬空后关箱前把空箱状态更新进世界记忆");
        assertEquals(1, rig.touchedEvents.size(), "点名搬空别人放的箱子时发一条 others_things_touched 事件");
        assertEquals(OthersThingsTouched.Action.TOOK, rig.touchedEvents.getFirst().action());
        assertEquals("玩家甲", rig.touchedEvents.getFirst().owner());
    }

    @Test
    void itemsObjectArrayShapeParsesItemAndOptionalCountAndRejectsOldShape() {
        SourceRig rig = new SourceRig(tempDir);
        DepositModule module = new DepositModule(rig.services(), rig.backpack(), anythingRegistered());

        // 新形状：[{item, count?}]，给了 count 记"只存几件"，不给存全部。
        DepositInput capped = inputOf(module, rig, "{\"items\": [{\"item\": \"minecraft:cod\", \"count\": 5}]}");
        assertEquals(List.of("minecraft:cod"), capped.itemIds());
        assertEquals(Map.of("minecraft:cod", 5), capped.itemCounts());

        DepositInput uncapped = inputOf(module, rig, "{\"items\": [{\"item\": \"#minecraft:fishes\"}]}");
        assertEquals(List.of("#minecraft:fishes"), uncapped.itemIds());
        assertTrue(uncapped.itemCounts().isEmpty(), "没给 count 就是存全部");

        // 缺 item 键：当场拒绝，出路指向新形状。
        assertRejected(module, rig, "{\"items\": [{\"count\": 3}]}");

        // 旧形状（字符串数组）不再接受：模型从 obtain 泛化传来的写法当场报回新形状。
        assertRejected(module, rig, "{\"items\": [\"minecraft:dirt\"]}");
    }

    @Test
    void itemsBeyondCapAndWrongItemIdAreRejectedBeforeAnyTask() {
        SourceRig rig = new SourceRig(tempDir);
        DepositModule module = new DepositModule(rig.services(), rig.backpack(), new ReadsItemRegistry() {
            @Override public boolean itemExists(String itemId) {
                return itemId.equals("minecraft:cod");
            }

            @Override public boolean tagHasItems(String tagId) {
                return tagId.equals("minecraft:fishes");
            }

            @Override public String missing(String itemIdOrTag) {
                return "物品 " + itemIdOrTag + " 不存在";
            }
        });

        // 超过项数上限：攒齐一次报回，不进世界。
        StringBuilder many = new StringBuilder("{\"items\": [");
        for (int i = 0; i < 17; i++) {
            if (i > 0) many.append(", ");
            many.append("{\"item\": \"minecraft:cod\"}");
        }
        many.append("]}");
        StepDecision.Finish capped = rejected(module, rig, many.toString());
        assertTrue(capped.result().problem().message().contains("最多 16 项"),
                capped.result().problem().message());

        // 写岔的物品 ID：下达当场报回并给注册表的说法，不再静默当成没有这一项。
        StepDecision.Finish wrong = rejected(module, rig, "{\"items\": [{\"item\": \"minecraft:cod_\", \"count\": 5}]}");
        assertTrue(wrong.result().problem().message().contains("minecraft:cod_ 不存在"),
                wrong.result().problem().message());
    }

    /** 形状与物品 ID 都立不住的当场收场：参数错误，问题原话带回。 */
    private static StepDecision.Finish rejected(DepositModule module, SourceRig rig, String paramsJson) {
        ParamValues params = module.spec().paramSpecs()
                .parse(JsonParser.parseString(paramsJson).getAsJsonObject()).params();
        StepDecision decision = module.decide(stepOf(Goal.of("maicraft:deposit", null, params), rig.tick()));
        return assertInstanceOf(StepDecision.Finish.class, decision);
    }

    /** 替身：什么物品与标签都算登记过；只关心 items 形状的用例用它。 */
    private static ReadsItemRegistry anythingRegistered() {
        return new ReadsItemRegistry() {
            @Override public boolean itemExists(String itemId) {
                return true;
            }

            @Override public boolean tagHasItems(String tagId) {
                return true;
            }

            @Override public String missing(String itemIdOrTag) {
                return "物品 " + itemIdOrTag + " 不存在";
            }
        };
    }

    /** 按参数表解析后交给模块决定，取跑起来的任务输入。 */
    private static DepositInput inputOf(DepositModule module, SourceRig rig, String paramsJson) {
        ParamValues params = module.spec().paramSpecs()
                .parse(JsonParser.parseString(paramsJson).getAsJsonObject()).params();
        StepDecision decision = module.decide(stepOf(Goal.of("maicraft:deposit", null, params), rig.tick()));
        Run run = assertInstanceOf(StepDecision.Run.class, decision);
        return assertInstanceOf(DepositInput.class, run.input());
    }

    /** 形状写错的当场收场：参数错误，出路里写着正确的对象数组形状。 */
    private static void assertRejected(DepositModule module, SourceRig rig, String paramsJson) {
        ParamValues params = module.spec().paramSpecs()
                .parse(JsonParser.parseString(paramsJson).getAsJsonObject()).params();
        StepDecision decision = module.decide(stepOf(Goal.of("maicraft:deposit", null, params), rig.tick()));
        StepDecision.Finish finish = assertInstanceOf(StepDecision.Finish.class, decision);
        assertEquals(Problem.Kind.INVALID_PARAMETER, finish.result().problem().kind());
        assertTrue(finish.result().problem().suggestion().contains("对象数组"),
                finish.result().problem().suggestion());
    }

    private static StepContext stepOf(Goal goal, TickContext tick) {
        return new StepContext() {
            @Override public Goal goal() { return goal; }
            @Override public int stepIndex() { return 0; }
            @Override public TickContext tick() { return tick; }
        };
    }

    private static int stored(TaskResult result) {
        return result.changes().stream()
                .filter(change -> change.kind() == Change.Kind.ITEM_STORED)
                .mapToInt(Change::count)
                .sum();
    }
}
