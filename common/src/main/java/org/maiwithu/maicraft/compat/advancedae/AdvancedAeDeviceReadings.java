// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * 客户端向服务端只读操作 {@code advanced_ae.device}（版本 1）询问单格反应仓权威读数的轻量缓存：
 * 问、收、保质期、失败重问与数据时刻说明交给 {@link ServerNetworkReadings}，问话按设备坐标区分，
 * 仅在服务端协商开放该操作时发起请求，在短保质期内复用，避免查看机器时每刻重复发包；
 * 服务端未装 MaiCraft 或策略关闭时静默返回空，平滑退回客户端直读与开窗缓存。
 * 回答里各键的读法见 {@link ServerDeviceReply}，键名登记在 {@link AdvancedAeReplyFields}。
 */
final class AdvancedAeDeviceReadings {

    /** 服务端设备只读操作名。 */
    static final String DEVICE_OPERATION = "advanced_ae.device";
    /** 服务端设备只读操作版本号。 */
    static final int DEVICE_OPERATION_VERSION = 1;

    private final ServerNetworkReadings<BlockPos> server;

    AdvancedAeDeviceReadings(ServerReads serverReads) {
        this(serverReads, System::currentTimeMillis);
    }

    AdvancedAeDeviceReadings(ServerReads serverReads, LongSupplier clock) {
        this.server = new ServerNetworkReadings<>(DEVICE_OPERATION, Objects.requireNonNull(serverReads, "serverReads"),
                Objects.requireNonNull(clock, "clock"));
    }

    /** 服务端此刻是否协商开放了 advanced_ae.device 只读操作。 */
    boolean available() {
        return server.available();
    }

    /** 主动失效单格缓存，供清罐等状态变更后立即向服务端拉取最新权威读数。 */
    void invalidate(BlockPos at) {
        if (at != null) server.forget(at.immutable());
    }

    /**
     * 最近一次服务端权威回答与数据时刻说明：手里有回答就先交着，过期或没答上时异步重问。
     * reply 只给答上且说这格有设备的回答（found == true），没答上或读不到为空。
     */
    Latest latest(BlockPos at) {
        if (!available() || at == null) return new Latest(Optional.empty(), "");
        ServerNetworkReadings.Latest answer = server.latest(at.immutable(), ServerDeviceReply.requestOf(at));
        return new Latest(ServerDeviceReply.usable(answer.reply()), answer.staleness());
    }

    /**
     * 最近一次服务端回答与它的数据时刻说明。
     *
     * @param reply     答上且说这格有设备的回答；没答上、读不到或服务端说这格没有设备为空
     * @param staleness 这一答不是当拍的时候接在说明后面的那半句（几秒前的、正在重读、正在重问）；当拍的为空字符串
     */
    record Latest(Optional<JsonObject> reply, String staleness) {
    }
}
