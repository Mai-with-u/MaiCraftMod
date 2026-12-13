// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.advancedae;

import java.util.Objects;

import org.maiwithu.maicraft.server.compat.DeviceReply;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;

/**
 * 高级 AE（AdvancedAE）的服务端联动入口：注册只读操作 {@code advanced_ae.device}（版本 1），
 * 仅在角色同维已加载 128 格范围内回答反应仓的权威状态，不修改世界，不依赖其他联动模组包。
 * 问答骨架与回答 JSON 的写法在 {@link DeviceReply}，这里只登记高级 AE 自己的操作名与读取实现。
 */
public final class AdvancedAeServerCompat extends ServerCompatModule {

    /** 模组注册 ID。 */
    public static final String MOD_ID = "advanced_ae";
    /** 单格设备权威只读操作名：与客户端请求用的操作名一致。 */
    public static final String DEVICE_OPERATION = "advanced_ae.device";
    /** 单格设备只读操作的版本号。 */
    public static final int VERSION = 1;

    private final DeviceReply.Reader deviceReads;

    public AdvancedAeServerCompat(DeviceReply.Reader deviceReads) {
        super(MOD_ID, "高级 AE");
        this.deviceReads = Objects.requireNonNull(deviceReads, "deviceReads");
    }

    @Override public void contribute(ServerCompatRegistry registry) {
        // 反应仓是整格方块：不解析面名，请求里即便带了 side 也照整格读。
        DeviceReply.register(this, registry, DEVICE_OPERATION, VERSION, false,
                "读高级 AE 设备权威状态", deviceReads);
    }
}
