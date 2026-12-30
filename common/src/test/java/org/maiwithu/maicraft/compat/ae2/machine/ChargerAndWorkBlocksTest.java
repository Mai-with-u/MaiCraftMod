// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.RunRequest;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.compat.ae2.Ae2MenuSlots;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 阶段 1 工作方块离线测试：覆盖充能器与木质曲柄防毁纪律、充能器弹出的点名过滤与收出复核、
 * 曲柄放置面校验、振动室燃料与空桶阻塞提示、物质聚合器阈值提示与低值杂物筛选、
 * ME 箱子相对顶面分流、陨石储罐 16,000 mB 读数、水晶催生器前后两面连网口。
 */
class ChargerAndWorkBlocksTest {

    private static final BlockPos AT = new BlockPos(10, 64, 10);

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 充能器读数同步槽内电量与非正面五面接口_曲柄满电或拒转立刻停摇() {
        // 带电工具读数：working、槽 0、item_energy 与 item_energy_max 全部透出。
        Ae2MachineReads.ChargerView charging = new Ae2MachineReads.ChargerView(
                Direction.SOUTH, true, "ae2:portable_item_cell_1k", 1, true, 4000.0, 20000.0);
        MachineState state = ChargerDeviceOps.buildChargerState(charging);
        assertEquals(MachineState.Activity.RUNNING, state.activity());
        assertEquals(true, state.readings().get("working"));
        assertEquals("ae2:portable_item_cell_1k", state.readings().get("slot_0"));
        assertEquals(4000.0, state.readings().get("item_energy"));
        assertEquals(20000.0, state.readings().get("item_energy_max"));
        assertEquals(1, state.shown().size());

        // 曲柄防毁纪律：未满电且 canTurn==true 且冷却归零才允许摇；满电或 canTurn==false 立刻停摇绝不空摇销毁。
        Ae2MachineReads.CrankView canTurn = new Ae2MachineReads.CrankView(Direction.UP, AT, 0f, true);
        Ae2MachineReads.CrankView cannotTurn = new Ae2MachineReads.CrankView(Direction.UP, AT, 0f, false);
        Ae2MachineReads.ChargerView fullTool = new Ae2MachineReads.ChargerView(
                Direction.SOUTH, false, "ae2:portable_item_cell_1k", 1, true, 20000.0, 20000.0);

        assertTrue(ChargerFullRun.shouldTurnCrank(charging, canTurn, 0));
        assertFalse(ChargerFullRun.shouldTurnCrank(charging, canTurn, 5), "rotation 冷却期内不连点");
        assertFalse(ChargerFullRun.shouldTurnCrank(charging, cannotTurn, 0), "canTurn 为假必须立刻停摇");
        assertFalse(ChargerFullRun.shouldTurnCrank(fullTool, canTurn, 0), "工具满电必须立刻停摇");
        assertFalse(ChargerFullRun.shouldTurnCrank(charging, canTurn, 0, ChargerFullRun.MAX_CONSECUTIVE_CRANK_REFUSALS),
                "连续未旋转拒转达上限必须立刻停摇，绝不空摇销毁曲柄");

        // 木质曲柄读数与有效附着面校验：充能器/压印器非正面 5 面、水晶催生器前后 2 面。
        MachineState crankState = ChargerDeviceOps.CrankDeviceOps.buildCrankState(canTurn);
        assertEquals("up", crankState.readings().get("facing"));
        assertEquals(AT.toShortString(), crankState.readings().get("attached_to"));

        assertFalse(CrankPlacementRule.isAttachableFace("ae2:charger", Direction.NORTH, Direction.SOUTH, Direction.NORTH));
        assertTrue(CrankPlacementRule.isAttachableFace("ae2:charger", Direction.NORTH, Direction.SOUTH, Direction.UP));
        assertFalse(CrankPlacementRule.isAttachableFace("ae2:inscriber", Direction.EAST, Direction.WEST, Direction.EAST));
        assertTrue(CrankPlacementRule.isAttachableFace("ae2:inscriber", Direction.EAST, Direction.WEST, Direction.SOUTH));
        assertTrue(CrankPlacementRule.isAttachableFace("ae2:growth_accelerator", Direction.UP, Direction.DOWN, Direction.UP));
        assertTrue(CrankPlacementRule.isAttachableFace("ae2:growth_accelerator", Direction.UP, Direction.DOWN, Direction.DOWN));
        assertFalse(CrankPlacementRule.isAttachableFace("ae2:growth_accelerator", Direction.UP, Direction.DOWN, Direction.NORTH));
    }

    @Test
    void 振动室燃料模式与空桶占位明确点名阻塞物() {
        Ae2Compat compat = MachineTestFakes.compatWith(Ae2MenuSlots.NONE, Ae2Patterns.NONE, MachineTestFakes.emptyGrid());
        Ae2MachineCache cache = new Ae2MachineCache();
        Ae2MachineReads reads = new Ae2MachineReads() {
            @Override public Optional<VibrationMenuView> openVibrationMenu() {
                return Optional.of(new VibrationMenuView(0, 0.0, 100.0, "minecraft:bucket", 1,
                        List.of("ae2:energy_card", "empty", "empty")));
            }
        };
        VibrationChamberOps ops = new VibrationChamberOps(compat, reads, cache);
        FuelUse fuelUse = ops.feeding(AT, MachineTestFakes.offlineServices()).orElseThrow().fuelUse(AT);
        assertEquals(FuelUse.Kind.FUEL, fuelUse.kind());
        assertTrue(fuelUse.note().contains("空桶"));

        Problem enriched = ops.enrichFuelFailure(AT, "minecraft:coal",
                Problem.of(Problem.Kind.REFUSED_BY_GAME, "槽位已满"));
        assertTrue(enriched.message().contains("minecraft:bucket"));
        assertTrue(enriched.message().contains("空桶"));
    }

    @Test
    void 物质聚合器未读标unknown_阈值提示不预判拦截且只选低值杂物() {
        // 未开窗缓存时诚实报 unknown。
        MachineState unknown = CondenserOps.buildState(Optional.empty());
        assertEquals(MachineState.Activity.UNKNOWN, unknown.activity());
        assertEquals("unknown", unknown.readings().get("mode"));

        // 容量门槛提示：1k 够物质球但不够奇点，64k 才够奇点。
        assertTrue(CondenserOps.capacityHint("matter_balls", "empty").contains("1k"));
        assertTrue(CondenserOps.capacityHint("matter_balls", "ae2:cell_component_1k").contains("足够"));
        assertTrue(CondenserOps.capacityHint("singularity", "ae2:cell_component_1k").contains("64k"));
        assertTrue(CondenserOps.capacityHint("singularity", "ae2:cell_component_64k").contains("足够"));

        // 低值杂物筛选：跳过钻石剑与铁锭，仅选中圆石投入黑洞槽。
        MenuContent.Reading reading = MachineTestFakes.readingOf(
                List.of(3, 4, 5),
                List.of(SlotSnapshot.of(new ItemStack(Items.DIAMOND_SWORD)),
                        SlotSnapshot.of(new ItemStack(Items.IRON_INGOT, 16)),
                        SlotSnapshot.of(new ItemStack(Items.COBBLESTONE, 64))),
                List.of(0, 1, 2),
                List.of(SlotSnapshot.empty(), SlotSnapshot.empty(), SlotSnapshot.empty()));
        assertEquals(5, CondenserOps.CondenserFullRun.findLowValueTrashSlot(reading));
    }

    @Test
    void ME箱子按相对顶面分流_陨石储罐十六桶直读_水晶催生器仅前后两面连网() {
        // ME 箱子朝向侧放时相对顶面可以是 EAST，而非固定 UP。
        Ae2MachineReads.MeChestView chest = new Ae2MachineReads.MeChestView(
                true, "ae2:item_storage_cell_4k", "not_empty", "fluix", Direction.EAST);
        MachineState chestState = MeChestOps.buildState(chest);
        assertEquals("east", chestState.readings().get("top_face"));
        assertEquals("ae2:item_storage_cell_4k", chestState.readings().get("cell_item"));
        assertTrue(chestState.note().contains("ae2:basic_cell_chest"));
        assertTrue(chestState.note().contains("ae2:me_chest"));
        List<Direction> swapFaces = FaceMenuOpening.facesExcept(Direction.EAST);
        assertEquals(5, swapFaces.size());
        assertFalse(swapFaces.contains(Direction.EAST));

        // 陨石储罐 16,000 mB 客户端直读。
        MachineState tankState = SkyStoneTankOps.buildTankState(
                new Ae2MachineReads.TankView("minecraft:water", 8000, 16000));
        assertEquals("minecraft:water", tankState.readings().get("fluid"));
        assertEquals(8000L, tankState.readings().get("fluid_amount"));
        assertEquals(16000L, tankState.readings().get("fluid_capacity"));
        assertEquals(0.5, tankState.progress());

        // 水晶催生器仅 FRONT 与 BACK 两面暴露 ME 连网/受电/曲柄接口。
        Ae2MachineReads.GrowthView growth = new Ae2MachineReads.GrowthView(true, Direction.NORTH, Direction.SOUTH);
        List<ExchangePoint> points = SkyStoneTankOps.GrowthAcceleratorOps.exchangePointsFor(AT, growth);
        assertEquals(2, points.size());
        assertEquals(Direction.NORTH, points.get(0).side());
        assertEquals(Direction.SOUTH, points.get(1).side());
    }

    @Test
    void 物质聚合器运行等模式同步不连发且核实输出槽清空才累加产出() {
        AtomicInteger configSends = new AtomicInteger();
        AtomicInteger syncDelay = new AtomicInteger();
        AtomicReference<String> currentMode = new AtomicReference<>("trash");
        AtomicInteger outputCount = new AtomicInteger(1);
        Ae2MenuSlots menuSlots = new Ae2MenuSlots() {
            @Override public boolean isAe2MenuOpen() { return true; }
            @Override public List<Integer> slotsOf(String semanticId) {
                return "MACHINE_OUTPUT".equals(semanticId) ? List.of(1) : List.of();
            }
            @Override public boolean sendConfigButton(String settingName, boolean backwards) {
                configSends.incrementAndGet();
                syncDelay.set(3);
                return true;
            }
            @Override public boolean sendSetFilter(int i, ItemStack st) { return true; }
            @Override public boolean sendNoArgAction(String a) { return true; }
            @Override public boolean sendIntAction(String a, int v) { return true; }
            @Override public boolean sendLongAction(String a, long v) { return true; }
            @Override public boolean sendBooleanAction(String a, boolean v) { return true; }
            @Override public boolean sendStringAction(String a, String v) { return true; }
            @Override public boolean sendRawJsonAction(String a, String j) { return true; }
            @Override public boolean openSubMenu(String m) { return true; }
            @Override public boolean returnToParentMenu() { return true; }
        };
        Ae2Compat compat = MachineTestFakes.compatWith(menuSlots, Ae2Patterns.NONE, MachineTestFakes.emptyGrid());
        Ae2MachineReads reads = new Ae2MachineReads() {
            @Override public Optional<CondenserMenuView> openCondenserMenu() {
                if (syncDelay.get() > 0 && syncDelay.decrementAndGet() == 0) {
                    currentMode.set("matter_balls");
                }
                return Optional.of(new CondenserMenuView(currentMode.get(), 256, 256,
                        "ae2:cell_component_1k", outputCount.get() > 0 ? "minecraft:clay_ball" : "", outputCount.get()));
            }
        };
        MachineTestFakes.ScriptedMenu menu = new MachineTestFakes.ScriptedMenu(
                () -> Optional.of(MachineTestFakes.readingOf(
                        List.of(3), List.of(SlotSnapshot.empty()),
                        List.of(1), List.of(outputCount.get() > 0
                                ? SlotSnapshot.of(new ItemStack(Items.CLAY_BALL, outputCount.get()))
                                : SlotSnapshot.empty()))),
                slot -> {
                    if (slot == 1) outputCount.set(0);
                });
        CondenserOps.CondenserFullRun run = new CondenserOps.CondenserFullRun(AT, "minecraft:clay_ball", 1,
                "matter_balls", compat, reads, new Ae2MachineCache(), MachineTestFakes.instantOpening(menu));

        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < 30; i++) {
            status = run.tick(MachineTestFakes.emptyTick());
            if (!(status instanceof ActionStatus.Running)) break;
        }
        assertInstanceOf(ActionStatus.Done.class, status);
        assertEquals(1, configSends.get(), "模式切换发一次包后应等同步，绝不连发");
        assertEquals(1, run.produced(), "仅在输出槽真实清空后累加产出");
        assertTrue(run.complete());
        assertTrue(menu.closed);
    }

    @Test
    void 充能器弹出_点名对上才取_收出后核对槽空与背包增量() {
        String crystal = "ae2:charged_certus_quartz_crystal";

        // 委托接线：充能器的取物交空手弹出动作；放料仍不给（手持放入由整段充能运行管）。
        MachineFeeding wiring = new ChargerDeviceOps(new Ae2MachineReads() {})
                .feeding(AT, MachineTestFakes.offlineServices()).orElseThrow();
        assertTrue(wiring.feed(AT, new FeedPlan.Entry(crystal, 1, false),
                Permissions.DEFAULT).isEmpty(), "充能器放料不接投料通道");
        assertInstanceOf(ChargerSlotTake.class,
                wiring.take(AT, crystal, 1, Permissions.DEFAULT).orElseThrow());

        // 点名对上：空手右键弹出并拾取 → 槽空读数 + 背包从 0 变 1 → 完成。
        AtomicInteger carried = new AtomicInteger(0);
        ScriptedCharger charged = new ScriptedCharger(crystal, true, carried);
        assertInstanceOf(ActionStatus.Done.class, drive(charged, carried, crystal), "点名对上且进了背包应完成");
        assertEquals(1, charged.takeCalls, "只收出一次");

        // 槽里是充能前的石英（不是点名的充能石英）：按机器里没有结束，不点充能器。
        ScriptedCharger wrongItem = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        Problem wrongProblem = assertInstanceOf(ActionStatus.Failed.class, drive(wrongItem, carried, crystal)).problem();
        assertEquals(Problem.Kind.NOT_FOUND, wrongProblem.kind());
        assertTrue(wrongProblem.message().contains("ae2:certus_quartz_crystal"), "失败要写明槽里实际是什么");
        assertEquals(0, wrongItem.takeCalls, "点名对不上绝不动槽");

        // 槽空：同样按机器里没有结束。
        ScriptedCharger empty = new ScriptedCharger("", false, null);
        ActionStatus emptyStatus = drive(empty, carried, crystal);
        assertEquals(Problem.Kind.NOT_FOUND, assertInstanceOf(ActionStatus.Failed.class, emptyStatus).problem().kind());
        assertEquals(0, empty.takeCalls);

        // 槽没清空，即使服务端尚未同步也不能再次点击。
        ScriptedCharger unwritable = new ScriptedCharger(crystal, false, null);
        Problem stuckProblem = assertInstanceOf(ActionStatus.Failed.class, drive(unwritable, carried, crystal)).problem();
        assertEquals(Problem.Kind.STUCK, stuckProblem.kind());
        assertEquals(1, unwritable.takeCalls);
        assertEquals(0, unwritable.pickups);

        // 背包已有一颗，另一名玩家捡走这次弹出的水晶，不能把旧货报成新收获。
        assertEquals(1, carried.get());
        ScriptedCharger stolen = new ScriptedCharger(crystal, true, null);
        stolen.takenByOther = true;
        Problem lost = assertInstanceOf(ActionStatus.Failed.class, drive(stolen, carried, crystal)).problem();
        assertTrue(lost.message().contains("别人捡走"));
        assertEquals(1, stolen.takeCalls);
        assertEquals(1, carried.get());

        // 弹出后拾取动作结束但背包没变：复核阶段拦下，按没能确认收场。
        ScriptedCharger phantom = new ScriptedCharger(crystal, true, null);
        Problem phantomProblem = assertInstanceOf(ActionStatus.Failed.class, drive(phantom, carried, crystal)).problem();
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, phantomProblem.kind());
        assertTrue(phantomProblem.message().contains("没能确认进背包"), "背包没增量绝不报完成");
    }

    @Test
    void 无外电时腾手完成就摇曲柄_冷却后可再摇() {
        ScriptedCharger charger = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        assertInstanceOf(ActionStatus.Running.class, crank(charger, 55));
        assertEquals(2, charger.turns, "主手已空时也会返回腾手动作，不能一直重新申请");
        assertEquals(2, charger.emptyCalls);
    }

    @Test
    void 背包满且腾不出手时保留原料并报告() {
        String quartz = "ae2:certus_quartz_crystal";
        ScriptedCharger full = new ScriptedCharger(quartz, false, null);
        full.noEmptySlot = true;
        Problem problem = assertInstanceOf(ActionStatus.Failed.class, crank(full, 55)).problem();
        assertEquals(Problem.Kind.INVENTORY_FULL, problem.kind());
        assertTrue(problem.message().contains("腾不出空手"));
        assertEquals(1, full.emptyCalls);
        assertEquals(0, full.attempts);
        assertEquals(0, full.takeCalls);
        assertEquals(quartz, full.slotItemId);
    }

    @Test
    void 切换空格要等确认_失败时原样报告且不点曲柄() {
        ScriptedCharger slow = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        slow.emptyDelay = 4;
        assertInstanceOf(ActionStatus.Running.class, crank(slow, 32));
        assertEquals(1, slow.turns);
        assertEquals(1, slow.emptyCalls);

        ScriptedCharger failed = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        failed.emptyFailure = Problem.of(Problem.Kind.STUCK, "空格选中未确认");
        assertEquals(failed.emptyFailure, assertInstanceOf(ActionStatus.Failed.class, crank(failed, 32)).problem());
        assertEquals(0, failed.attempts);
    }

    @Test
    void 腾手后恢复工作或曲柄已不可转时不再右键() {
        ScriptedCharger powered = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        powered.afterEmpty = () -> powered.working = true;
        assertInstanceOf(ActionStatus.Running.class, crank(powered, 55));
        assertEquals(1, powered.emptyCalls);
        assertEquals(0, powered.attempts);

        ScriptedCharger blocked = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        blocked.afterEmpty = () -> blocked.canTurn = false;
        assertInstanceOf(ActionStatus.Running.class, crank(blocked, 55));
        assertEquals(1, blocked.emptyCalls);
        assertEquals(0, blocked.attempts);
    }

    @Test
    void 连续两次右键没有转动就停手() {
        ScriptedCharger charger = new ScriptedCharger("ae2:certus_quartz_crystal", false, null);
        charger.refused = true;
        Problem problem = assertInstanceOf(ActionStatus.Failed.class, crank(charger, 80)).problem();
        assertEquals(Problem.Kind.REFUSED_BY_GAME, problem.kind());
        assertEquals(2, charger.attempts);
        assertEquals(0, charger.turns);
    }

    // 已放入石英，从等待供电开始逐刻推进，只有实际右键才改变曲柄的可视角度。
    private static ActionStatus crank(ScriptedCharger charger, int ticks) {
        String crystal = "ae2:charged_certus_quartz_crystal";
        PlayerServices services = servicesWithCarried(new AtomicInteger(), crystal, charger);
        ChargerFullRun run = new ChargerFullRun(AT, new RunRequest(crystal, 1, null, null, 0, 120),
                Permissions.DEFAULT, charger, services);
        ActionStatus status = ActionStatus.running();
        PlayerContext player = offlinePlayer();
        for (int i = 1; i <= ticks && status instanceof ActionStatus.Running; i++) {
            status = run.waitOrCrank(TickContext.of(i, player), charger::turn);
        }
        run.close();
        return status;
    }

    /** 把弹出动作整段推完：靠近替身一步完成，读槽、收出走脚本替身，"进背包"按外面那份计数的前后差复核。 */
    private static ActionStatus drive(ScriptedCharger reads, AtomicInteger carried, String itemId) {
        PlayerServices services = servicesWithCarried(carried, itemId, reads);
        ChargerSlotTake take = new ChargerSlotTake(AT, itemId, reads, services, Permissions.DEFAULT, reads::click);
        PlayerContext player = offlinePlayer();
        ActionStatus status = take.tick(TickContext.of(1L, player));
        for (int i = 0; i < 60 && status instanceof ActionStatus.Running; i++) {
            status = take.tick(TickContext.of(2L, player));
        }
        assertEquals(status instanceof ActionStatus.Done ? 1 : 0, take.taken());
        return status;
    }

    private static PlayerContext offlinePlayer() {
        return new PlayerContext() {
            @Override public PlayerInput input() { return null; }
            @Override public InteractionSender interactionSender() { return null; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return true; }
            @Override public boolean tryClaimInteraction() { return true; }
        };
    }

    /** 背包计数可变的玩家行为替身：靠近一步完成，收出复核按这份计数的前后差算"进没进背包"。 */
    private static PlayerServices servicesWithCarried(AtomicInteger carried, String itemId, ScriptedCharger reads) {
        Protection open = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> MachineTestFakes.doneAction("walk"),
                new Interactions(null), new MovesToMainhand() {
                    @Override public Optional<Action> moveToMainhand(String id) { return Optional.empty(); }
                    @Override public Optional<Action> emptyMainhand() {
                        reads.emptyCalls++;
                        if (reads.noEmptySlot) return Optional.empty();
                        return Optional.of(new Action() {
                            @Override public String describe() { return "腾手"; }
                            @Override public ActionStatus tick(TickContext tick) {
                                if (reads.emptyDelay > 0) {
                                    reads.emptyDelay--;
                                    return ActionStatus.running();
                                }
                                if (reads.emptyFailure != null) return ActionStatus.failed(reads.emptyFailure);
                                reads.emptied = true;
                                if (reads.afterEmpty != null) reads.afterEmpty.run();
                                return ActionStatus.done();
                            }
                        });
                    }
                }, new GearChanges() {
                    @Override public Optional<Action> wear(String id, GearSlotName slot) { return Optional.empty(); }
                    @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
                }, inner -> inner, (request, permissions) -> MachineTestFakes.doneAction("obtain"), open,
                id -> Set.of(), MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE,
                new BackpackView() {
                    @Override public List<BackpackStack> stacks() {
                        return carried.get() > 0
                                ? List.of(new BackpackStack(itemId, carried.get(), 64, false, false, false, false))
                                : List.of();
                    }
                    @Override public int usedSlots() { return carried.get() > 0 ? 1 : 0; }
                    @Override public int totalSlots() { return 36; }
                }, DigToolRule.HELD, new ClientGameRefusals(new OverlayMessages(), List::of, () -> 0L), null, reads);
    }

    /** 模拟一次空手交互后槽同步，再按正面附近的新掉落走过去拾取。 */
    private static final class ScriptedCharger implements Ae2MachineReads, PicksUpDrops {
        private String slotItemId;
        private final boolean eject;
        private final AtomicInteger backpack;
        private boolean emptied;
        private boolean takenByOther;
        int takeCalls;
        int pickups;
        int emptyCalls;
        boolean noEmptySlot;
        int emptyDelay;
        Problem emptyFailure;
        int turns;
        int attempts;
        boolean working;
        boolean canTurn = true;
        boolean refused;
        Runnable afterEmpty;

        @Override public Optional<CrankView> crankAt(Level level, BlockPos at) {
            return AT.above().equals(at) ? Optional.of(new CrankView(Direction.UP, AT, -20f * turns, canTurn))
                    : Optional.empty();
        }

        Action turn(BlockPos at, InteractionConfirmation check) {
            assertEquals(AT.above(), at);
            assertTrue(emptied);
            return new Action() {
                @Override public String describe() { return "摇曲柄"; }
                @Override public ActionStatus tick(TickContext tick) {
                    assertEquals(InteractionConfirmation.Outcome.PENDING, check.observe(tick.player()));
                    attempts++;
                    if (refused) {
                        assertTrue(check.expiryMeansNotApplied());
                        return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME, "曲柄未转"));
                    }
                    turns++;
                    assertEquals(InteractionConfirmation.Outcome.APPLIED, check.observe(tick.player()));
                    return ActionStatus.done();
                }
            };
        }

        ScriptedCharger(String slotItemId, boolean eject, AtomicInteger backpack) {
            this.slotItemId = slotItemId;
            this.eject = eject;
            this.backpack = backpack;
        }

        @Override public Optional<ChargerView> chargerAt(Level level, BlockPos at) {
            return Optional.of(new ChargerView(Direction.SOUTH, working, slotItemId,
                    slotItemId.isEmpty() ? 0 : 1, false, 0, 0));
        }

        Action click(InteractionConfirmation check) {
            assertTrue(emptied);
            assertTrue(check.requiresBlockAcknowledgement());
            return new Action() {
                @Override public String describe() { return "右键"; }
                @Override public ActionStatus tick(TickContext tick) {
                    takeCalls++;
                    assertEquals(InteractionConfirmation.Outcome.PENDING, check.observe(tick.player()));
                    if (eject) slotItemId = "";
                    return check.observeAcknowledged(tick.player()) == InteractionConfirmation.Outcome.APPLIED
                            ? ActionStatus.done() : ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "槽未清空"));
                }
            };
        }

        @Override public Set<Integer> nearby() { return Set.of(12); }
        @Override public Action pickUpNewSince(Set<Integer> before) { throw new AssertionError(); }

        @Override public Action pickUpNewSince(Set<Integer> before, Scope scope) {
            assertEquals(Set.of(12), before);
            assertEquals(AT.south(), scope.anchor());
            assertEquals("ae2:charged_certus_quartz_crystal", scope.itemId());
            assertEquals(1, scope.maxTargets());
            pickups++;
            if (takenByOther) {
                return new Action() {
                    @Override public String describe() { return "追捡水晶"; }
                    @Override public ActionStatus tick(TickContext tick) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "可能被别人捡走"));
                    }
                };
            }
            if (backpack != null) backpack.incrementAndGet();
            return MachineTestFakes.doneAction("拾取");
        }
    }
}
