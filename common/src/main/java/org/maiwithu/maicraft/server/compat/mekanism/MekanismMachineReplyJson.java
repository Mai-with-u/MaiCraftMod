// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.mekanism;

import com.google.gson.JsonObject;

/**
 * 机器运行读数写成回答 JSON 的接口：读到的运行读数按客户端折读数的键名翻成 mekanism.machine 的回答体
 * （found 由回答入口统一写，这里只答机器自己的读数键）。键名与客户端读回答共用
 * compat.mekanism.MekanismReplyFields 那一条登记，写键的实现直接引用登记类，两端一起过编译。
 * 直接写回答 JSON 的实现在 NeoForge 模块（server 层不引 compat，键名从两边都够得着的那一侧写）。
 */
public interface MekanismMachineReplyJson {

    /**
     * 一台机器的运行读数翻成回答体；读不到的读数（发电机没有进度、机器没有电量缓冲）按读法不写键。
     *
     * @param runtime 服务端读到的机器运行读数
     * @return 回答体：working、有则 progress、有则 energy_stored 与 energy_max、各组格的 slot_ 键
     */
    JsonObject json(MekanismMachineReads.MachineRuntime runtime);
}
