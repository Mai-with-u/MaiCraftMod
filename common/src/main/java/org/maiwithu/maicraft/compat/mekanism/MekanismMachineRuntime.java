// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.compat.ServerReplyField;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * 机器读数向服务端要一格通用机械机器运行读数的那一段：在不在干活、加工进度、电量与各格内容
 * 客户端不开界面读不到，经只读操作 mekanism.machine 问。问、收、没答上重问与数据时刻
 * 交给 {@link ServerNetworkReadings}，问话按机器坐标区分；服务端没装 MaiCraft 的通用机械读数时
 * available 为假，机器读数照实写读不到，不当成机器停了。回答怎么翻成读数见 {@link #fold}。
 */
final class MekanismMachineRuntime {

    // 同一坐标的一答会在多次查询间复用，缓存命中不能当成第二次观测。
    private record Sample(JsonObject source, JsonObject measured) {}
    private static final int MAX_DEVICES = 1024;
    // 按最近查看顺序保留读数，不让记住的方块实体阻止区块和旧世界释放。
    private final LinkedHashMap<BlockPos, WeakReference<Object>> devices = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<BlockPos, Sample> samples = new LinkedHashMap<>();
    private final ServerNetworkReadings<BlockPos> server;

    MekanismMachineRuntime(ServerReads reads) {
        this(reads, System::currentTimeMillis);
    }

    /** 时刻从外面给：离线测试拨钟用，生产就是系统时钟。 */
    MekanismMachineRuntime(ServerReads reads, LongSupplier now) {
        this.server = new ServerNetworkReadings<>(MekanismCompat.MACHINE_OPERATION,
                Objects.requireNonNull(reads, "reads"), Objects.requireNonNull(now, "now"));
    }

    /**
     * 这台机器最近一次的服务端回答。
     *
     * @param available 服务端此刻答不答这个操作：握手没协商到（服务器没装 MaiCraft 的通用机械读数、
     *                  所有者关了）为假，问都不问
     * @param reply     答上且说这一格是通用机械机器的回答；还没答上、答错了、服务端说这一格不是机器为空
     * @param staleness 这一答不是当拍的时候接在说明后面的那半句（几秒前的、正在重读、正在重问）；当拍的为空字符串
     */
    record Answer(boolean available, Optional<JsonObject> reply, String staleness) {
    }

    Answer latest(BlockPos at) {
        return latest(at, this);
    }

    Answer latest(BlockPos at, Object device) {
        // 换维、重进世界或原地拆换机器都会换方块实体，旧设备的在途答复和存量都不能沿用。
        WeakReference<Object> previous = devices.get(at);
        if (previous != null && (device == null || !previous.refersTo(device) || !server.available())) forget(at);
        if (!server.available() || device == null) return new Answer(server.available(), Optional.empty(), "");
        if (!devices.containsKey(at)) {
            if (devices.size() >= MAX_DEVICES) forget(devices.firstEntry().getKey());
            devices.put(at.immutable(), new WeakReference<>(device));
        }
        ServerNetworkReadings.Latest latest = server.latest(at.immutable(), ServerDeviceReply.requestOf(at));
        Optional<JsonObject> valid = ServerDeviceReply.usable(latest.reply());
        if (valid.isEmpty()) samples.remove(at);
        return new Answer(true, valid.map(reply -> measure(at, reply)), latest.staleness());
    }

    private void forget(BlockPos at) {
        devices.remove(at);
        server.forget(at);
        samples.remove(at);
    }

    boolean pending(BlockPos at) {
        return server.available() && server.pending(at);
    }

    private JsonObject measure(BlockPos at, JsonObject reply) {
        if (!reply.has(MekanismReplyFields.LEFT.id().name())) {
            samples.remove(at);
            return reply;
        }
        Sample before = samples.get(at);
        if (before != null && before.source() == reply) return before.measured();
        JsonObject measured = reply.deepCopy();
        if (before != null) {
            // 同一罐两个时刻的净增减包含生产、排放、管道抽走等全部变化，不能当成实际送气量。
            difference(MekanismReplyFields.LEFT, before.source(), measured);
            difference(MekanismReplyFields.RIGHT, before.source(), measured);
        }
        samples.put(at.immutable(), new Sample(reply, measured));
        return measured;
    }

    private static void difference(MekanismReplyFields.TankFields tank, JsonObject old, JsonObject now) {
        String key = tank.id().name();
        String stored = tank.stored().name();
        if (!old.has(key) || !now.has(key) || !old.has(stored) || !now.has(stored)) return;
        String first = old.get(key).getAsString();
        String second = now.get(key).getAsString();
        if (first.equals(second) || first.isEmpty() || second.isEmpty()) {
            now.addProperty(key + "_delta", now.get(stored).getAsLong() - old.get(stored).getAsLong());
        }
    }

    /**
     * 服务端答的运行读数折出来的一份。
     *
     * @param working  在不在干活：折进机器状态的 activity（在干活、停着）
     * @param progress 加工进度（0 到 1）：折进机器状态的 progress；不是加工机类没有，为空
     * @param readings 电量与各格内容折出来的读数项：energy_stored / energy_max（按 FE）、
     *                 slots_input / slots_output / slots_power / slots_extra（发电机的附加格叫 slots_fuel），
     *                 组空着写"空"——说明这组格确实是空的
     */
    record Fold(boolean working, Optional<Double> progress, Map<String, Object> readings) {

        public Fold {
            Objects.requireNonNull(progress, "progress");
            readings = Map.copyOf(readings);
        }
    }

    /**
     * 把服务端答的机器读数翻成折出来的读数：在不在干活与进度单独拿出，电量与格内容进读数项；
     * 发电机的附加格就是燃料格，fuelBurner 为真时这一组读数叫 slots_fuel。
     * 回答里的键名引用 {@link MekanismReplyFields} 的登记，不再各自写字符串。
     */
    static Fold fold(JsonObject reply, boolean fuelBurner) {
        Map<String, Object> readings = new LinkedHashMap<>();
        // 没有罐读数的旧服务端不补零，空罐由实际读到的零存量和容量标识。
        for (var fields : List.of(MekanismReplyFields.FLUID, MekanismReplyFields.LEFT, MekanismReplyFields.RIGHT)) {
            String key = fields.id().name();
            if (!reply.has(key)) continue;
            String id = reply.get(key).getAsString();
            readings.put(key, id.isEmpty() ? "空" : id);
            for (String amount : List.of(fields.stored().name(), fields.max().name(), key + "_delta")) {
                if (reply.has(amount)) readings.put(amount, reply.get(amount).getAsLong());
            }
        }
        String eject = MekanismReplyFields.EJECT.name();
        if (reply.has(eject)) readings.put(eject, reply.get(eject).getAsBoolean() ? "on" : "off");
        if (reply.has(MekanismReplyFields.ENERGY_STORED.name())) {
            readings.put(MekanismReplyFields.ENERGY_STORED.name(),
                    reply.get(MekanismReplyFields.ENERGY_STORED.name()).getAsLong());
        }
        if (reply.has(MekanismReplyFields.ENERGY_MAX.name())) {
            readings.put(MekanismReplyFields.ENERGY_MAX.name(),
                    reply.get(MekanismReplyFields.ENERGY_MAX.name()).getAsLong());
        }
        for (String kind : List.of("input", "output", "power", "extra")) {
            ServerReplyField field = MekanismReplyFields.slotField(kind);
            if (!reply.has(field.name())) continue;
            String contents = reply.get(field.name()).getAsString();
            readings.put("slots_" + rename(kind, fuelBurner), contents.isEmpty() ? "空" : contents);
        }
        Optional<Double> progress = reply.has(MekanismReplyFields.PROGRESS.name())
                ? Optional.of(reply.get(MekanismReplyFields.PROGRESS.name()).getAsDouble()) : Optional.empty();
        return new Fold(reply.get(MekanismReplyFields.WORKING.name()).getAsBoolean(), progress, readings);
    }

    /**
     * 界面开着时读到的格内容折成读数项，与服务端答的格内容同一套键与写法
     * （"物品 ID ×件数"连起来，全空着写"空"）；调用方只在服务端还没答上时用这一份，并写明是开界面读的。
     */
    static Map<String, Object> slotReadings(Map<String, List<MekanismReads.SlotContent>> groups, boolean fuelBurner) {
        Map<String, Object> readings = new LinkedHashMap<>();
        groups.forEach((kind, stacks) -> readings.put("slots_" + rename(kind, fuelBurner), describe(stacks)));
        return readings;
    }

    // 发电机的附加格就是燃料格：读数里按它的用处叫，别类的机器照格子角色叫附加格。
    private static String rename(String kind, boolean fuelBurner) {
        return fuelBurner && kind.equals("extra") ? "fuel" : kind;
    }

    // 一组格写成一句："minecraft:iron_ore ×3，minecraft:bucket ×1"；全空着写"空"。
    private static String describe(List<MekanismReads.SlotContent> stacks) {
        if (stacks.isEmpty()) return "空";
        StringBuilder joined = new StringBuilder();
        for (MekanismReads.SlotContent stack : stacks) {
            if (joined.length() > 0) joined.append("，");
            joined.append(stack.itemId()).append(" ×").append(stack.count());
        }
        return joined.toString();
    }
}
