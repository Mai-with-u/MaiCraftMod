// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.server.bot.ServerBotMoveInput;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 纯服务端角色的 {@link PlayerInput} 实现：将移动、跳跃、潜行、疾跑与平滑视角指令写入当前在线
 * {@link ServerBotPlayer#moveInput()}，由服务端角色每刻物理驱动消费并向周围玩家广播第三人称动作。
 */
final class ServerBotPlayerInput implements PlayerInput {

    private final Supplier<ServerBotPlayer> botSupplier;
    private final LongSupplier currentTick;
    private long keepSneakUntil = Long.MIN_VALUE;
    private boolean sneakingExplicitly;

    ServerBotPlayerInput(Supplier<ServerBotPlayer> botSupplier, LongSupplier currentTick) {
        this.botSupplier = Objects.requireNonNull(botSupplier, "botSupplier");
        this.currentTick = Objects.requireNonNull(currentTick, "currentTick");
    }

    @Override
    public boolean automationOwnsControls() {
        ServerBotPlayer bot = botSupplier.get();
        return bot != null && !bot.isRemoved();
    }

    @Override
    public boolean humanTookOver() {
        return false;
    }

    @Override
    public void applyMovement(Movement movement, long requestTick) {
        Objects.requireNonNull(movement, "movement");
        ServerBotPlayer bot = botSupplier.get();
        if (bot == null || bot.isRemoved()) return;
        if (requestTick != currentTick.getAsLong()) return;
        boolean movingOrJumping = Math.abs(movement.forward()) > 1.0e-4f
                || Math.abs(movement.strafe()) > 1.0e-4f
                || movement.jumping();
        if (movingOrJumping || bot.isInWater()) {
            keepSneakUntil = Long.MIN_VALUE;
        }
        sneakingExplicitly = movement.sneaking();
        boolean effectiveSneak = movement.sneaking() || requestTick <= keepSneakUntil;
        bot.moveInput().setMovement(movement.forward(), movement.strafe(),
                movement.jumping(), effectiveSneak, movement.sprinting());
    }

    @Override
    public void requestLook(float yaw, float pitch, long requestTick) {
        ServerBotPlayer bot = botSupplier.get();
        if (bot == null || bot.isRemoved()) return;
        if (requestTick != currentTick.getAsLong()) return;
        bot.moveInput().setLookTarget(yaw, pitch);
    }

    @Override
    public void requestImmediateLook(float yaw, float pitch, long requestTick) {
        ServerBotPlayer bot = botSupplier.get();
        if (bot == null || bot.isRemoved()) return;
        if (requestTick != currentTick.getAsLong()) return;
        applyInstantLook(bot, yaw, pitch);
    }

    @Override
    public void alignLook(float yaw, float pitch, long requestTick) {
        ServerBotPlayer bot = botSupplier.get();
        if (bot == null || bot.isRemoved()) return;
        if (requestTick != currentTick.getAsLong()) return;
        applyInstantLook(bot, yaw, pitch);
    }

    @Override
    public void clearLook() {
        ServerBotPlayer bot = botSupplier.get();
        if (bot != null) {
            // 仅清视角目标，不动正在进行的移动输入。
            bot.moveInput().clearLookTarget();
        }
    }

    @Override
    public void keepSneakingUntil(long untilTick) {
        keepSneakUntil = untilTick;
    }

    @Override
    public boolean sneakingOnlyKept() {
        return !sneakingExplicitly && currentTick.getAsLong() <= keepSneakUntil;
    }

    @Override
    public void releaseAll() {
        keepSneakUntil = Long.MIN_VALUE;
        sneakingExplicitly = false;
        ServerBotPlayer bot = botSupplier.get();
        if (bot != null) {
            bot.moveInput().clearAll();
            bot.setShiftKeyDown(false);
            bot.setSprinting(false);
            bot.setJumping(false);
        }
    }

    @Override
    public void lookAt(Player player, Vec3 point) {
        if (player == null || point == null) return;
        Vec3 delta = point.subtract(player.getEyePosition());
        if (delta.lengthSqr() < 1.0e-8) return;
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Mth.atan2(delta.z, delta.x) * (double) Mth.RAD_TO_DEG) - 90.0f;
        float pitch = (float) -(Mth.atan2(delta.y, horizontal) * (double) Mth.RAD_TO_DEG);
        requestLook(yaw, pitch, currentTick.getAsLong());
    }

    @Override
    public void halt(Player player) {
        ServerBotPlayer bot = botSupplier.get();
        if (bot != null) {
            ServerBotMoveInput move = bot.moveInput();
            move.clearMovement();
        }
        sneakingExplicitly = false;
    }

    private static void applyInstantLook(ServerBotPlayer bot, float yaw, float pitch) {
        float wrappedYaw = Mth.wrapDegrees(yaw);
        float clampedPitch = Mth.clamp(pitch, -90.0f, 90.0f);
        bot.moveInput().setLookTarget(wrappedYaw, clampedPitch);
        bot.setYRot(wrappedYaw);
        bot.setXRot(clampedPitch);
        bot.setYHeadRot(wrappedYaw);
    }
}
