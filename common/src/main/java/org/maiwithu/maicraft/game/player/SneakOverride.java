// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.client.player.Input;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * 放置试算期间的临时潜行状态覆写：在回调作用域内按候选值隔离角色的潜行状态，退出或抛异常时一律按原值恢复。
 *
 * <p>客户端本地玩家的 {@code isShiftKeyDown()} 读取的是输入缓冲 {@code input.shiftKeyDown}，
 * 仅改实体潜行标志会被前序潜行续按污染，因此客户端路径通过惰性内部类同步保存与恢复输入缓冲与实体标志；
 * 服务端角色不依赖客户端输入类型，仅覆写并恢复实体潜行标志即可，确保专用服务端零客户端类加载。
 */
public final class SneakOverride {

    private SneakOverride() {}

    /**
     * 在给定回调作用域内将角色的潜行状态临时覆写为 {@code sneak}，执行结束或抛出异常时恢复原值。
     */
    public static <T> T run(Player player, boolean sneak, Supplier<T> action) {
        Objects.requireNonNull(action, "action");
        if (player == null) {
            return action.get();
        }
        // 仅在逻辑客户端且非服务端玩家时才触碰 LocalPlayer 与客户端 Input，保证专用服不会加载客户端类。
        if (!(player instanceof ServerPlayer) && player.level() != null && player.level().isClientSide) {
            return ClientOnly.run(player, sneak, action);
        }
        return withFlagOnly(player::isShiftKeyDown, player::setShiftKeyDown, sneak, action);
    }

    /** 仅覆写并恢复实体潜行标志的纯隔离作用域（服务端与离线替身共用）。 */
    static <T> T withFlagOnly(BooleanSupplier readFlag, Consumer<Boolean> writeFlag,
                              boolean sneak, Supplier<T> action) {
        boolean wasFlag = readFlag.getAsBoolean();
        if (wasFlag != sneak) {
            writeFlag.accept(sneak);
        }
        try {
            return action.get();
        } finally {
            if (wasFlag != sneak) {
                writeFlag.accept(wasFlag);
            }
        }
    }

    /** 仅客户端侧的潜行输入隔离：惰性持有 LocalPlayer 与 Input 引用，专用服务端不会加载本类。 */
    static final class ClientOnly {
        private ClientOnly() {}

        private static <T> T run(Player player, boolean sneak, Supplier<T> action) {
            Input clientInput = player instanceof LocalPlayer local ? local.input : null;
            return withInputAndFlag(clientInput, player::isShiftKeyDown, player::setShiftKeyDown, sneak, action);
        }

        /** 同步隔离客户端输入缓冲与实体潜行标志；读取旧标志必须在覆写输入前完成，避免被新值污染。 */
        static <T> T withInputAndFlag(Input input, BooleanSupplier readFlag, Consumer<Boolean> writeFlag,
                                      boolean sneak, Supplier<T> action) {
            boolean hasInput = input != null;
            boolean wasInputShift = hasInput && input.shiftKeyDown;
            boolean wasFlag = readFlag.getAsBoolean();
            if (hasInput) {
                input.shiftKeyDown = sneak;
            }
            if (wasFlag != sneak) {
                writeFlag.accept(sneak);
            }
            try {
                return action.get();
            } finally {
                if (hasInput) {
                    input.shiftKeyDown = wasInputShift;
                }
                if (wasFlag != sneak) {
                    writeFlag.accept(wasFlag);
                }
            }
        }
    }
}
