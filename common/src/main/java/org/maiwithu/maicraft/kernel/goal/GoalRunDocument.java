// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/** 一个世界里一个角色的目标运行文档。文档键只取登录角色的 UUID，不能由工具参数指定。 */
public record GoalRunDocument(DocumentStore documents, String world, UUID player) {
    // 公共同步曾整批枚举同一范围的所有键。分开存放，回退版本也不会把本人的记录当公共数据传走。
    public static final String SCOPE = "player-goal-runs";
    private static final String SHARED = "goal-runs";
    public static final int LIMIT = 262144;

    public GoalRunDocument {
        Objects.requireNonNull(documents);
        Objects.requireNonNull(world);
        Objects.requireNonNull(player);
    }

    /** 没有本人记录时只继承共享记录用过的最大编号，绝不猜测其中每件事该由谁做。 */
    public String read() {
        try {
            String text = documents.read(SCOPE, world, player.toString(), LIMIT);
            return text == null ? initial() : text;
        } catch (IOException failure) {
            throw new UncheckedIOException("读取目标运行失败", failure);
        }
    }

    private String initial() throws IOException {
        String shared = documents.read(SHARED, world, "unfinished", LIMIT);
        long last = 0;
        if (shared != null) {
            JsonObject old = parse(shared);
            if (old.has("next_id")) last = old.get("next_id").getAsLong();
            if (old.has("runs")) {
                for (String id : old.getAsJsonObject("runs").keySet()) last = Math.max(last, Long.parseLong(id));
            }
        }
        JsonObject empty = new JsonObject();
        empty.addProperty("next_id", last);
        empty.add("runs", new JsonObject());
        return empty.toString();
    }

    /** 本机进出世界时读同一个文档。每次写入生成独立版本，防止已过期的存档再次生效。 */
    void modify(UnaryOperator<JsonObject> change) {
        String initial = read();
        try {
            documents.update(SCOPE, world, player.toString(), LIMIT, saved -> {
                JsonObject book = change.apply(parse(saved == null ? initial : saved));
                book.addProperty("version", UUID.randomUUID().toString());
                return book.toString();
            });
        } catch (IOException failure) {
            throw new UncheckedIOException("更新目标运行失败", failure);
        }
    }

    void write(String text) throws IOException {
        documents.write(SCOPE, world, player.toString(), text, false);
    }

    /** 收到的文档先核对编号与各条记录是否一致，不能把将来的编号提前挂成可恢复。 */
    private static long lastId(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > LIMIT) throw new IllegalArgumentException("目标文档过大");
        JsonObject book = parse(text);
        if (!book.has("next_id") || !book.has("runs")) throw new IllegalArgumentException("缺少目标或编号");
        long last = book.get("next_id").getAsBigDecimal().longValueExact();
        if (last < 0 || last > Integer.MAX_VALUE) throw new IllegalArgumentException("编号超出范围");
        for (var entry : book.getAsJsonObject("runs").entrySet()) {
            JsonObject run = entry.getValue().getAsJsonObject();
            if (!run.has("id") || !run.has("goal")) throw new IllegalArgumentException("缺少目标内容");
            long id = run.get("id").getAsBigDecimal().longValueExact();
            if (id < 1 || id > last || !Long.toString(id).equals(entry.getKey())) {
                throw new IllegalArgumentException("目标编号不一致");
            }
        }
        return last;
    }

    /** 首次进世界在恢复目标前核对进度。另一端先推进过就以那边为准，只保留本机用过的最大编号。 */
    public void receive(String remote, String digest) throws IOException {
        long last = lastId(remote);
        String local = read();
        if (local.equals(remote)) return;
        JsonObject book = parse(local);
        long allocated = lastId(local);
        if (allocated >= last && (matches(book, "confirmed", digest) || matches(book, "sending", digest))) return;
        // 单机或只支持公共同步时本人也会留下进度。服务端从未有过本人文档，且编号没有碰撞时沿用它。
        JsonObject authority = parse(remote);
        if (!authority.has("version") && book.has("version") && !book.has("confirmed")
                && allocated >= last && book.getAsJsonObject("runs").keySet().stream()
                        .allMatch(key -> Long.parseLong(key) > last)) return;
        if (allocated > last) {
            authority.addProperty("next_id", allocated);
            authority.addProperty("version", UUID.randomUUID().toString());
            authority.addProperty("confirmed", digest);
            authority.remove("sending");
            remote = authority.toString();
        }
        write(remote);
    }

    private static boolean matches(JsonObject book, String field, String digest) {
        return book.has(field) && digest.equals(book.get(field).getAsString());
    }

    /** 收到重传时原样确认。迟来的整份进度必须在同一写事务里核对，不能抹掉其间的完成或取消。 */
    public void accept(String expected, String incoming) throws IOException {
        long last = lastId(incoming);
        if (incoming.equals(expected)) return;
        documents.update(SCOPE, world, player.toString(), LIMIT, saved -> {
            String before = saved == null ? expected : saved;
            long allocated = lastId(before);
            if (!before.equals(expected) || last < allocated) throw new IllegalStateException("目标进度已变化");
            var previous = parse(before).getAsJsonObject("runs");
            for (String key : parse(incoming).getAsJsonObject("runs").keySet()) {
                if (!previous.has(key) && Long.parseLong(key) <= allocated) {
                    throw new IllegalArgumentException("已结束的目标不能重新加入");
                }
            }
            return incoming;
        });
    }

    static JsonObject parse(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}
