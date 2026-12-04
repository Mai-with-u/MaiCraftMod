// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import org.maiwithu.maicraft.behavior.interaction.spi.DismantleTool;
import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.behavior.interaction.spi.ChainKeyHold;
import org.maiwithu.maicraft.game.player.PlayerContext;
import net.minecraft.world.phys.BlockHitResult;
import java.util.function.Predicate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.Installation;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkKind;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.ability.machine.spi.NetworkSummary;
import org.maiwithu.maicraft.ability.machine.spi.PartCell;
import org.maiwithu.maicraft.ability.quest.spi.QuestBookOperations;
import org.maiwithu.maicraft.ability.quest.spi.QuestBookStatus;
import org.maiwithu.maicraft.ability.quest.spi.QuestView;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 机器类型、网络读取器、任务书操作这三个槽：存建法、进世界才建，建出来包一层；
 * 模组停用或接口对不上时如实回答"用不了"，交出的动作推进到一半停用时按不支持收场。
 */
class CompatSlotsTest {

    // 测试里要用到原版物品（扳手替身认的工具）：先引导注册表，不靠别的测试类先跑过。
    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 这里的建法都不碰玩家行为：登记表只把它原样交给建法。 */
    private static final PlayerServices NO_SERVICES = null;
    private static final BlockPos AT = new BlockPos(1, 64, 1);

    /** 交什么由测试写在 contribute 里的联动入口。 */
    private abstract static class Contributing extends CompatModule {
        Contributing() {
            super("create", "机械动力");
        }
    }

    private static CompatRegistry load(CompatModule module) {
        return CompatRegistry.load(List.of(new SupportedMod<>("create", "机械动力",
                new VerifiedVersions("6.0.11", "6.1"), () -> module)), new FakeLoader().with("create", "6.0.11"));
    }

    // 让模组停用：经它的读写包装碰一下就对不上。
    private static void breakModule(CompatModule module) {
        assertThrows(ModApiMismatch.class, () -> module.call("读压机", () -> {
            throw new NoSuchMethodError("MechanicalPressBlockEntity.getRunningTicks");
        }));
    }

    @Test
    void 三个槽进世界才建_建出来包一层() {
        AtomicReference<PlayerServices> given = new AtomicReference<>();
        CompatRegistry registry = load(new Contributing() {
            @Override public void contribute(CompatRegistry registry) {
                registry.machineType(this, services -> new Press());
                registry.networkReader(this, services -> new Kinetic());
                registry.questBook(this, services -> {
                    given.set(services);
                    return new Book();
                });
            }
        });
        assertInstanceOf(CompatMachineType.class, registry.machineTypes(NO_SERVICES).getFirst());
        assertInstanceOf(CompatNetworkReader.class, registry.networkReaders(NO_SERVICES).getFirst());
        assertInstanceOf(CompatQuestBookOperations.class, registry.questBooks(NO_SERVICES).getFirst());
        assertEquals("kinetic", registry.networkReaders(NO_SERVICES).getFirst().kind().id());
        assertSame(NO_SERVICES, given.get(), "建法拿到的就是这次进世界的那一份玩家行为");
    }

    @Test
    void 交接到一半出错时新槽里交的也撤掉() {
        CompatRegistry registry = load(new Contributing() {
            @Override public void contribute(CompatRegistry registry) {
                registry.machineType(this, services -> new Press());
                registry.networkReader(this, services -> new Kinetic());
                throw new IllegalStateException("任务书读写实现建不起来");
            }
        });
        assertTrue(registry.modules().isEmpty());
        assertTrue(registry.machineTypes(NO_SERVICES).isEmpty());
        assertTrue(registry.networkReaders(NO_SERVICES).isEmpty());
    }

    @Test
    void 停用后机器类型不再认领方块_读状态如实说读不到_动作给不出() {
        Contributing module = new Contributing() {
            @Override public void contribute(CompatRegistry registry) {
                registry.machineType(this, services -> new Press());
            }
        };
        MachineType press = load(module).machineTypes(NO_SERVICES).getFirst();
        assertTrue(press.covers(null), "停用前照常认领");
        breakModule(module);
        assertFalse(press.covers(null));
        MachineState state = press.state(AT);
        assertEquals(MachineState.Activity.UNKNOWN, state.activity());
        assertTrue(state.note().contains("机械动力的联动已停用"), state.note());
        assertTrue(press.feeding().orElseThrow()
                .feed(AT, new FeedPlan.Entry("minecraft:iron_ingot", 1, false), Permissions.DEFAULT).isEmpty());
        assertEquals("create:mechanical_press", press.id(), "名字这类登记时就定下的照常回答");
    }

    @Test
    void 交出的动作推进到一半停用时按不支持收场() {
        Contributing module = new Contributing() {
            @Override public void contribute(CompatRegistry registry) {
                registry.machineType(this, services -> new Press());
            }
        };
        Action feeding = load(module).machineTypes(NO_SERVICES).getFirst().feeding().orElseThrow()
                .feed(AT, new FeedPlan.Entry("minecraft:iron_ingot", 1, false), Permissions.DEFAULT).orElseThrow();
        breakModule(module);
        ActionStatus status = feeding.tick(null);
        Problem problem = assertInstanceOf(ActionStatus.Failed.class, status).problem();
        assertEquals(Problem.Kind.UNSUPPORTED, problem.kind());
    }

    @Test
    void 停用后网络读不到_任务书说用不了_发送答没发出去() {
        Contributing module = new Contributing() {
            @Override public void contribute(CompatRegistry registry) {
                registry.networkReader(this, services -> new Kinetic());
                registry.questBook(this, services -> new Book());
            }
        };
        CompatRegistry registry = load(module);
        NetworkReader kinetic = registry.networkReaders(NO_SERVICES).getFirst();
        QuestBookOperations book = registry.questBooks(NO_SERVICES).getFirst();
        assertTrue(book.submit("0000000000000001", "0000000000000002"), "停用前照常发");
        breakModule(module);
        assertTrue(kinetic.membership(AT).isEmpty());
        NetworkSummary summary = kinetic.summary("net-1");
        assertFalse(summary.readable());
        assertTrue(summary.note().contains("机械动力的联动已停用"), summary.note());
        assertFalse(book.status().usable());
        assertTrue(book.quest("0000000000000001").isEmpty());
        assertFalse(book.submit("0000000000000001", "0000000000000002"));
    }

    @Test
    void 读写时碰到接口对不上就收住_不往外抛() {
        // 读写实现经联动入口碰模组时对不上：包装那一层收住，汇总如实说读不到并带上在做什么。
        final class Fragile extends Contributing {
            @Override public void contribute(CompatRegistry registry) {
                registry.networkReader(this, services -> new Kinetic() {
                    @Override public NetworkSummary summary(String networkId) {
                        return Fragile.this.call("读应力网络", () -> {
                            throw new NoClassDefFoundError("KineticNetwork");
                        });
                    }
                });
            }
        }
        NetworkSummary summary = load(new Fragile()).networkReaders(NO_SERVICES).getFirst().summary("net-1");
        assertFalse(summary.readable());
        assertTrue(summary.note().contains("读应力网络"), summary.note());
    }

    @Test
    void 拆方块的两个槽进世界才建_停用后开不出连锁也不认领方块() {
        Contributing module = new Contributing() {
            @Override public void contribute(CompatRegistry registry) {
                registry.breakAccelerator(this, services -> new Chain());
                registry.dismantleTool(this, services -> new Wrench());
            }
        };
        CompatRegistry registry = load(module);
        BreakAccelerator chain = registry.breakAccelerators(NO_SERVICES).getFirst();
        DismantleTool wrench = registry.dismantleTools(NO_SERVICES).getFirst();
        assertInstanceOf(CompatBreakAccelerator.class, chain);
        assertInstanceOf(CompatDismantleTool.class, wrench);
        ChainKeyHold hold = chain.hold(BreakAccelerator.ChainShape.CONNECTED, pos -> true).orElseThrow();
        assertInstanceOf(ChainKeyHold.Readiness.Chain.class, hold.ready(null, null), "停用前照常给批");
        assertEquals(Items.STICK, wrench.toolFor(null).orElseThrow());
        breakModule(module);
        assertTrue(chain.hold(BreakAccelerator.ChainShape.CONNECTED, pos -> true).isEmpty(), "停用后开不出连锁，逐格挖");
        assertInstanceOf(ChainKeyHold.Readiness.Single.class, hold.ready(null, null), "挖到一半停用：只挖这一格");
        assertFalse(hold.keep(null), "停用后键算丢了，调用方停手");
        assertTrue(hold.release(null), "停用后松键答已松开，不卡住下一次挖");
        assertTrue(wrench.toolFor(null).isEmpty(), "停用后不再认领方块");
        assertTrue(wrench.dismantle(AT).isEmpty());
    }

    /** 连锁挖替身：触发格连着它东边一格一起挖，按着就一直按着。 */
    private static class Chain implements BreakAccelerator {
        @Override public Optional<ChainKeyHold> hold(ChainShape shape, Predicate<BlockPos> mayBreak) {
            return Optional.of(new ChainKeyHold() {
                @Override public Readiness ready(PlayerContext context, BlockHitResult hit) {
                    return new Readiness.Chain(List.of(AT, AT.east()));
                }
                @Override public boolean keep(PlayerContext context) { return true; }
                @Override public boolean release(PlayerContext context) { return true; }
            });
        }
    }

    /** 扳手替身：什么都认领，拆给一个一刻就做完的动作。 */
    private static class Wrench implements DismantleTool {
        @Override public Optional<Item> toolFor(BlockState state) { return Optional.of(Items.STICK); }
        @Override public Optional<Action> dismantle(BlockPos cell) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                @Override public String describe() { return "扳手拆"; }
            });
        }
    }

    /** 压机替身：什么都认领，投料给一个一刻就做完的动作。 */
    private static class Press implements MachineType, MachineFeeding {
        @Override public Optional<MachineFeeding> feeding() { return Optional.of(this); }
        @Override public String id() { return "create:mechanical_press"; }
        @Override public String name() { return "动力压机"; }
        @Override public String modId() { return "create"; }
        @Override public boolean covers(BlockState state) { return true; }
        @Override public MachineRole role() { return MachineRole.PROCESSING; }
        @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) { return List.of(); }
        @Override public MachineState state(BlockPos at) {
            return new MachineState(MachineState.Activity.RUNNING, 64.0, null, List.of(), Map.of(), "");
        }
        @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() { return "投料"; }
            });
        }
        @Override public List<MachineState.Shown> output(BlockPos at) { return List.of(); }
        @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
            return Optional.empty();
        }
    }

    /** 应力网络读取器替身：每格都在 net-1 里。 */
    private static class Kinetic implements NetworkReader {
        @Override public NetworkKind kind() { return new NetworkKind("kinetic", "应力网络"); }
        @Override public Optional<String> membership(BlockPos at) { return Optional.of("net-1"); }
        @Override public NetworkSummary summary(String networkId) {
            return new NetworkSummary(networkId, true, Map.of("capacity", 2048L), "");
        }
    }

    /** 任务书替身：能用，发什么都算发出去了。 */
    private static class Book implements QuestBookOperations {
        @Override public QuestBookStatus status() { return QuestBookStatus.ready(); }
        @Override public Optional<QuestView> quest(String questId) { return Optional.empty(); }
        @Override public boolean submit(String questId, String requirementId) { return true; }
        @Override public boolean confirm(String questId, String requirementId) { return true; }
        @Override public boolean claim(String questId, String rewardId, String choice) { return true; }
    }
}
