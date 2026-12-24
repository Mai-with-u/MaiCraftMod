// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.ReceivedInteractions;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 看别的玩家对机器与机关的操作：服务端推来的"谁用了一下哪一格"在这里按人与方块合并成一条，
 * 发事件 player_block_use。服务端已经筛过范围与方块（16 格内、有方块实体的或发红石信号的、
 * 门这类环境动作不推），这里只管合并、刷屏上限与把事实说成一句话。
 *
 * <p>同一名玩家对着同一格方块的再次使用，2 秒内的并成一条攒次数（连按按钮、反复开关箱子都算），
 * 2 秒没有新的就发出；同一名玩家一分钟最多发 12 条，再多的合成一条写总数，与肢体动作事件同一条口径。
 * 合并的时长按角色所在世界的刻算，不与服务端刻号混用。只在客户端线程读写。
 */
public final class OthersBlockUseWatch {

    /** 同一名玩家对着同一格方块的再次使用隔这么久（刻）以内算连着点：2 秒。 */
    static final int MERGE_TICKS = 40;
    /** 最近一次使用后这么久（刻）没有新的，这一条就发出去：2 秒。 */
    static final int QUIET_TICKS = 40;
    /** 同一名玩家一分钟最多发几条，再多的合成一条。 */
    static final int FLOOD_PER_MINUTE = 12;
    static final int MINUTE_TICKS = 1200;

    private final TaskEventSink events;
    private final Function<Integer, Optional<String>> seenIdOf;
    /** 服务端推来的别人操作方块的通知；进世界建好链路才接上，晚到的供给者。 */
    private final Supplier<ReceivedInteractions> received;
    /** 通知读到第几条：换世界、断线后跳过攒下的旧通知，只看新来的。 */
    private long read = Long.MAX_VALUE;
    /** 还没发出的合并条，按"谁 + 哪格方块"各记各的。 */
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    /** 每名玩家这一分钟发了几条、从哪一刻算起；刷屏溢出的攒总数。 */
    private final Map<UUID, Minute> minutes = new HashMap<>();

    /** 一条还没发出的合并条：第一个用的人与那格方块的现场、连着几下、最近一次用的东西与时刻。 */
    private static final class Pending {
        final ReceivedInteractions.OthersBlockUse first;
        String heldName;
        int count;
        long lastTick;

        Pending(ReceivedInteractions.OthersBlockUse first, long now) {
            this.first = first;
            this.heldName = first.heldName();
            this.count = 1;
            this.lastTick = now;
        }
    }

    /** 一名玩家这一分钟的发送记录：从哪一刻算起、发了几条、溢出后攒下的次数；名字留着给溢出的合并条用。 */
    private static final class Minute {
        final String name;
        long start;
        int published;
        int overflow;

        Minute(String name) {
            this.name = name;
        }
    }

    /**
     * @param seenIdOf 游戏实体编号 → 这会儿的观察编号（看得见才有）
     * @param received 服务端推来的通知队列；链路未接上时给 null，那一刻没有通知
     */
    public OthersBlockUseWatch(TaskEventSink events, Function<Integer, Optional<String>> seenIdOf,
                               Supplier<ReceivedInteractions> received) {
        this.events = Objects.requireNonNull(events, "events");
        this.seenIdOf = Objects.requireNonNull(seenIdOf, "seenIdOf");
        this.received = Objects.requireNonNull(received, "received");
    }

    /** 换世界、断线：没发出的合并条丢掉，重进世界后只看新通知，不把断线前攒下的旧账一次倒出来。 */
    public void forget() {
        pending.clear();
        minutes.clear();
        read = Long.MAX_VALUE;
    }

    /** 每刻：增量收下新通知、并条，到点的发出。 */
    public void tick(PlayerContext context) {
        if (context == null || context.player() == null || context.gameLevel() == null) return;
        ReceivedInteractions inbox = received.get();
        if (inbox == null) return;
        long now = context.gameLevel().getGameTime();
        if (read > inbox.total()) read = inbox.total();
        List<ReceivedInteractions.OthersBlockUse> recent = inbox.recent();
        long firstAvailable = inbox.total() - recent.size();
        for (int i = (int) Math.max(0, read - firstAvailable); i < recent.size(); i++) {
            admit(context, recent.get(i), now);
        }
        read = inbox.total();
        flushDue(context, now);
    }

    // 一条新通知：同一名玩家对着同一格方块、上一次之后 2 秒内的并进这一条；隔太久的先把上一条发出去再另起，不把上一条悄悄丢掉。
    private void admit(PlayerContext context, ReceivedInteractions.OthersBlockUse use, long now) {
        Pending waiting = pending.get(key(use));
        if (waiting != null && merges(waiting.lastTick, now)) {
            waiting.count++;
            waiting.heldName = use.heldName();
            waiting.lastTick = now;
            return;
        }
        if (waiting != null) publish(context, waiting, now);
        pending.put(key(use), new Pending(use, now));
    }

    /** 同一名玩家对着同一格方块的再次使用算不算连着点：上一次之后 2 秒内的算。纯函数。 */
    static boolean merges(long lastTick, long now) {
        return now - lastTick <= MERGE_TICKS;
    }

    /** 一条合并条该不该发了：最近一次使用之后 2 秒没有新的。纯函数。 */
    static boolean due(long lastTick, long now) {
        return now - lastTick >= QUIET_TICKS;
    }

    private static String key(ReceivedInteractions.OthersBlockUse use) {
        return use.playerUuid() + "|" + use.blockId() + "|" + use.x() + "," + use.y() + "," + use.z();
    }

    // 到点的合并条发出去：最近一次使用之后 2 秒没有新的就发；上一分钟满了先收尾（溢出的合成一条），再发这一分钟里的。
    private void flushDue(PlayerContext context, long now) {
        Iterator<Map.Entry<UUID, Minute>> swept = minutes.entrySet().iterator();
        while (swept.hasNext()) {
            Map.Entry<UUID, Minute> entry = swept.next();
            Minute minute = entry.getValue();
            if (now - minute.start < MINUTE_TICKS) continue;
            // 满一分钟就重开：溢出的合并成一条说完，下一分钟再从零数；人走了也要说，不能把攒下的次数永远压着。
            if (minute.overflow > 0) {
                events.publish(TaskEvent.Kind.PLAYER_BLOCK_USE,
                        "玩家 " + minute.name + " 这一分钟又对机器操作了 " + minute.overflow + " 次",
                        new PlayerBlockUse(minute.name, entry.getKey().toString(), seenId(context, entry.getKey())
                                .orElse(null), null, null, minute.overflow, null));
            }
            swept.remove();
        }
        List<String> done = new ArrayList<>();
        for (Map.Entry<String, Pending> entry : pending.entrySet()) {
            Pending waiting = entry.getValue();
            if (!due(waiting.lastTick, now)) continue;
            done.add(entry.getKey());
            publish(context, waiting, now);
        }
        done.forEach(pending::remove);
    }

    private void publish(PlayerContext context, Pending waiting, long now) {
        UUID who = waiting.first.playerUuid();
        Minute minute = minutes.computeIfAbsent(who, ignored -> new Minute(waiting.first.playerName()));
        if (minute.published >= FLOOD_PER_MINUTE) {
            minute.overflow += waiting.count;
            return;
        }
        minute.published++;
        events.publish(TaskEvent.Kind.PLAYER_BLOCK_USE,
                sentence(called(context, waiting.first.playerName(), who), waiting.heldName,
                        blockName(context, waiting.first), bearing(context, waiting.first), waiting.count),
                new PlayerBlockUse(waiting.first.playerName(), who.toString(), seenId(context, who).orElse(null),
                        waiting.first.blockId(), position(waiting.first), waiting.count, waiting.heldName));
    }

    /** 玩家的称呼：玩家名，角色看得见他时带观察编号。 */
    private String called(PlayerContext context, String playerName, UUID who) {
        return "玩家 " + playerName + seenId(context, who).map(id -> "（" + id + "）").orElse("");
    }

    private Optional<String> seenId(PlayerContext context, UUID who) {
        Player other = context.gameLevel().getPlayerByUUID(who);
        return other == null ? Optional.empty() : seenIdOf.apply(other.getId());
    }

    /** 那格方块的叫法：就在角色 16 格内、区块已加载，按现场的样子说；现场对不上（刚换了方块）按注册 ID 说。 */
    static String blockName(PlayerContext context, ReceivedInteractions.OthersBlockUse use) {
        BlockPos pos = new BlockPos(use.x(), use.y(), use.z());
        Level level = context.gameLevel();
        if (!level.isLoaded(pos)) return use.blockId();
        BlockState state = level.getBlockState(pos);
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(use.blockId())
                ? state.getBlock().getName().getString() : use.blockId();
    }

    /** 那格方块在角色的哪个方位几格。 */
    private static String bearing(PlayerContext context, ReceivedInteractions.OthersBlockUse use) {
        Player me = context.player();
        DirectionWords.Bearing bearing = DirectionWords.Bearing.byBlock(me.getX(), me.getY(), me.getZ(), me.getYRot(),
                use.x(), use.y(), use.z());
        return "你" + bearing.direction() + " " + bearing.distance() + " 格";
    }

    private static WorldPosition position(ReceivedInteractions.OthersBlockUse use) {
        return new WorldPosition(use.x(), use.y(), use.z(), use.dimension());
    }

    /** 一条操作事件的话：谁、拿着什么、对哪个方块、在你哪个方位几格、连着几下。 */
    static String sentence(String called, String heldName, String blockName, String bearing, int count) {
        String with = heldName == null || heldName.isEmpty() ? "" : "拿着" + heldName + "，";
        String times = count <= 1 ? "" : "，连着 " + count + " 下";
        return called + with + "使用了" + blockName + "（" + bearing + "）" + times;
    }
}
