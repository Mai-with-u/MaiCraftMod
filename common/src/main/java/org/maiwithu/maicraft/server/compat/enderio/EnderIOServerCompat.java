// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.enderio;

import java.util.Objects;

import org.maiwithu.maicraft.server.compat.DeviceReply;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;

/**
 * Ender IO（EnderIO）的服务端联动入口：登记只读操作 {@code enderio.machine}（版本 1），
 * 在角色同维已加载 128 格范围内回答一台合金炉的权威状态——进度、储能、熔炼模式、
 * 电容格与输入三格、输出格的内容、机器状态集合（缺电、缺电容这些）。只读，不替角色动手。
 * 问答骨架与回答 JSON 的写法在 {@link DeviceReply}，这里只登记 EnderIO 自己的操作名与读取实现。
 */
public final class EnderIOServerCompat extends ServerCompatModule {

    public static final String MOD_ID = "enderio";
    /** 单格合金炉权威只读操作名：与客户端请求用的操作名一致。 */
    public static final String OPERATION = "enderio.machine";
    /** 单格合金炉只读操作的版本号。 */
    public static final int VERSION = 1;

    private final DeviceReply.Reader deviceReader;

    public EnderIOServerCompat(DeviceReply.Reader deviceReader) {
        super(MOD_ID, "EnderIO");
        this.deviceReader = Objects.requireNonNull(deviceReader, "deviceReader");
    }

    @Override public void contribute(ServerCompatRegistry registry) {
        // 合金炉是整格方块：不解析面名，请求里即便带了 side 也照整格读。
        DeviceReply.register(this, registry, OPERATION, VERSION, false,
                "读 EnderIO 合金炉权威状态", deviceReader);
    }
}
