// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.drops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 扔出回执的物品名对照行：正文一字不动，末尾追加“物品名对照：注册ID=当前语言显示名”；
 * 名称接口查不到名字时不追加，未确认（件数为 0）照旧不发事件。
 */
class ItemsTossedNoticeTest {

    /** 替身：把发出来的任务事件消息按顺序收下。 */
    private static final class CapturingSink implements TaskEventSink {
        final List<String> messages = new ArrayList<>();

        @Override public void publish(TaskEvent.Kind kind, String message) {
            messages.add(message);
        }
    }

    /** 替身：一张固定的注册 ID → 当前语言显示名表。 */
    private static ReadsLocalizedNames namesOf(String... pairs) {
        Map<String, String> labels = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            labels.put(pairs[i], pairs[i + 1]);
        }
        return new ReadsLocalizedNames() {
            @Override public Optional<String> labelOf(IdKind kind, String id) {
                return kind == IdKind.ITEM ? Optional.ofNullable(labels.get(id)) : Optional.empty();
            }

            @Override public List<ReadsLocalizedNames.NamedId> entries(IdKind kind) {
                return List.of();
            }
        };
    }

    @Test
    void 回执末尾追加modded物品的对照行() {
        CapturingSink sink = new CapturingSink();
        ItemsTossedNotice notice = new ItemsTossedNotice(sink,
                namesOf("ae2:silicon", "硅"));
        notice.tossed("ABC", "uuid-1", WorldPosition.here(1, 64, 2), "ae2:silicon", 3);
        assertEquals(1, sink.messages.size());
        assertEquals("朝 ABC 扔出了 3 个 ae2:silicon\n物品名对照：ae2:silicon=硅", sink.messages.get(0));
    }

    @Test
    void 原版物品与含空格的显示名同形态追加() {
        CapturingSink sink = new CapturingSink();
        ItemsTossedNotice notice = new ItemsTossedNotice(sink,
                namesOf("minecraft:coal", "煤", "somemod:odd_item", "Odd Item Mk. II"));
        notice.tossed("ABC", "uuid-1", WorldPosition.here(1, 64, 2), "minecraft:coal", 1);
        assertEquals("朝 ABC 扔出了 1 个 minecraft:coal\n物品名对照：minecraft:coal=煤", sink.messages.get(0));
        notice.tossed("ABC", "uuid-1", WorldPosition.here(1, 64, 2), "somemod:odd_item", 2);
        assertEquals("朝 ABC 扔出了 2 个 somemod:odd_item\n物品名对照：somemod:odd_item=Odd Item Mk. II",
                sink.messages.get(1));
    }

    @Test
    void 查不到当前语言名字的回执保持原样() {
        CapturingSink sink = new CapturingSink();
        ItemsTossedNotice notice = new ItemsTossedNotice(sink, namesOf("minecraft:coal", "煤"));
        notice.tossed("ABC", "uuid-1", WorldPosition.here(1, 64, 2), "ae2:silicon", 3);
        assertEquals("朝 ABC 扔出了 3 个 ae2:silicon", sink.messages.get(0));
    }

    @Test
    void 没接名称接口的旧构造不追加对照行() {
        CapturingSink sink = new CapturingSink();
        ItemsTossedNotice notice = new ItemsTossedNotice(sink);
        notice.tossed("ABC", "uuid-1", WorldPosition.here(1, 64, 2), "ae2:silicon", 3);
        assertEquals("朝 ABC 扔出了 3 个 ae2:silicon", sink.messages.get(0));
    }

    @Test
    void 未确认的投掷照旧不发事件() {
        CapturingSink sink = new CapturingSink();
        ItemsTossedNotice notice = new ItemsTossedNotice(sink, namesOf("ae2:silicon", "硅"));
        notice.tossed("ABC", "uuid-1", WorldPosition.here(1, 64, 2), "ae2:silicon", 0);
        assertTrue(sink.messages.isEmpty());
    }
}
