// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import java.util.Optional;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.network.SignEditSession;

/**
 * 服务端模拟玩家本体：继承原版 {@link ServerPlayer}，复用配置的角色 UUID 与存档，
 * 每刻根据 {@link ServerBotMoveInput} 主动推进原版移动物理（重力、步行、疾跑、跳跃、游泳、爬梯、
 * 摔落结算与饥饿消耗）并同步位置与转头，让周围玩家在第三人称看到自然动作；
 * 同时支持独立区块视距上限与服务端告示牌编辑会话捕获，避免无人在线时拉高服务端区块加载压力。
 */
public class ServerBotPlayer extends ServerPlayer implements SignEditSession {
    /** 默认独立区块视距上限：兼顾视野与低负载，且不会超过服务端全局视距。 */
    public static final int DEFAULT_VIEW_DISTANCE = 6;
    /** 原版区块追踪视图允许的最小视距下限。 */
    public static final int MIN_VIEW_DISTANCE = 2;
    /** 原版允许编辑告示牌的最大距离平方（8 格），走远后自动清理编辑会话。 */
    private static final double SIGN_EDIT_MAX_DISTANCE_SQ = 64.0;

    private static final double MOVEMENT_EPSILON_SQ = 1.0E-7;

    private final ServerBotMoveInput moveInput = new ServerBotMoveInput();
    private volatile ServerBotPacketListener.FeedbackSink feedbackSink;
    private volatile int botViewDistance;
    private int lastDrivenServerTick = Integer.MIN_VALUE;
    private @Nullable Vec3 pendingClientboundMotion;
    private @Nullable Vec3 pendingExplosionImpulse;
    private @Nullable BlockPos editingSignPos;
    private @Nullable ResourceKey<Level> editingSignDimension;
    private boolean editingSignFront;

    /** 构造服务端角色实例，使用钳制后的独立区块视距初始化客户端选项。 */
    public ServerBotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile,
                           int botViewDistance, @Nullable ServerBotPacketListener.FeedbackSink feedbackSink) {
        super(server, level, profile, defaultClientOptions(clampViewDistance(server, botViewDistance)));
        this.botViewDistance = Math.max(MIN_VIEW_DISTANCE, botViewDistance);
        this.feedbackSink = feedbackSink == null ? ServerBotPacketListener.NO_OP_FEEDBACK : feedbackSink;
    }

    /** 生成服务端角色的默认客户端选项：完整显示全部皮肤图层并允许出现在在线玩家列表。 */
    public static ClientInformation defaultClientOptions(int viewDistance) {
        return new ClientInformation(
                "zh_cn",
                Math.max(MIN_VIEW_DISTANCE, viewDistance),
                ChatVisiblity.FULL,
                true,
                0x7F,
                HumanoidArm.RIGHT,
                false,
                true
        );
    }

    /** 将配置的视距钳制在 [2, 服务端全局视距] 之间，防止超过服务端自身上限。 */
    public static int clampViewDistance(MinecraftServer server, int requested) {
        int serverLimit = Math.max(MIN_VIEW_DISTANCE, server.getPlayerList().getViewDistance());
        return Mth.clamp(requested, MIN_VIEW_DISTANCE, serverLimit);
    }

    /** 返回每刻移动与平滑视角输入缓冲，供上层寻路或动作写入。 */
    public ServerBotMoveInput moveInput() {
        return this.moveInput;
    }

    /** 返回当前绑定的聊天与动作栏反馈接收口。 */
    public ServerBotPacketListener.FeedbackSink feedbackSink() {
        return this.feedbackSink;
    }

    /** 更新聊天与动作栏反馈接收口，并同步到已挂载的协议监听端。 */
    public void setFeedbackSink(@Nullable ServerBotPacketListener.FeedbackSink sink) {
        ServerBotPacketListener.FeedbackSink resolved =
                sink == null ? ServerBotPacketListener.NO_OP_FEEDBACK : sink;
        this.feedbackSink = resolved;
        if (this.connection instanceof ServerBotPacketListener botListener) {
            botListener.setFeedbackSink(resolved);
        }
    }

    /** 返回配置的独立区块视距目标值（未再与服务端当前视距取最小）。 */
    public int configuredViewDistance() {
        return this.botViewDistance;
    }

    /** 返回当前实际生效的区块视距上限（不超过服务端全局视距）。 */
    public int effectiveViewDistance() {
        return clampViewDistance(this.server, this.botViewDistance);
    }

    /** 运行时调整独立区块视距上限，并立即刷新区块追踪视图。 */
    public void setBotViewDistance(int viewDistance) {
        this.botViewDistance = Math.max(MIN_VIEW_DISTANCE, viewDistance);
        int effective = effectiveViewDistance();
        super.updateOptions(defaultClientOptions(effective));
        if (this.serverLevel() != null) {
            this.serverLevel().getChunkSource().move(this);
        }
    }

    /** 原版 ChunkMap 按此值计算单名玩家的区块加载半径，实时受限于独立视距与服务端全局视距。 */
    @Override
    public int requestedViewDistance() {
        return effectiveViewDistance();
    }

    /** 收到选项更新时仍保持独立区块视距上限不被拉高。 */
    @Override
    public void updateOptions(ClientInformation options) {
        int clamped = Math.min(options.viewDistance(), effectiveViewDistance());
        ClientInformation capped = new ClientInformation(
                options.language(),
                Math.max(MIN_VIEW_DISTANCE, clamped),
                options.chatVisibility(),
                options.chatColors(),
                options.modelCustomisation(),
                options.mainHand(),
                options.textFilteringEnabled(),
                options.allowsListing()
        );
        super.updateOptions(capped);
    }

    /**
     * 声明本实体由本地服务端物理直接驱动：原版 LivingEntity.travel 与 aiStep
     * 仅在此方法返回 true 时执行重力、地面移动、游泳与爬梯物理计算。
     */
    @Override
    public boolean isControlledByLocalInstance() {
        return true;
    }

    /**
     * 捕获原版打开告示牌编辑界面的调用：记录当前告示牌坐标、所在维度与正反面，
     * 让纯服务端模式的写告示牌动作无需客户端画面即可完成输入与权威落盘。
     */
    @Override
    public void openTextEdit(SignBlockEntity sign, boolean isFrontText) {
        super.openTextEdit(sign, isFrontText);
        if (sign == null || sign.isWaxed()) {
            clearSignEdit();
            return;
        }
        this.editingSignPos = sign.getBlockPos().immutable();
        this.editingSignDimension = this.level().dimension();
        this.editingSignFront = isFrontText;
    }

    /** 返回当前仍有效的告示牌编辑目标；角色已离场、死亡、切维度或走远时自动清理并返回空。 */
    @Override
    public Optional<SignEditSession.Target> activeSignEdit() {
        BlockPos pos = this.editingSignPos;
        if (pos == null) {
            return Optional.empty();
        }
        if (!isSignEditStillValid(pos, this.editingSignDimension)) {
            clearSignEdit();
            return Optional.empty();
        }
        return Optional.of(new SignEditSession.Target(pos, this.editingSignFront));
    }

    /** 清理当前记录的告示牌编辑会话。 */
    @Override
    public void clearSignEdit() {
        this.editingSignPos = null;
        this.editingSignDimension = null;
        this.editingSignFront = false;
    }

    @Override
    public void disconnect() {
        clearSignEdit();
        clearPendingMotion();
        super.disconnect();
    }

    @Override
    public void remove(RemovalReason reason) {
        clearSignEdit();
        clearPendingMotion();
        super.remove(reason);
    }

    @Override
    public @Nullable Entity changeDimension(DimensionTransition transition) {
        // 切换维度前清理旧维度的告示牌编辑会话与待应用冲量，防止跨维度误写或带入旧速度。
        clearSignEdit();
        clearPendingMotion();
        return super.changeDimension(transition);
    }

    // 核对已捕获的告示牌编辑会话是否仍处于同维度且在有效交互距离内。
    private boolean isSignEditStillValid(BlockPos pos, @Nullable ResourceKey<Level> dimension) {
        boolean sameDimension = this.level() != null && (dimension == null || dimension.equals(this.level().dimension()));
        double distSq = pos.distToCenterSqr(this.getX(), this.getY(), this.getZ());
        return isSignEditWithinBounds(this.isRemoved(), this.isDeadOrDying(), sameDimension, distSq);
    }

    /** 告示牌编辑会话存活判断纯函数：角色未离场、未死亡、仍在同一维度且未走出 8 格范围时继续有效。 */
    static boolean isSignEditWithinBounds(boolean removed, boolean deadOrDying, boolean sameDimension, double distSq) {
        return !removed && !deadOrDying && sameDimension && distSq <= SIGN_EDIT_MAX_DISTANCE_SQ;
    }

    /** 世界每刻推进实体时先跑原版 ServerPlayer 维护项，再按当前刻号幂等推进物理步。 */
    @Override
    public void tick() {
        super.tick();
        if (this.editingSignPos != null && !isSignEditStillValid(this.editingSignPos, this.editingSignDimension)) {
            clearSignEdit();
        }
        drivePhysicsIfNeeded();
    }

    /**
     * 按服务器刻号幂等推进一帧服务端物理：
     * 读取平滑转头与移动输入 -> 调用原版 doTick 驱动 aiStep/travel/饥饿 -> 结算摔落伤害 -> 同步区块与位置。
     */
    public void drivePhysicsIfNeeded() {
        if (this.isRemoved() || this.connection == null) {
            return;
        }
        int currentTick = this.server.getTickCount();
        if (currentTick == this.lastDrivenServerTick) {
            return;
        }
        this.lastDrivenServerTick = currentTick;
        // 角色已死亡或濒死时不施加移动输入，只保留原版 doTick 完成死亡倒地与状态维护。
        if (this.isDeadOrDying()) {
            clearActiveMovementState();
            this.doTick();
            return;
        }
        // 角色躺床睡觉时清零移动输入与潜行/跳跃，避免把睡在床上的角色移开打断睡觉，
        // 仍保留原版 doTick 推进睡眠刻计数与跳夜结算。
        if (this.isSleeping()) {
            clearActiveMovementState();
            this.doTick();
            this.connection.resetPosition();
            return;
        }
        ServerBotMoveInput.Frame frame = this.moveInput.consumeTick(this.getYRot(), this.getXRot());
        applyInputFrame(frame);
        applyPendingMotion();
        double prevX = this.getX();
        double prevY = this.getY();
        double prevZ = this.getZ();
        this.xo = prevX;
        this.yo = prevY;
        this.zo = prevZ;
        // 主动驱动原版 Player.tick -> LivingEntity.aiStep -> ServerPlayer.travel（含重力、碰撞、游泳、爬梯与饥饿消耗）。
        this.doTick();
        double dx = this.getX() - prevX;
        double dy = this.getY() - prevY;
        double dz = this.getZ() - prevZ;
        // 原版 ServerPlayer.checkFallDamage 为空操作，必须显式调用 doCheckFallDamage 结算摔落伤害与落地粒子。
        this.doCheckFallDamage(dx, dy, dz, this.onGround());
        this.setKnownMovement(new Vec3(dx, dy, dz));
        if (dx * dx + dy * dy + dz * dz > MOVEMENT_EPSILON_SQ || frame.hasRotationTarget()) {
            this.hasImpulse = true;
        }
        this.serverLevel().getChunkSource().move(this);
        this.connection.resetPosition();
    }

    /** 暂存下发给本角色的速度包（如受击击退与外部推力），等下一刻物理推进前生效。 */
    public void queueClientboundMotion(double velocityX, double velocityY, double velocityZ) {
        if (!Double.isFinite(velocityX) || !Double.isFinite(velocityY) || !Double.isFinite(velocityZ)) {
            return;
        }
        if (this.isRemoved() || this.isDeadOrDying() || this.isSleeping()) {
            return;
        }
        // 客户端收到 SetEntityMotion 时直接以新速度覆盖当前初速度，这里保留同一语义。
        this.pendingClientboundMotion = new Vec3(velocityX, velocityY, velocityZ);
    }

    /** 累计下发给本角色的爆炸冲量；同刻内多次爆炸会逐次叠加并在下一刻物理步统一作用。 */
    public void queueExplosionImpulse(double impulseX, double impulseY, double impulseZ) {
        if (!Double.isFinite(impulseX) || !Double.isFinite(impulseY) || !Double.isFinite(impulseZ)) {
            return;
        }
        if (this.isRemoved() || this.isDeadOrDying() || this.isSleeping()) {
            return;
        }
        if (impulseX == 0.0 && impulseY == 0.0 && impulseZ == 0.0) {
            return;
        }
        Vec3 impulse = new Vec3(impulseX, impulseY, impulseZ);
        this.pendingExplosionImpulse =
                this.pendingExplosionImpulse == null ? impulse : this.pendingExplosionImpulse.add(impulse);
    }

    /**
     * 合成速度包与爆炸冲量后的下一帧初速度纯函数：
     * 有速度包时以速度包作基准，否则沿用当前速度，再叠加爆炸瞬时冲量。
     */
    static Vec3 resolvePendingVelocity(
            Vec3 currentVelocity, @Nullable Vec3 pendingMotion, @Nullable Vec3 pendingExplosion) {
        Vec3 base = pendingMotion != null ? pendingMotion : currentVelocity;
        return pendingExplosion != null ? base.add(pendingExplosion) : base;
    }

    private void applyPendingMotion() {
        Vec3 pendingMotion = this.pendingClientboundMotion;
        Vec3 pendingExplosion = this.pendingExplosionImpulse;
        clearPendingMotion();
        if (pendingMotion == null && pendingExplosion == null) {
            return;
        }
        // 在 doTick 跑重力和碰撞前把击退与爆炸冲量写进实体速度，让原版 travel 顺着物理规则滑行并受阻挡。
        this.setDeltaMovement(resolvePendingVelocity(this.getDeltaMovement(), pendingMotion, pendingExplosion));
        this.hasImpulse = true;
    }

    private void clearPendingMotion() {
        this.pendingClientboundMotion = null;
        this.pendingExplosionImpulse = null;
    }

    private void clearActiveMovementState() {
        clearPendingMotion();
        this.moveInput.clearMovement();
        this.xxa = 0.0F;
        this.zza = 0.0F;
        this.setJumping(false);
        this.setShiftKeyDown(false);
        this.setSprinting(false);
    }

    private void applyInputFrame(ServerBotMoveInput.Frame frame) {
        if (frame.hasRotationTarget()) {
            this.setYRot(frame.yaw());
            this.setXRot(frame.pitch());
            this.setYHeadRot(frame.yaw());
        } else {
            this.setYHeadRot(this.getYRot());
        }
        this.xxa = frame.strafe();
        this.zza = frame.forward();
        this.setJumping(frame.jumping());
        this.setShiftKeyDown(frame.sneaking());
        this.setSprinting(frame.sprinting());
    }
}
