// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import io.netty.buffer.Unpooled;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.ChatTypeDecoration;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FilterMask;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.SignedMessageBody;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务端角色协议监听端与环回连接的离线测试：验证系统聊天、玩家聊天与动作栏三类下行包的拦截分派，
 * 以及无关渲染/保活包与环回连接关闭的安全吞掉行为。
 */
class ServerBotPacketListenerTest {

    /** 构造聊天过滤掩码会触发原版组件与注册表静态初始化，单独运行本测试类前先完成引导。 */
    @BeforeAll
    static void bootRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * 消息类型键挂着"收到的私聊"这个原版编号的绑定类型：聊天类型在离线测试里拿不到真注册表，
     * 用独立 Holder 挂上同一个键，生产代码按键认私聊。
     */
    static ChatType.Bound msgCommandIncoming() {
        Holder.Reference<ChatType> holder = Holder.Reference.createStandAlone(
                new HolderOwner<ChatType>() {}, ChatType.MSG_COMMAND_INCOMING);
        return new ChatType.Bound(holder, Component.literal("Alex"), Optional.empty());
    }

    @Test
    void dispatchesSystemChatPlayerChatAndActionBarPackets() {
        List<String> received = new ArrayList<>();
        List<ChatType.Bound> chatTypes = new ArrayList<>();
        ChatType.Bound privateType = msgCommandIncoming();
        ServerBotPacketListener.FeedbackSink sink = new ServerBotPacketListener.FeedbackSink() {
            @Override
            public void onSystemChat(Component content, boolean overlay) {
                received.add((overlay ? "overlay:" : "system:") + content.getString());
            }

            @Override
            public void onPlayerChat(UUID sender, Component content, ChatType.Bound chatType) {
                received.add("player:" + sender + ":" + content.getString());
                chatTypes.add(chatType);
            }

            @Override
            public void onActionBar(Component text) {
                received.add("actionbar:" + text.getString());
            }
        };

        assertTrue(ServerBotPacketListener.dispatchFeedback(
                new ClientboundSystemChatPacket(Component.literal("世界公告"), false), sink));
        assertTrue(ServerBotPacketListener.dispatchFeedback(
                new ClientboundSystemChatPacket(Component.literal("你只能在夜间或雷暴中入眠"), true), sink));

        UUID alice = UUID.fromString("11111111-1111-1111-1111-111111111111");
        SignedMessageBody.Packed signed = new SignedMessageBody.Packed(
                "原始签名正文", Instant.EPOCH, 0L, LastSeenMessages.Packed.EMPTY);
        // 有未签名装饰文本时优先回传未签名内容；包上带的消息类型原样转发给接收方。
        assertTrue(ServerBotPacketListener.dispatchFeedback(
                new ClientboundPlayerChatPacket(alice, 0, null, signed,
                        Component.literal("装饰后的玩家聊天"), FilterMask.PASS_THROUGH, privateType), sink));
        // 未签名内容为空时回退到签名正文里的原始文本。
        assertTrue(ServerBotPacketListener.dispatchFeedback(
                new ClientboundPlayerChatPacket(alice, 1, null, signed,
                        null, FilterMask.PASS_THROUGH, null), sink));

        assertTrue(ServerBotPacketListener.dispatchFeedback(
                new ClientboundSetActionBarTextPacket(Component.literal("动作栏拒绝提示")), sink));

        // 无关下行包返回 false 并被安全吞掉，不触发任何回调。
        assertFalse(ServerBotPacketListener.dispatchFeedback(new ClientboundKeepAlivePacket(42L), sink));
        assertFalse(ServerBotPacketListener.dispatchFeedback(null, sink));

        assertEquals(List.of(
                "system:世界公告",
                "overlay:你只能在夜间或雷暴中入眠",
                "player:" + alice + ":装饰后的玩家聊天",
                "player:" + alice + ":原始签名正文",
                "actionbar:动作栏拒绝提示"
        ), received);
        // 包上带的消息类型原样转发：私聊包带"收到的私聊"，没带时给 null。
        assertEquals(Arrays.asList(privateType, null), chatTypes);
        assertTrue(chatTypes.get(0).chatType().is(ChatType.MSG_COMMAND_INCOMING));
    }

    @Test
    void loopbackConnectionSwallowsOutboundPacketsAndClosesSafely() {
        ServerBotConnection connection = new ServerBotConnection();
        assertTrue(connection.isConnected());
        assertTrue(connection.isMemoryConnection());
        assertFalse(connection.isClosed());
        assertEquals("server-bot", connection.getLoggableAddress(true));

        connection.send(new ClientboundKeepAlivePacket(1L));
        connection.send(new ClientboundKeepAlivePacket(2L), null);
        connection.send(new ClientboundKeepAlivePacket(3L), null, true);
        connection.flushChannel();
        connection.tick();
        connection.setReadOnly();
        connection.handleDisconnection();

        connection.disconnect(Component.literal("normal_sleep"));
        assertTrue(connection.isClosed());
        assertFalse(connection.isConnected());
        // 重复关闭必须幂等且不抛出异常。
        connection.disconnect(Component.literal("second_close"));
        assertTrue(connection.isClosed());
    }

    @Test
    void dispatchesEntitySpawnDataAndTakeItemPacketsForDropConfirmations() {
        List<String> events = new ArrayList<>();
        ServerBotPacketListener.FeedbackSink sink = new ServerBotPacketListener.FeedbackSink() {
            @Override
            public void onEntityAdded(int entityId) {
                events.add("add:" + entityId);
            }

            @Override
            public void onEntitySynced(int entityId) {
                events.add("sync:" + entityId);
            }

            @Override
            public void onTakeItemEntity(ClientboundTakeItemEntityPacket packet) {
                events.add("take:" + packet.getItemId() + ":" + packet.getPlayerId() + ":" + packet.getAmount());
            }
        };

        ClientboundAddEntityPacket addPacket = new ClientboundAddEntityPacket(
                301, UUID.randomUUID(), 1.0, 64.0, 2.0, 0.0F, 0.0F, EntityType.ITEM, 0, Vec3.ZERO, 0.0);
        ClientboundSetEntityDataPacket dataPacket = new ClientboundSetEntityDataPacket(301, List.of());
        ClientboundBundlePacket bundlePacket = new ClientboundBundlePacket(List.of(addPacket, dataPacket));
        ClientboundTakeItemEntityPacket takePacket = new ClientboundTakeItemEntityPacket(301, 42, 3);

        assertTrue(ServerBotPacketListener.dispatchFeedback(bundlePacket, sink));
        assertTrue(ServerBotPacketListener.dispatchFeedback(takePacket, sink));
        assertEquals(List.of("add:301", "sync:301", "take:301:42:3"), events);
    }

    @Test
    void dispatchesMotionExplosionSwingDiggingAndDamagePackets() {
        List<String> motionEvents = new ArrayList<>();
        ServerBotPacketListener.MotionSink motionSink = new ServerBotPacketListener.MotionSink() {
            @Override
            public void onEntityMotion(int entityId, double velocityX, double velocityY, double velocityZ) {
                motionEvents.add(String.format("motion:%d:%.2f:%.2f:%.2f", entityId, velocityX, velocityY, velocityZ));
            }

            @Override
            public void onExplosionImpulse(double impulseX, double impulseY, double impulseZ) {
                motionEvents.add(String.format("explode:%.2f:%.2f:%.2f", impulseX, impulseY, impulseZ));
            }
        };

        ClientboundSetEntityMotionPacket motionPacket =
                new ClientboundSetEntityMotionPacket(42, new Vec3(-0.35, 0.40, 0.25));
        ClientboundExplodePacket explodePacket = new ClientboundExplodePacket(
                10.0, 64.0, 20.0, 3.0F, List.of(), new Vec3(-0.20, 0.50, 0.15),
                Explosion.BlockInteraction.KEEP, ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER,
                SoundEvents.GENERIC_EXPLODE);
        assertTrue(ServerBotPacketListener.dispatchMotion(
                new ClientboundBundlePacket(List.of(motionPacket, explodePacket)), motionSink));
        assertFalse(ServerBotPacketListener.dispatchMotion(new ClientboundKeepAlivePacket(9L), motionSink));
        assertFalse(ServerBotPacketListener.dispatchMotion(null, motionSink));
        assertEquals(List.of("motion:42:-0.35:0.40:0.25", "explode:-0.20:0.50:0.15"), motionEvents);

        List<String> feedbackEvents = new ArrayList<>();
        ServerBotPacketListener.FeedbackSink feedbackSink = new ServerBotPacketListener.FeedbackSink() {
            @Override
            public void onEntitySwing(int entityId, boolean mainHand) {
                feedbackEvents.add("swing:" + entityId + ":" + mainHand);
            }

            @Override
            public void onBlockDestruction(int entityId, BlockPos pos, int progress) {
                feedbackEvents.add("dig:" + entityId + ":" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ":" + progress);
            }

            @Override
            public void onEntityDamageEvent(ClientboundDamageEventPacket packet) {
                feedbackEvents.add("damage:" + packet.entityId());
            }
        };

        ClientboundAnimatePacket mainSwing = decodeAnimate(77, ClientboundAnimatePacket.SWING_MAIN_HAND);
        ClientboundAnimatePacket offSwing = decodeAnimate(78, ClientboundAnimatePacket.SWING_OFF_HAND);
        ClientboundAnimatePacket wakeUp = decodeAnimate(79, ClientboundAnimatePacket.WAKE_UP);
        ClientboundBlockDestructionPacket digPacket =
                new ClientboundBlockDestructionPacket(77, new BlockPos(3, 64, -2), 6);
        ClientboundDamageEventPacket damagePacket = new ClientboundDamageEventPacket(
                77, Holder.direct(new DamageType("mob_attack", 0.1F)), 12, 12, Optional.empty());

        assertTrue(ServerBotPacketListener.dispatchFeedback(mainSwing, feedbackSink));
        assertTrue(ServerBotPacketListener.dispatchFeedback(offSwing, feedbackSink));
        assertFalse(ServerBotPacketListener.dispatchFeedback(wakeUp, feedbackSink));
        assertTrue(ServerBotPacketListener.dispatchFeedback(digPacket, feedbackSink));
        assertTrue(ServerBotPacketListener.dispatchFeedback(damagePacket, feedbackSink));
        assertEquals(List.of("swing:77:true", "swing:78:false", "dig:77:3,64,-2:6", "damage:77"), feedbackEvents);
    }

    private static ClientboundAnimatePacket decodeAnimate(int entityId, int action) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeVarInt(entityId);
        buffer.writeByte(action);
        return ClientboundAnimatePacket.STREAM_CODEC.decode(buffer);
    }
}
