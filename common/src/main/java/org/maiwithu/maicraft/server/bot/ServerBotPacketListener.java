// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/**
 * 服务端角色的协议监听端：吞掉仅用于客户端画面渲染的下行网络包，
 * 同时拦截系统聊天、玩家聊天与动作栏提示三类反馈包并回调给监听器，
 * 让纯服务端模式下的角色同样能收到聊天消息与原版/模组的拒绝提示语。
 */
public class ServerBotPacketListener extends ServerGamePacketListenerImpl {

    /**
     * 服务端角色消息反馈接收口：按包类型接收系统聊天、玩家聊天与动作栏提示。
     */
    public interface FeedbackSink {
        /** 收到系统聊天包；overlay 为 true 时表示显示在动作栏的系统提示（如不能在此时睡觉）。 */
        default void onSystemChat(Component content, boolean overlay) {}

        /**
         * 收到其他玩家或角色发出的玩家聊天包；chatType 是包上带的消息类型（公屏、收到的私聊等），
         * 接收方据此分出别人发给角色的 /msg 私聊，包没带类型时为 null。
         */
        default void onPlayerChat(UUID sender, Component content, @Nullable ChatType.Bound chatType) {}

        /** 收到独立的动作栏标题提示包。 */
        default void onActionBar(Component text) {}

        /** 收到视野内新实体加入包（用于记录掉落物与箭矢出生序号与物品类型）。 */
        default void onEntityAdded(int entityId) {}

        /** 收到实体同步包（用于在掉落物物品栈延迟同步时刷新缓存）。 */
        default void onEntitySynced(int entityId) {}

        /** 收到掉落物或箭矢拾取确认包（用于准确确认是否是本服务端角色拾入背包）。 */
        default void onTakeItemEntity(ClientboundTakeItemEntityPacket packet) {}

        /** 收到其他实体的挥手动画广播包（仅传出主手 0 与副手 3 动作）。 */
        default void onEntitySwing(int entityId, boolean mainHand) {}

        /** 收到方块挖掘破坏进度包，供肢体动作观察区分挖矿与打招呼挥手。 */
        default void onBlockDestruction(int entityId, BlockPos pos, int progress) {}

        /** 收到实体伤害事件包，供挨打记忆与肢体交互观察对齐客户端视角口径。 */
        default void onEntityDamageEvent(ClientboundDamageEventPacket packet) {}
    }

    /** 服务端角色位移速度接收口：把客户端速度包与爆炸冲量转交服务端角色在下一次物理步前生效。 */
    public interface MotionSink {
        /** 收到实体线性速度更新包；协议单位为方块每刻。 */
        default void onEntityMotion(int entityId, double velocityX, double velocityY, double velocityZ) {}

        /** 收到爆炸包附带的瞬时击退冲量。 */
        default void onExplosionImpulse(double impulseX, double impulseY, double impulseZ) {}
    }

    /** 什么都不做的默认空监听器，避免未挂接事件系统时产生空判断分支。 */
    public static final FeedbackSink NO_OP_FEEDBACK = new FeedbackSink() {};

    private volatile FeedbackSink feedbackSink;
    private volatile @Nullable Consumer<Component> onDisconnectRequested;
    private volatile boolean disconnected;

    /** 为指定服务端角色创建监听端，并立即绑定其当前的反馈监听器。 */
    public ServerBotPacketListener(MinecraftServer server, Connection connection,
                                   ServerBotPlayer player, CommonListenerCookie cookie) {
        super(server, connection, player, cookie);
        this.feedbackSink = player.feedbackSink();
    }

    /** 替换消息反馈监听器；传入 null 时回退到空监听器。 */
    public void setFeedbackSink(@Nullable FeedbackSink sink) {
        this.feedbackSink = sink == null ? NO_OP_FEEDBACK : sink;
    }

    /** 登记被动断开时的收尾回调（例如被管理员 /kick 或服务器关闭触发断开）。 */
    public void setOnDisconnectRequested(@Nullable Consumer<Component> callback) {
        this.onDisconnectRequested = callback;
    }

    /**
     * 按下行包类型分发聊天与动作栏反馈；无关渲染包直接返回 false 供调用方吞掉。
     * 拆为纯静态分派方法，便于离线单元测试直接验证三类包的拦截语义。
     */
    public static boolean dispatchFeedback(@Nullable Packet<?> packet, @Nullable FeedbackSink sink) {
        if (packet == null || sink == null) {
            return false;
        }
        // 原版实体入视野配对（新增实体与初始实体数据）打包在 ClientboundBundlePacket 中下发，逐条拆包分发。
        if (packet instanceof ClientboundBundlePacket bundle) {
            boolean handled = false;
            for (Packet<?> sub : bundle.subPackets()) {
                handled |= dispatchFeedback(sub, sink);
            }
            return handled;
        }
        // 系统消息与大部分原版拒绝提示（如床边有怪、不能在此时睡觉）走 ClientboundSystemChatPacket。
        if (packet instanceof ClientboundSystemChatPacket systemChat) {
            sink.onSystemChat(systemChat.content(), systemChat.overlay());
            return true;
        }
        // 玩家聊天优先取未签名装饰文本，没有时回退到签名正文里的原始字符串。
        if (packet instanceof ClientboundPlayerChatPacket playerChat) {
            Component text = playerChat.unsignedContent();
            if (text == null) {
                text = Component.literal(playerChat.body().content());
            }
            sink.onPlayerChat(playerChat.sender(), text, playerChat.chatType());
            return true;
        }
        // 独立的动作栏提示（如 /title actionbar 或模组提示条）单独回调。
        if (packet instanceof ClientboundSetActionBarTextPacket actionBar) {
            sink.onActionBar(actionBar.text());
            return true;
        }
        // 新实体加入与实体数据同步：用于追踪服务端角色周围新生成的掉落物与箭矢。
        if (packet instanceof ClientboundAddEntityPacket addEntity) {
            sink.onEntityAdded(addEntity.getId());
            return true;
        }
        if (packet instanceof ClientboundSetEntityDataPacket entitySync) {
            sink.onEntitySynced(entitySync.id());
            return true;
        }
        // 拾取掉落物或箭矢广播包：与客户端拾取确认保持同一口径，区分自己捡到与别人捡走。
        if (packet instanceof ClientboundTakeItemEntityPacket takeItem) {
            sink.onTakeItemEntity(takeItem);
            return true;
        }
        // 实体挥手动画包：只转发主手与副手挥手，给肢体语言观察分辨挥手与日常交互。
        if (packet instanceof ClientboundAnimatePacket animate) {
            int action = animate.getAction();
            if (action == ClientboundAnimatePacket.SWING_MAIN_HAND
                    || action == ClientboundAnimatePacket.SWING_OFF_HAND) {
                sink.onEntitySwing(animate.getId(), action == ClientboundAnimatePacket.SWING_MAIN_HAND);
                return true;
            }
            return false;
        }
        // 方块破坏进度包：记录周边玩家正在挖哪一格，排除挖方块连带的挥手动作。
        if (packet instanceof ClientboundBlockDestructionPacket destruction) {
            sink.onBlockDestruction(destruction.getId(), destruction.getPos(), destruction.getProgress());
            return true;
        }
        // 伤害事件包：转交自我受击与周边实体命中观察。
        if (packet instanceof ClientboundDamageEventPacket damageEvent) {
            sink.onEntityDamageEvent(damageEvent);
            return true;
        }
        return false;
    }

    /** 按下行包类型分发实体速度更新与爆炸击退冲量；组合包逐条拆开处理。 */
    public static boolean dispatchMotion(@Nullable Packet<?> packet, @Nullable MotionSink sink) {
        if (packet == null || sink == null) {
            return false;
        }
        if (packet instanceof ClientboundBundlePacket bundle) {
            boolean handled = false;
            for (Packet<?> sub : bundle.subPackets()) {
                handled |= dispatchMotion(sub, sink);
            }
            return handled;
        }
        if (packet instanceof ClientboundSetEntityMotionPacket motion) {
            sink.onEntityMotion(motion.getId(), motion.getXa(), motion.getYa(), motion.getZa());
            return true;
        }
        if (packet instanceof ClientboundExplodePacket explode) {
            sink.onExplosionImpulse(explode.getKnockbackX(), explode.getKnockbackY(), explode.getKnockbackZ());
            return true;
        }
        return false;
    }

    /** 拦截下行包：确认区块批次、分发聊天/动作栏/掉落物反馈，其余渲染同步包安全吞掉。 */
    @Override
    public void send(Packet<?> packet) {
        interceptOutbound(packet);
    }

    /** 拦截带发送回调的下行包：确认区块批次、分发聊天/动作栏/掉落物反馈，其余渲染包安全吞掉。 */
    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener) {
        interceptOutbound(packet);
    }

    private void interceptOutbound(Packet<?> packet) {
        // 环回连接无真实客户端回发区块确认包：收到批次结束包时立即回写 chunkSender，
        // 防止服务端角色移动或传送后新区块永久滞留待发队列，导致实体配对与掉落拾取包无法送达。
        if (packet instanceof ClientboundChunkBatchFinishedPacket) {
            this.chunkSender.onChunkBatchReceivedByClient(PlayerChunkSender.MAX_CHUNKS_PER_TICK);
            return;
        }
        if (this.player instanceof ServerBotPlayer bot) {
            dispatchMotion(packet, motionSinkFor(bot));
        }
        dispatchFeedback(packet, this.feedbackSink);
    }

    private static MotionSink motionSinkFor(ServerBotPlayer bot) {
        int botEntityId = bot.getId();
        return new MotionSink() {
            @Override
            public void onEntityMotion(int entityId, double velocityX, double velocityY, double velocityZ) {
                if (entityId == botEntityId) {
                    bot.queueClientboundMotion(velocityX, velocityY, velocityZ);
                }
            }

            @Override
            public void onExplosionImpulse(double impulseX, double impulseY, double impulseZ) {
                bot.queueExplosionImpulse(impulseX, impulseY, impulseZ);
            }
        };
    }

    /** 服务端角色不经客户端连接保活超时与防飞行计时踢人，每刻只同步基础位置基线。 */
    @Override
    public void tick() {
        resetPosition();
    }

    /** 服务端主动要求踢出或停服断开时，关闭环回连接并通知名册收尾。 */
    @Override
    public void disconnect(Component reason) {
        disconnect(new DisconnectionDetails(Objects.requireNonNull(reason, "reason")));
    }

    /** 同步标记断开并触发回调，不等待网络写出完成。 */
    @Override
    public void disconnect(DisconnectionDetails details) {
        if (this.disconnected) {
            return;
        }
        this.disconnected = true;
        this.connection.disconnect(details);
        Consumer<Component> callback = this.onDisconnectRequested;
        if (callback != null) {
            callback.accept(details.reason());
        }
    }

    @Override
    public boolean isAcceptingMessages() {
        return !this.disconnected && this.connection.isConnected();
    }

    /** 主动关闭底层的环回连接，不触发被动踢出回调，用于正常下线与原子交接收尾。 */
    public void closeLoopback() {
        this.disconnected = true;
        this.connection.disconnect(Component.literal("server_bot_offline"));
    }
}
