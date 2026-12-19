// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.inventory.AbstractContainerMenu;

import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.compat.ae2.Ae2TerminalMenu;
import org.maiwithu.maicraft.compat.ae2.Ae2Terminals;
import org.maiwithu.maicraft.compat.ae2.NoGrid;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.ability.machine.spi.NetworkSummary;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.task.Action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ME 网络读取器的读数节奏：问出去没收回时读数算在路上、收回的读数如实给，
 * 一答没答上（请求退场）在限额内马上重问，不让调用方读到滞后的旧值还不自知。
 */
class MeNetworkReaderTest {

    private static final BlockPos DRIVE = new BlockPos(58, 65, -48);
    private static final String NETWORK_ID = "me@58,65,-48";

    @Test
    void 首次读数在问话收回前如实说正在问_收回后给新值() {
        ScriptedServerReads reads = new ScriptedServerReads();
        MeNetworkReader reader = new MeNetworkReader(compat(), services(reads));
        reader.seen(NETWORK_ID, DRIVE);

        // 首读：问话刚交出去，服务端还没答，如实说在路上。
        NetworkSummary asking = reader.summary(NETWORK_ID);
        assertFalse(asking.readable());
        assertTrue(asking.note().contains("正在向服务端要"));
        assertTrue(reader.summaryPending(NETWORK_ID));
        assertEquals(1, reads.asked.size());

        // 回答到了：再读就是服务端刚答的数。
        reads.replies.put(reads.asked.getFirst(), answered(reads.asked.getFirst(), 67, 2));
        assertFalse(reader.summaryPending(NETWORK_ID));
        NetworkSummary fresh = reader.summary(NETWORK_ID);
        assertTrue(fresh.readable());
        assertEquals(67.0, fresh.readings().get("stored_amount"));
        assertEquals(2.0, fresh.readings().get("stored_types"));
    }

    @Test
    void 新鲜期内复用回答不重问() {
        ScriptedServerReads reads = new ScriptedServerReads();
        MeNetworkReader reader = new MeNetworkReader(compat(), services(reads));
        reader.seen(NETWORK_ID, DRIVE);

        reader.summary(NETWORK_ID);
        reads.replies.put(reads.asked.getFirst(), answered(reads.asked.getFirst(), 67, 2));
        reader.summary(NETWORK_ID);

        // 保质期内再读直接复用这一答，不再向服务端问第二遍。
        int before = reads.asked.size();
        NetworkSummary served = reader.summary(NETWORK_ID);
        assertEquals(before, reads.asked.size());
        assertTrue(served.note().isEmpty());
    }

    @Test
    void 一答没答上时马上重问_重问答上了给新值() {
        ScriptedServerReads reads = new ScriptedServerReads();
        MeNetworkReader reader = new MeNetworkReader(compat(), services(reads));
        reader.seen(NETWORK_ID, DRIVE);

        // 第一问被会话轮换退场：等回答的检查会先收到失败，随即自动重问。
        reader.summary(NETWORK_ID);
        reads.replies.put(reads.asked.getFirst(), expired(reads.asked.getFirst()));
        assertTrue(reader.summaryPending(NETWORK_ID));
        assertEquals(2, reads.asked.size());

        // 重问答上了：读数就是新值，不再卡在"读不到"。
        reads.replies.put(reads.asked.getLast(), answered(reads.asked.getLast(), 104, 3));
        assertFalse(reader.summaryPending(NETWORK_ID));
        NetworkSummary fresh = reader.summary(NETWORK_ID);
        assertTrue(fresh.readable());
        assertEquals(104.0, fresh.readings().get("stored_amount"));
        assertFalse(fresh.note().contains("正在重问"));
    }

    @Test
    void 这一问还在路上时上一答要标明数据时刻_不当成当拍实况() {
        long[] clock = {1_000_000};
        ScriptedServerReads reads = new ScriptedServerReads();
        MeNetworkReader reader = new MeNetworkReader(compat(), services(reads), () -> clock[0]);
        reader.seen(NETWORK_ID, DRIVE);

        // 上一问答上了：104。
        reader.summary(NETWORK_ID);
        reads.replies.put(reads.asked.getFirst(), answered(reads.asked.getFirst(), 104, 3));
        assertFalse(reader.summaryPending(NETWORK_ID));

        // 过了保质期再读：重新问出去，这一问还没收回（服务端回答要过真实时间才到）。
        clock[0] += 6_000;
        reader.summary(NETWORK_ID);
        assertTrue(reader.summaryPending(NETWORK_ID));
        assertEquals(2, reads.asked.size());

        // 收场时按已经看到的现整理，会再读一遍 summary：手里的 104 是上一答，
        // 要写明数据时刻、说明这一次的读数还在路上，不能冒充当拍实况；也不重复问出去。
        NetworkSummary stale = reader.summary(NETWORK_ID);
        assertTrue(stale.readable());
        assertEquals(104.0, stale.readings().get("stored_amount"));
        assertTrue(stale.note().contains("秒前收到的读数"), stale.note());
        assertTrue(stale.note().contains("还在路上"), stale.note());
        assertEquals(2, reads.asked.size());
    }

    @Test
    void 服务端附带化学品存量时在网络汇总中保留种类数与可读摘要() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        reply.addProperty("stored_types", 5);
        reply.addProperty("stored_amount", 90000L);
        reply.addProperty("chemical_types", 3);
        JsonArray chems = new JsonArray();
        JsonObject h2 = new JsonObject();
        h2.addProperty("id", "mekanism:hydrogen");
        h2.addProperty("amount", 64000L);
        chems.add(h2);
        JsonObject o2 = new JsonObject();
        o2.addProperty("id", "mekanism:oxygen");
        o2.addProperty("amount", 16000L);
        chems.add(o2);
        reply.add("stored_chemicals", chems);

        NetworkSummary summary = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertTrue(summary.readable());
        assertEquals(3.0, summary.readings().get("chemical_types"));
        assertEquals("mekanism:hydrogen 64000 mB, mekanism:oxygen 16000 mB 等共 3 种",
                summary.readings().get("stored_chemicals"));
    }

    @Test
    void 服务端没带或带空的合成CPU与样板容器数组时不写这两个读数键() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        // 服务端根本没带扩展字段。
        NetworkSummary absent = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertFalse(absent.readings().containsKey("machines"));
        assertFalse(absent.readings().containsKey("cpus"));
        assertFalse(absent.readings().containsKey("pattern_containers"));

        // 带了但是空数组：同样不写键。
        reply.add("machines", new JsonArray());
        reply.add("cpus", new JsonArray());
        reply.add("pattern_containers", new JsonArray());
        NetworkSummary empty = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertFalse(empty.readings().containsKey("machines"));
        assertFalse(empty.readings().containsKey("cpus"));
        assertFalse(empty.readings().containsKey("pattern_containers"));
    }

    @Test
    void 设备分组清单折成台数与耗电发电摘要() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonArray machines = new JsonArray();
        machines.add(machine("ae2:energy_acceptor", "能量接收器", 4, 16.0, 0.0, false));
        machines.add(machine("appmek:quantum_collector", "量子收集器", 1, 0.0, 512.0, true));
        reply.add("machines", machines);

        NetworkSummary summary = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertEquals("能量接收器 ×4，空载 16.0 AE/t，发电 0.0 AE/t, "
                        + "量子收集器 ×1，空载 0.0 AE/t，发电 512.0 AE/t，缺频道离线",
                summary.readings().get("machines"));
    }

    @Test
    void 单台空闲合成CPU折成一行可读状态() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        reply.add("cpus", cpus(cpu(0, "", 3072L, 0, "any", false, false, false, "", 0, 0)));

        NetworkSummary summary = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertEquals("CPU#0（存储 3072B，协同处理器 0，any 模式，空闲）",
                summary.readings().get("cpus"));
    }

    @Test
    void 多台合成CPU混合忙闲时逐台折行_忙的带产物进度与暂停存储满标记() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonArray cpus = new JsonArray();
        cpus.add(cpu(0, "主控", 3072L, 0, "any", false, false, false, "", 0, 0));
        cpus.add(cpu(1, "", 1024L, 2, "player_only", true, true, false, "ae2:logic_processor ×3", 3, 4));
        cpus.add(cpu(2, "", 512L, 0, "machine_only", true, false, true, "ae2:printed_silicon ×1", 1, 1));
        reply.add("cpus", cpus);

        NetworkSummary summary = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertEquals("CPU#0（主控，存储 3072B，协同处理器 0，any 模式，空闲）, "
                        + "CPU#1（存储 1024B，协同处理器 2，player_only 模式，作业中：产物 ae2:logic_processor ×3/4，已暂停）, "
                        + "CPU#2（存储 512B，协同处理器 0，machine_only 模式，作业中：产物 ae2:printed_silicon ×1/1，存储满退不回）",
                summary.readings().get("cpus"));
    }

    @Test
    void 样板容器分组折成组名槽位占用与主产出清单() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonArray groups = new JsonArray();
        groups.add(patternGroup("冲压机样板", 16, 5, List.of("ae2:logic_processor", "ae2:calculation_processor")));
        groups.add(patternGroup("空组", 4, 0, List.of()));
        reply.add("pattern_containers", groups);

        NetworkSummary summary = MeNetworkReader.MeSummaries.of(NETWORK_ID, reply, Map.of());
        assertEquals("冲压机样板：5/16；主产出 ae2:logic_processor、ae2:calculation_processor, 空组：0/4",
                summary.readings().get("pattern_containers"));
    }

    /** 构一台合成 CPU 的服务端回答。 */
    private static JsonObject cpu(int serial, String name, long storage, int coProcessors, String mode,
            boolean busy, boolean suspended, boolean cantStore, String currentJob, long progress, long totalItems) {
        JsonObject cpu = new JsonObject();
        cpu.addProperty("serial", serial);
        cpu.addProperty("name", name);
        cpu.addProperty("storage", storage);
        cpu.addProperty("co_processors", coProcessors);
        cpu.addProperty("mode", mode);
        cpu.addProperty("busy", busy);
        cpu.addProperty("suspended", suspended);
        cpu.addProperty("cant_store", cantStore);
        cpu.addProperty("current_job", currentJob);
        cpu.addProperty("progress", progress);
        cpu.addProperty("total_items", totalItems);
        return cpu;
    }

    /** 构一组样板容器的服务端回答。 */
    private static JsonObject patternGroup(String name, int totalSlots, int usedSlots, List<String> outputs) {
        JsonObject group = new JsonObject();
        group.addProperty("name", name);
        group.addProperty("total_slots", totalSlots);
        group.addProperty("used_slots", usedSlots);
        JsonArray out = new JsonArray();
        outputs.forEach(out::add);
        group.add("outputs", out);
        return group;
    }

    /** 构一组按设备分组的耗电与发电清单条目。 */
    private static JsonObject machine(String itemId, String displayName, int count, double idlePower,
            double generationCapacity, boolean missingChannel) {
        JsonObject machine = new JsonObject();
        machine.addProperty("item", itemId);
        machine.addProperty("name", displayName);
        machine.addProperty("count", count);
        machine.addProperty("idle_power", idlePower);
        machine.addProperty("generation_capacity", generationCapacity);
        machine.addProperty("missing_channel", missingChannel);
        return machine;
    }

    /** 把若干台 CPU 装进服务端回答用的数组。 */
    private static JsonArray cpus(JsonObject... entries) {
        JsonArray array = new JsonArray();
        for (JsonObject entry : entries) array.add(entry);
        return array;
    }

    /** 记下问出去的请求、按编号给回答的替身：回答没登记的当"还在等"。 */
    private static final class ScriptedServerReads implements ServerReads {
        final List<UUID> asked = new ArrayList<>();
        final Map<UUID, ClientRequest.Snapshot> replies = new LinkedHashMap<>();

        @Override public boolean available(String operationId) {
            return true;
        }

        @Override public Optional<UUID> ask(String operationId, JsonObject body) {
            UUID id = UUID.randomUUID();
            asked.add(id);
            return Optional.of(id);
        }

        @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
            ClientRequest.Snapshot reply = replies.get(request);
            // 没登记回答的一次按"还在等"回：约定里给空是"请求已经退场"。
            return Optional.ofNullable(reply != null ? reply : waiting(request));
        }

        /** 还在等的一次。 */
        private static ClientRequest.Snapshot waiting(UUID id) {
            return new ClientRequest.Snapshot(id, Ae2Compat.NETWORK_OPERATION, 1, false,
                    ClientRequest.Status.PENDING, ClientRequest.Effect.NOT_APPLIED, false, "", "", -1,
                    new JsonObject());
        }
    }

    /** 不在世界里的玩家行为：角色为空，读数链路用得上的只有问话那一头。 */
    private static PlayerServices services(ScriptedServerReads reads) {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), new NoGear(), inner -> inner, (request, permissions) -> null, nobodyOwns,
                itemId -> Set.of(), MenuLayouts.VANILLA, new BlockScanService(), reads, emptyBackpack(), DigToolRule.HELD);
    }

    /** 空的联动读写实现：读数链路碰不到终端界面。 */
    private static Ae2Compat compat() {
        return new Ae2Compat(new Ae2Terminals() {
            @Override public List<Ae2Terminals.Terminal> near(Level level, BlockPos center, int radius) {
                return List.of();
            }

            @Override public boolean stillThere(Level level, BlockPos block, Direction side) {
                return false;
            }
        }, new Ae2TerminalMenu() {
            @Override public boolean belongsTo(AbstractContainerMenu menu, Level level, BlockPos block,
                    Direction side) {
                return false;
            }

            @Override public Optional<Boolean> linked(AbstractContainerMenu menu) {
                return Optional.empty();
            }

            @Override public Optional<List<StockEntry>> stock(AbstractContainerMenu menu) {
                return Optional.empty();
            }

            @Override public void takeStack(AbstractContainerMenu menu, long serial) {}

            @Override public void takeOne(AbstractContainerMenu menu, long serial) {}

            @Override public void putBack(AbstractContainerMenu menu) {}
        }, new NoGrid());
    }

    private static BackpackView emptyBackpack() {
        return new BackpackView() {
            @Override public List<BackpackStack> stacks() { return List.of(); }
            @Override public int usedSlots() { return 0; }
            @Override public int totalSlots() { return 36; }
        };
    }

    private static final class NoGear implements GearChanges {
        @Override public Optional<Action> wear(String itemId, GearSlotName slot) {
            return Optional.empty();
        }

        @Override public Optional<Action> takeOff(GearSlotName slot) {
            return Optional.empty();
        }
    }

    /** 答上的一次：服务端抄回网络汇总。 */
    private static ClientRequest.Snapshot answered(UUID id, long storedAmount, int storedTypes) {
        JsonObject result = new JsonObject();
        result.addProperty("found", true);
        result.addProperty("stored_amount", storedAmount);
        result.addProperty("stored_types", storedTypes);
        return new ClientRequest.Snapshot(id, Ae2Compat.NETWORK_OPERATION, 1, false,
                ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.NOT_APPLIED, false, "", "", -1, result);
    }

    /** 没答上的一次：只读请求被会话轮换退场。 */
    private static ClientRequest.Snapshot expired(UUID id) {
        return new ClientRequest.Snapshot(id, Ae2Compat.NETWORK_OPERATION, 1, false,
                ClientRequest.Status.FAILED, ClientRequest.Effect.NOT_APPLIED, true, "session_expired", "会话已经轮换",
                -1, new JsonObject());
    }
}
