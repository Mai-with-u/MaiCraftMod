// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.mixin;

import net.minecraft.world.entity.projectile.FishingHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读取原版鱼钩的咬钩状态：客户端收到 DATA_BITING 后更新 {@code biting} 标志，
 * 服务端在鱼咬钩期间维持 {@code nibble} 倒计时大于 0，双端分别取对应权威字段。
 */
@Mixin(FishingHook.class)
public interface FishingHookAccessor {

    @Accessor("biting")
    boolean maicraft$isBiting();

    @Accessor("nibble")
    int maicraft$nibble();
}
