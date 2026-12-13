// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.extendedae;

import java.util.Objects;

import org.maiwithu.maicraft.server.compat.DeviceReply;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;

/**
 * AE2 扩展（ExtendedAE）服务端联动入口：登记只读操作 {@code extendedae.device}（版本 1），
 * 为客户端补全不开窗不可见的储罐、进度、无线对端与组装矩阵集群统计。
 * 问答骨架与回答 JSON 的写法在 {@link DeviceReply}，这里只登记 ExtendedAE 自己的操作名与读取实现。
 */
public final class ExtendedAeServerCompat extends ServerCompatModule {

    public static final String MOD_ID = "extendedae";
    /** 单格设备权威只读操作名：与客户端请求用的操作名一致。 */
    public static final String OPERATION = "extendedae.device";
    /** 单格设备只读操作的版本号。 */
    public static final int VERSION = 1;

    private final DeviceReply.Reader deviceReader;

    public ExtendedAeServerCompat(DeviceReply.Reader deviceReader) {
        super(MOD_ID, "AE2 扩展");
        this.deviceReader = Objects.requireNonNull(deviceReader, "deviceReader");
    }

    @Override public void contribute(ServerCompatRegistry registry) {
        // ExtendedAE 的设备都是整格方块：不解析面名，请求里即便带了 side 也照整格读。
        DeviceReply.register(this, registry, OPERATION, VERSION, false,
                "读 ExtendedAE 设备权威状态", deviceReader);
    }
}
