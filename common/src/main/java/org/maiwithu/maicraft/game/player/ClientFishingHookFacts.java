// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import java.util.Objects;
import java.util.function.Supplier;

import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;

import org.maiwithu.maicraft.game.mixin.FishingHookAccessor;

/**
 * 鱼钩事实的双端读取实现：每刻经双端角色上下文读取角色关联的那只浮标。
 *
 * <p>咬钩状态在原版 {@code FishingHook} 上没有公开读取方法，经双端访问器 Mixin 按端读取：
 * 客户端读取同步后的 {@code biting} 标志，服务端读取权威 {@code nibble > 0 || biting}；
 * 所有读数均为纯现场只读，不发任何请求。
 */
public final class ClientFishingHookFacts implements FishingHookFacts {

    private final Supplier<PlayerContext> contexts;

    public ClientFishingHookFacts(Supplier<PlayerContext> contexts) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    @Override public boolean hasHook() {
        return hook() != null;
    }

    @Override public boolean isBiting() {
        FishingHook hook = hook();
        if (hook == null) {
            return false;
        }
        FishingHookAccessor accessor = (FishingHookAccessor) (Object) hook;
        // 客户端只认 DATA_BITING 同步来的 biting；服务端权威判定认 nibble 倒计时或 biting。
        return isHookBiting(hook.level().isClientSide, accessor.maicraft$isBiting(), accessor.maicraft$nibble());
    }

    /** 按运行端合并鱼钩咬钩判定的纯函数，便于离线单测覆盖客户端与服务端两种读取口径。 */
    static boolean isHookBiting(boolean clientSide, boolean bitingFlag, int nibbleTicks) {
        return clientSide ? bitingFlag : (nibbleTicks > 0 || bitingFlag);
    }

    @Override public boolean hookedEntity() {
        FishingHook hook = hook();
        return hook != null && hook.getHookedIn() != null;
    }

    @Override public boolean hookInWater() {
        FishingHook hook = hook();
        return hook != null && hook.level().getFluidState(hook.blockPosition()).is(FluidTags.WATER);
    }

    private FishingHook hook() {
        PlayerContext context = contexts.get();
        Player player = context == null ? null : context.player();
        return player == null ? null : player.fishing;
    }
}
