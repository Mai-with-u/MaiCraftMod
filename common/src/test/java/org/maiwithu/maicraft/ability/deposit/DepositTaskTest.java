// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import org.maiwithu.maicraft.behavior.inventory.containers.BucketMenuDouble;
import java.util.List;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

import org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.FakeChest;
import org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.FakeNetwork;
import org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.Rig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.DIRT;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.SAND;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.STONE;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.COBBLE;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.NEAR;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.FAR;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.stored;
import static org.maiwithu.maicraft.ability.deposit.DepositTaskTestDoubles.stack;

/** 存东西的任务：挑容器、点开、逐笔搬、满了换下一只、被打断重新点开，都对着离线替身跑。 */
class DepositTaskTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 点名机器投水桶_按数量补水并只记录实际回包的空桶() {
        Rig rig = new Rig().carry("minecraft:water_bucket", 1).carry("minecraft:water_bucket", 1);
        rig.buckets = new BucketMenuDouble(2, 2).input();
        TaskResult result = rig.run(rig.input(new Target.Position(2, 64, 0, null), List.of("minecraft:water_bucket"), 1));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains("取回 1 个空桶"), result.summary());
        assertEquals(0, stored(result));
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_GAINED
                && change.what().equals("minecraft:bucket") && change.count() == 1));
    }

    @Test
    void 附近挑箱子不把水桶投进机器() {
        Rig rig = new Rig().carry("minecraft:water_bucket", 1);
        rig.buckets = new BucketMenuDouble(1, 1).input();
        rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of("minecraft:water_bucket"), 1));
        assertEquals(1, stored(result), result.summary());
        assertEquals(0, rig.carried("minecraft:bucket"));
    }

    @Test
    void 不点名时工具食物和一组垫脚方块留身上_其余存进箱子() {
        Rig rig = new Rig();
        rig.carry("minecraft:iron_pickaxe", 1).carry("minecraft:bread", 5).carry(COBBLE, 64).carry(COBBLE, 64)
                .carry(DIRT, 32);
        FakeChest chest = rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(64, chest.total(COBBLE));
        assertEquals(32, chest.total(DIRT));
        assertEquals(64, rig.carried(COBBLE), "第一组建材留在身上当垫脚");
        assertEquals(5, rig.carried("minecraft:bread"));
        assertTrue(chest.closed);
        assertEquals(96, stored(result));
    }

    @Test
    void 只存一部分时拆成半堆放进一格_不多搬() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeChest chest = rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of(DIRT), 10));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(10, chest.total(DIRT));
        assertEquals(22, rig.carried(DIRT));
        assertEquals(10, stored(result));
    }

    @Test
    void 只存一部分时跳过不收这样东西的格_放进下一格() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeChest chest = rig.chest(NEAR, false);
        chest.refusing.add(0);
        TaskResult result = rig.run(rig.input(null, List.of(DIRT), 10));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(chest.slots.get(0).isEmpty(), "第一格不收，空着");
        assertEquals(10, chest.total(DIRT));
        assertEquals(22, rig.carried(DIRT));
    }

    @Test
    void 界面刚刷新那一刻点不出去_下一刻再点_照常存完不判成放不下() {
        // 整堆的快速移动撞上一下"本刻发不出去"。
        Rig whole = new Rig();
        whole.carry(DIRT, 32);
        FakeChest wholeChest = whole.chest(NEAR, false);
        wholeChest.notReadyClicks = 1;
        TaskResult first = whole.run(whole.input(null, List.of(DIRT), null));
        assertEquals(TaskResult.Status.DONE, first.status(), first.summary());
        assertEquals(32, wholeChest.total(DIRT));
        assertEquals(0, wholeChest.notReadyClicks, "发不出去的那一下被下一刻补上了");

        // 拆半堆的几下普通点击里，头两下撞上"本刻发不出去"：不跳过那几下，只存要的 10 件。
        Rig part = new Rig();
        part.carry(SAND, 32);
        FakeChest partChest = part.chest(NEAR, false);
        partChest.notReadyClicks = 2;
        TaskResult second = part.run(part.input(null, List.of(SAND), 10));
        assertEquals(TaskResult.Status.DONE, second.status(), second.summary());
        assertEquals(10, partChest.total(SAND));
        assertEquals(22, part.carried(SAND));
        assertEquals(0, partChest.notReadyClicks);
    }

    @Test
    void 补料箱下面的溜槽抽走一部分_离开背包的不再算没存下() {
        // 实机：往补料箱存齿轮，下面的溜槽一边往外抽；背包少了 32 件、箱子只多了 16 件。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeChest chest = rig.chest(NEAR, false);
        chest.drainPerMove = 16;
        TaskResult result = rig.run(rig.input(null, List.of(DIRT), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, rig.carried(DIRT));
        assertEquals(16, chest.total(DIRT));
        assertTrue(result.summary().contains("抽走"), result.summary());
        assertTrue(result.remaining().isEmpty(), result.remaining().toString());
        assertTrue(result.unconfirmed().stream().anyMatch(change -> change.note().contains("溜槽")),
                result.unconfirmed().toString());
    }

    @Test
    void 存进网络_拿出终端一样样存进去_不找箱子() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32).carry(SAND, 16);
        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        rig.network = network;
        TaskResult result = rig.run(new DepositInput(null, List.of(DIRT, SAND), null, 32, Permissions.DEFAULT, true));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, rig.carried(DIRT));
        assertEquals(0, rig.carried(SAND));
        assertEquals(0, rig.opens, "存进网络不去开箱子");
        assertEquals(List.of(2), network.batches, "两样一次交给终端，不每样开关一次");
        assertEquals(List.of("无线终端"), network.used, "身上带着无线终端就拿出来开，不走路");
        assertEquals(48, stored(result));
    }

    @Test
    void 存进网络_count按件存_不整格多存() {
        // 实机：count=8 却存进了一整格 64 件。count 是件数，8 件就只离开背包 8 件。
        Rig rig = new Rig();
        rig.carry(DIRT, 64);
        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        rig.network = network;
        TaskResult result = rig.run(new DepositInput(null, List.of(DIRT), 8, 32, Permissions.DEFAULT, true));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(56, rig.carried(DIRT));
        assertEquals(8, stored(result));
    }

    @Test
    void 存进网络_没带无线终端_走去附近装着的终端() {
        // 身上没带无线终端：在身边 radius 格内找墙上装着的终端，走过去点开存。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeNetwork network = new FakeNetwork(rig);
        network.terminals.add(new BlockPos(5, 0, 3));
        rig.network = network;
        TaskResult result = rig.run(new DepositInput(null, List.of(DIRT), null, 32, Permissions.DEFAULT, true));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, rig.carried(DIRT));
        assertEquals(List.of("装着的终端"), network.used);
        assertTrue(network.searches.getFirst().nearMeFirst());
        assertEquals(32, network.searches.getFirst().radius());
    }

    @Test
    void 存进网络_给了地方就去那里的终端_不用身上的() {
        // 点了那台终端的坐标：走过去用它，身上带着的无线终端不拿出来。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeNetwork network = new FakeNetwork(rig);
        network.wireless = true;
        network.terminals.add(new BlockPos(40, 64, 0));
        rig.network = network;
        TaskResult result = rig.run(new DepositInput(new Target.Position(40, 64, 0, null), List.of(DIRT), null, 32,
                Permissions.DEFAULT, true));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of("装着的终端"), network.used);
        assertEquals(new BlockPos(40, 64, 0), network.searches.getFirst().near());
        assertEquals(1, network.searches.getFirst().radius(), "点名一格只认那一格和紧挨着的一圈");
    }

    @Test
    void 点名一格没有容器_装着终端_不写into也存进网络() {
        // 对着墙上的 ME 终端说"存进去"：那里没有箱子，存进终端连着的网络，不报"那里没有容器"。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeNetwork network = new FakeNetwork(rig);
        network.terminals.add(new BlockPos(7, 64, 7));
        rig.network = network;
        TaskResult result = rig.run(rig.input(new Target.Position(7, 64, 7, null), List.of(DIRT), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, rig.opens);
        assertEquals(0, rig.carried(DIRT));
        assertEquals(List.of("装着的终端"), network.used);
    }

    @Test
    void 点名一格没有容器也没有终端_照旧说那里没有容器() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.network = new FakeNetwork(rig);
        TaskResult result = rig.run(rig.input(new Target.Position(7, 64, 7, null), List.of(DIRT), null));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().message().contains("那里没有容器"), result.problem().message());
    }

    @Test
    void 点名压印器等非容器方块紧挨着终端_禁止跨格劫持进网络并明确报错() {
        // 目标坐标显式指向 (7, 64, 7) 的压印器，隔壁 (8, 64, 7) 线缆上装着 ME 终端：
        // into="container" 时严禁跨格静默把物品塞进隔壁 ME 网络，直接报错指出目标不是存储容器并提示 into="network"。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.blocks.put(WorldPosition.here(7, 64, 7), "ae2:inscriber");
        FakeNetwork network = new FakeNetwork(rig);
        network.terminals.add(new BlockPos(8, 64, 7));
        rig.network = network;

        TaskResult result = rig.run(rig.input(new Target.Position(7, 64, 7, null), List.of(DIRT), null));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(network.used.isEmpty(), "严禁跨格转投隔壁 ME 终端");
        assertEquals(32, rig.carried(DIRT), "背包里的东西原封不动");
        assertTrue(result.problem().message().contains("ae2:inscriber"), result.problem().message());
        assertTrue(result.problem().message().contains("不是存储容器"), result.problem().message());
        assertTrue(result.problem().message().contains("into=\"network\""), result.problem().message());
    }

    @Test
    void 存进网络_身上没带附近也没有终端_如实说() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.network = new FakeNetwork(rig);
        TaskResult result = rig.run(new DepositInput(null, List.of(DIRT), null, 32, Permissions.DEFAULT, true));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().message().contains("身上没有绑了访问点的无线终端"), result.problem().message());
        assertTrue(result.problem().message().contains("没有 ME 终端"), result.problem().message());
        assertEquals(32, rig.carried(DIRT));
    }

    @Test
    void 存进网络_没装联动如实说() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        TaskResult result = rig.run(new DepositInput(null, List.of(DIRT), null, 32, Permissions.DEFAULT, true));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
    }

    @Test
    void 副手攥着该存的零碎_先放回背包一起存() {
        // 副手拿着玫瑰石英：整理背包时先换回背包再存进箱子，不留在手里。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.offhand = stack(SAND, 5);
        FakeChest chest = rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(rig.offhand.isEmpty(), "副手的东西放回了背包");
        assertEquals(5, chest.total(SAND));
        assertEquals(32, chest.total(DIRT));
    }

    @Test
    void 副手的盾照旧留着() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.offhand = stack("minecraft:shield", 1);
        FakeChest chest = rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals("minecraft:shield", BuiltInRegistries.ITEM.getKey(rig.offhand.getItem()).toString());
        assertEquals(32, chest.total(DIRT));
    }

    @Test
    void 第一只装满了换第二只() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeChest full = rig.chest(NEAR, false);
        full.fill(STONE);
        FakeChest empty = rig.chest(FAR, false);
        TaskResult result = rig.run(rig.input(null, List.of(DIRT), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(32, empty.total(DIRT));
        assertTrue(full.closed && empty.closed);
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result().contains("放不下")));
    }

    @Test
    void 都满了_部分完成并写明还剩多少() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32).carry(SAND, 32);
        FakeChest chest = rig.chest(NEAR, false);
        chest.fill(STONE);
        chest.slots.set(0, ItemStack.EMPTY);
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.remaining().stream().anyMatch(left -> left.contains(SAND) && left.contains("32")));
    }

    @Test
    void 附近只有别人的箱子_先问() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.chest(NEAR, true);
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NEED_APPROVAL, result.problem().kind());
        assertEquals(0, rig.opens);
    }

    @Test
    void 点名别人的箱子_照样存() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeChest chest = rig.chest(NEAR, true);
        TaskResult result = rig.run(rig.input(new Target.Position(NEAR.x(), NEAR.y(), NEAR.z(), null), List.of(), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(32, chest.total(DIRT));
    }

    @Test
    void 点名运输矿车_存进它身上() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        FakeChest cart = new FakeChest(rig, NEAR, false);
        rig.creatures.put("e3", cart);
        TaskResult result = rig.run(rig.input(new Target.Seen("e3"), List.of(), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(32, cart.total(DIRT));
        assertEquals(1, rig.creatureOpens);
        assertEquals(0, rig.opens, "点名生物不去开方块容器");
        assertTrue(result.changes().stream().anyMatch(change -> change.note().contains("身上")),
                "存进了哪写明是它身上");
    }

    @Test
    void 点名的生物不在了_如实说() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        TaskResult result = rig.run(rig.input(new Target.Seen("e9"), List.of(), null));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().message().contains("e9"));
    }

    @Test
    void 不点名时不挑生物身上存() {
        // 附近只有一辆运输矿车：自动挑存放处不算会走的生物，照实说附近没有容器。
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.creatures.put("e3", new FakeChest(rig, NEAR, false));
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(0, rig.creatureOpens);
    }

    @Test
    void 打不开就换下一只() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.chest(NEAR, false).locked = true;
        FakeChest second = rig.chest(FAR, false);
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(32, second.total(DIRT));
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.tried().contains("打开")));
    }

    @Test
    void 一只都打不开_按打不开的原因失败() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.chest(NEAR, false).locked = true;
        TaskResult result = rig.run(rig.input(null, List.of(), null));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.REFUSED_BY_GAME, result.problem().kind());
    }

    @Test
    void 搬到一半被打断_先关界面_恢复后重新点开接着存() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32).carry(SAND, 32);
        FakeChest chest = rig.chest(NEAR, false);
        DepositTask task = rig.task(rig.input(null, List.of(), null));
        while (chest.total(DIRT) == 0) task.tick(rig.tick());
        task.pause();
        assertTrue(chest.closed, "被打断时先关上界面");
        TaskResult result = rig.finish(task);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(2, rig.opens);
        assertEquals(32, chest.total(SAND));
    }

    @Test
    void 被取消时关上界面_结算过的照记_没结算的进未确认() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32).carry(SAND, 32);
        FakeChest chest = rig.chest(NEAR, false);
        DepositTask task = rig.task(rig.input(null, List.of(), null));
        // 泥土那一笔结算过了，沙子刚搬进去还没来得及结算就被取消。
        while (chest.total(SAND) == 0) task.tick(rig.tick());
        TaskResult result = task.close(CloseReason.CANCELLED);
        assertTrue(chest.closed);
        assertEquals(TaskResult.Status.CANCELLED, result.status());
        assertEquals(32, stored(result));
        assertEquals(1, result.unconfirmed().size());
    }

    @Test
    void 标签点名只存挂着标签的东西() {
        Rig rig = new Rig();
        rig.carry("minecraft:oak_log", 16).carry(DIRT, 32);
        FakeChest chest = rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of("#minecraft:logs"), null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(16, chest.total("minecraft:oak_log"));
        assertEquals(0, chest.total(DIRT));
    }

    @Test
    void 身上没有可存的东西_直接完成() {
        Rig rig = new Rig();
        rig.carry(DIRT, 32);
        rig.chest(NEAR, false);
        TaskResult result = rig.run(rig.input(null, List.of("minecraft:diamond"), null));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(0, rig.opens);
        // 结果要点名物品不在身上且这次什么都没存，避免被读成"要存的都存完了"。
        assertTrue(result.summary().contains("minecraft:diamond"), result.summary());
        assertTrue(result.summary().contains("没有存入任何东西"), result.summary());
    }

    @Test
    void 向网络存物部分存入余下满类型上限拒收时_摘要与问题如实透出拒收原因() {
        Rig rig = new Rig();
        rig.carry(DIRT, 16).carry(SAND, 24);
        Problem rejection = Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "已满/类型上限拒收，余下 24 件未存入",
                "给 ME 驱动器增加新的存储元件或腾出磁盘空间后再存");
        rig.network = new NetworkStorage() {
            @Override public boolean reachable(TerminalSearch search) { return true; }

            @Override public TerminalPick store(List<BackpackStack> stacks, String purpose, TerminalSearch search,
                    TaskRecords records) {
                record PartialNetworkAction(Rig owner, TaskRecords ledger, Problem reason)
                        implements Action, ReportsStoreProblem {
                    @Override public ActionStatus tick(TickContext context) {
                        // 已有种类泥土成功存入 16 件，新种类沙子因满类型上限被拒收。
                        owner.take(DIRT, 16);
                        ledger.change(new Change(Change.Kind.ITEM_STORED, DIRT, 16, "存东西：存进了网络"));
                        return ActionStatus.done();
                    }

                    @Override public String describe() { return "部分存入网络"; }
                    @Override public Optional<Problem> storeProblem() { return Optional.of(reason); }
                }
                return new TerminalPick.Chosen(new PartialNetworkAction(rig, records, rejection));
            }
        };
        DepositInput input = new DepositInput(null, List.of(), null, 32, Permissions.DEFAULT, true);
        TaskResult result = rig.run(input);
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.problem().message().contains("已满/类型上限拒收"), result.problem().message());
        assertTrue(result.summary().contains("已满/类型上限拒收"), result.summary());
        assertFalse(result.problem().message().contains("附近的容器都满了"), result.problem().message());
    }
}
