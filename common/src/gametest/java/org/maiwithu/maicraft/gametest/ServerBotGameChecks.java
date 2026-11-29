// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import com.mojang.authlib.GameProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.maiwithu.maicraft.server.bot.ServerBotConnection;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;
import org.maiwithu.maicraft.server.bot.ServerBotState;

/**
 * 服务端角色本体、物理移动、存档落盘与真人登录原子交接的游戏内核对场景。
 * 核对动作在 common 的 gametest 源集里由各加载器薄入口调用，直接驱动真实服务端世界与 PlayerList。
 */
public final class ServerBotGameChecks {

    private ServerBotGameChecks() {}

    /**
     * 服务端角色上线进入 PlayerList、受独立视距上限约束、拦截系统与动作栏提示，
     * 温和下线后从 PlayerList 移出并回到 OFFLINE。
     */
    public static void botSpawnsIntoPlayerListAndInterceptsFeedback(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        UUID botId = UUID.randomUUID();
        GameProfile profile = new GameProfile(botId, "BotSpawnCheck");
        List<String> captured = new ArrayList<>();
        ServerBotPacketListener.FeedbackSink sink = new ServerBotPacketListener.FeedbackSink() {
            @Override
            public void onSystemChat(Component content, boolean overlay) {
                captured.add((overlay ? "overlay:" : "system:") + content.getString());
            }

            @Override
            public void onActionBar(Component text) {
                captured.add("actionbar:" + text.getString());
            }
        };

        int requestedDistance = 4;
        ServerBotRoster.WakeResult wake = roster.wake(profile,
                new ServerBotRoster.WakeOptions(requestedDistance, sink));
        if (!wake.spawned() || wake.bot() == null) {
            helper.fail("服务端角色唤醒失败：" + wake.message());
            return;
        }
        ServerBotPlayer bot = wake.bot();
        if (server.getPlayerList().getPlayer(botId) != bot) {
            helper.fail("服务端角色上线后未进入 PlayerList");
            return;
        }
        if (roster.stateOf(botId) != ServerBotState.SERVER_BOT_ONLINE) {
            helper.fail("上线后状态应为 SERVER_BOT_ONLINE，实际：" + roster.stateOf(botId));
            return;
        }
        if (!(bot.connection instanceof ServerBotPacketListener)) {
            helper.fail("服务端角色应使用 ServerBotPacketListener，实际：" + bot.connection);
            return;
        }
        int expectedDistance = Math.min(requestedDistance, Math.max(2, server.getPlayerList().getViewDistance()));
        if (bot.requestedViewDistance() != expectedDistance) {
            helper.fail("独立区块视距上限未生效：期望 " + expectedDistance + "，实际 " + bot.requestedViewDistance());
            return;
        }
        // 发送系统聊天、动作栏系统提示与独立动作栏包，验证环回监听端准确回调。
        bot.sendSystemMessage(Component.literal("系统提示测试"), false);
        bot.displayClientMessage(Component.literal("床边有怪物"), true);
        bot.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("动作栏测试")));
        if (!captured.contains("system:系统提示测试")
                || !captured.contains("overlay:床边有怪物")
                || !captured.contains("actionbar:动作栏测试")) {
            helper.fail("反馈包拦截不完整，实际收到：" + captured);
            return;
        }
        ServerBotRoster.SleepResult slept = roster.sleep(botId, ServerBotRoster.SleepMode.GRACEFUL, "test_done");
        if (!slept.slept() || roster.stateOf(botId) != ServerBotState.OFFLINE) {
            helper.fail("下线后应回到 OFFLINE，实际：" + slept);
            return;
        }
        if (server.getPlayerList().getPlayer(botId) != null) {
            helper.fail("下线后服务端角色仍残留在 PlayerList");
            return;
        }
        helper.succeed();
    }

    /**
     * 服务端角色在空中出生后受重力自然落到测试区地板，并在持续前移输入与目标朝向下产生真实位移与平滑转头。
     */
    public static void botMovesWithServerPhysicsAndLandsOnFloor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        // 铺满整个测试区底面地板，避免角色沿 45 度方向移动时走出平台边缘。
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
            }
        }
        UUID botId = UUID.randomUUID();
        ServerBotRoster.WakeResult wake = roster.wake(new GameProfile(botId, "BotPhysics"));
        if (!wake.spawned() || wake.bot() == null) {
            helper.fail("物理测试唤醒服务端角色失败：" + wake.message());
            return;
        }
        ServerBotPlayer bot = wake.bot();
        BlockPos startFloor = helper.absolutePos(new BlockPos(6, 2, 2));
        // 放在地板上方 2 格悬空、面向南（yaw=0），目标朝向 +45 度（西南 -X/+Z），从 (6,2) 往西南走始终留在平台内。
        bot.teleportTo(level, startFloor.getX() + 0.5, startFloor.getY() + 2.0, startFloor.getZ() + 0.5, 0.0F, 0.0F);
        bot.setDeltaMovement(0.0, 0.0, 0.0);
        double startX = bot.getX();
        double startY = bot.getY();
        double startZ = bot.getZ();
        bot.moveInput().setLookTarget(45.0F, 10.0F, 10.0F, 5.0F);
        bot.moveInput().setMovement(1.0F, 0.0F, false, false, false, 16);

        helper.runAtTickTime(20, () -> {
            double endX = bot.getX();
            double endY = bot.getY();
            double endZ = bot.getZ();
            boolean landed = bot.onGround();
            float yaw = bot.getYRot();
            roster.sleep(botId, ServerBotRoster.SleepMode.FORCE, "physics_done");
            if (!landed || Math.abs((startY - 2.0) - endY) > 0.1) {
                helper.fail("服务端角色未受重力稳稳落在地板上：startY=" + startY + " endY=" + endY + " onGround=" + landed);
                return;
            }
            if (endZ <= startZ + 0.5 || endX >= startX - 0.3) {
                helper.fail("服务端角色未沿转向后的前移方向产生预期位移：start=(" + startX + "," + startZ
                        + ") end=(" + endX + "," + endZ + ")");
                return;
            }
            if (Math.abs(yaw - 45.0F) > 1.0F) {
                helper.fail("服务端角色平滑转头未收敛到目标朝向 45 度，实际 yaw=" + yaw);
                return;
            }
            helper.succeed();
        });
    }

    /**
     * 同 UUID 真人客户端登录时触发原子交接：先执行交接回调，保存 playerdata 并移出服务端角色，
     * 随后放行真人登录加载到同一坐标与背包物品；真人在线期间拒绝再次唤醒，退服后回到 OFFLINE。
     */
    public static void realPlayerLoginAtomicallyHandoversAndKeepsArchive(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
            }
        }
        UUID sharedUuid = UUID.randomUUID();
        GameProfile sharedProfile = new GameProfile(sharedUuid, "SharedHero");
        AtomicInteger handoverCount = new AtomicInteger();
        ServerBotRoster.HandoverHook hook = (id, bot) -> {
            if (sharedUuid.equals(id)) {
                handoverCount.incrementAndGet();
            }
        };
        roster.addHandoverHook(hook);
        try {
            ServerBotRoster.WakeResult wake = roster.wake(sharedProfile);
            if (!wake.spawned() || wake.bot() == null) {
                helper.fail("交接测试唤醒服务端角色失败：" + wake.message());
                return;
            }
            ServerBotPlayer bot = wake.bot();
            BlockPos stand = helper.absolutePos(new BlockPos(4, 2, 4));
            double expectedX = stand.getX() + 0.5;
            double expectedY = stand.getY();
            double expectedZ = stand.getZ() + 0.5;
            bot.teleportTo(level, expectedX, expectedY, expectedZ, 90.0F, 0.0F);
            bot.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));

            ServerPlayer realPlayer = new ServerPlayer(server, level, sharedProfile, ClientInformation.createDefault());
            ServerBotConnection realConnection = new ServerBotConnection();
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(sharedProfile, false);
            server.getPlayerList().placeNewPlayer(realConnection, realPlayer, cookie);

            try {
                if (!verifyHandoverState(helper, server, roster, sharedProfile, handoverCount.get(),
                        bot, realPlayer, expectedX, expectedZ)) {
                    return;
                }
            } finally {
                server.getPlayerList().remove(realPlayer);
                realConnection.disconnect(Component.literal("test_cleanup"));
            }
            if (roster.stateOf(sharedUuid) != ServerBotState.OFFLINE) {
                helper.fail("真人退服后状态应回到 OFFLINE，实际：" + roster.stateOf(sharedUuid));
                return;
            }
            helper.succeed();
        } finally {
            roster.removeHandoverHook(hook);
        }
    }

    private static boolean verifyHandoverState(GameTestHelper helper, MinecraftServer server, ServerBotRoster roster,
                                               GameProfile sharedProfile, int handoverCount, ServerBotPlayer oldBot,
                                               ServerPlayer realPlayer, double expectedX, double expectedZ) {
        UUID sharedUuid = sharedProfile.getId();
        if (handoverCount != 1) {
            helper.fail("真人登录前应触发一次交接回调，实际触发 " + handoverCount + " 次");
            return false;
        }
        if (server.getPlayerList().getPlayer(sharedUuid) != realPlayer) {
            helper.fail("交接后 PlayerList 中的同 UUID 玩家应为真人实例");
            return false;
        }
        if (!oldBot.isRemoved()) {
            helper.fail("交接后旧服务端角色应已被移出世界");
            return false;
        }
        if (roster.stateOf(sharedUuid) != ServerBotState.CLIENT_ONLINE) {
            helper.fail("真人上线后状态应为 CLIENT_ONLINE，实际：" + roster.stateOf(sharedUuid));
            return false;
        }
        ItemStack slotZero = realPlayer.getInventory().getItem(0);
        if (!slotZero.is(Items.DIAMOND) || slotZero.getCount() != 3) {
            helper.fail("真人上线未继承服务端角色落盘的背包物品，实际槽 0：" + slotZero);
            return false;
        }
        if (Math.abs(realPlayer.getX() - expectedX) > 0.5 || Math.abs(realPlayer.getZ() - expectedZ) > 0.5) {
            helper.fail("真人上线坐标未继承交接前位置：期望(" + expectedX + "," + expectedZ
                    + ") 实际(" + realPlayer.getX() + "," + realPlayer.getZ() + ")");
            return false;
        }
        // 真人在线期间再次唤醒必须拒绝。
        ServerBotRoster.WakeResult blocked = roster.wake(sharedProfile);
        if (blocked.status() != ServerBotRoster.WakeStatus.CLIENT_ONLINE) {
            helper.fail("真人在线期间唤醒应返回 CLIENT_ONLINE 冲突，实际：" + blocked.status());
            return false;
        }
        return true;
    }
}
