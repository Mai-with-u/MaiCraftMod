// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.game.interaction.AttackCharge;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.LeftoverScreens;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.player.ServerBotPlayerContext;
import org.maiwithu.maicraft.game.player.StandingFacing;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;

/**
 * 纯服务端模式阶段 2 双端解耦与物理/交互/掉落确认的游戏内真实核对场景：
 * 验证持续挖掘（含 BlockDigger 与裂纹/耐久结算）、近战攻击冷却、掉落物生成与整堆拾取确认、
 * 右键开门、躺床物理安全、梯子攀爬与水中上浮。
 */
public final class ServerBotStageTwoGameChecks {

    private ServerBotStageTwoGameChecks() {}

    /**
     * 验证服务端持续挖掘（NativeBlockBreaking + BlockDigger + ServerBotInteractionSender）、
     * 不可破坏方块拒绝、掉落物生成与整堆拾取确认、近战攻击冷却与 LeftoverScreens 服务端安全。
     */
    public static void botBreaksBlockAttacksEntityAndConfirmsDrops(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        fillFloor(helper);

        DropConfirmations drops = new DropConfirmations();
        AtomicReference<ServerBotPlayer> botRef = new AtomicReference<>();
        ServerBotPacketListener.FeedbackSink sink = dropFeedbackSink(botRef, drops);

        UUID botId = UUID.randomUUID();
        ServerBotRoster.WakeResult wake = roster.wake(
                new GameProfile(botId, "BotDigDrop"), new ServerBotRoster.WakeOptions(4, sink));
        if (!wake.spawned() || wake.bot() == null) {
            helper.fail("唤醒服务端角色失败：" + wake.message());
            return;
        }
        ServerBotPlayer bot = wake.bot();
        botRef.set(bot);
        // GameTest 默认创造模式，切回生存模式才能验证基岩拒绝、多刻进度挖掘与工具耐久消耗。
        bot.setGameMode(GameType.SURVIVAL);

        BlockPos standPos = helper.absolutePos(new BlockPos(4, 2, 4));
        BlockPos digTarget = helper.absolutePos(new BlockPos(4, 2, 6));
        BlockPos bedrockTarget = helper.absolutePos(new BlockPos(6, 2, 4));
        level.setBlockAndUpdate(digTarget, Blocks.OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(bedrockTarget, Blocks.BEDROCK.defaultBlockState());
        bot.teleportTo(level, standPos.getX() + 0.5, standPos.getY(), standPos.getZ() + 0.5, 0.0F, 0.0F);
        bot.getInventory().setItem(0, new ItemStack(Items.IRON_AXE));
        bot.getInventory().selected = 0;

        ServerBotMenuActions menuActions = new ServerBotMenuActions();
        ServerBotInteractionSender sender = new ServerBotInteractionSender(menuActions);
        PlayerInput input = directBotInput(bot);
        StandingFacing facing = new StandingFacing();
        Object sessionToken = new Object();

        // 先测基岩被拒绝破坏，且 LeftoverScreens 在服务端零客户端类加载。
        ServerBotPlayerContext initCtx = buildContext(bot, level, sessionToken, input, sender, menuActions,
                facing, server.getTickCount() - 20L, server.getTickCount());
        LeftoverScreens.close(initCtx);
        BlockHitResult bedrockHit = new BlockHitResult(Vec3.atCenterOf(bedrockTarget), Direction.WEST, bedrockTarget, false);
        PendingInteraction bedrockBreak = sender.startBreaking(initCtx, bedrockHit, 40);
        initCtx.expire();
        if (bedrockBreak == null || bedrockBreak.status() != PendingInteraction.Status.CONFIRMED_NOT_APPLIED) {
            cleanupBot(roster, botId);
            helper.fail("挖掘基岩应立即返回 CONFIRMED_NOT_APPLIED，实际：" + (bedrockBreak == null ? "null" : bedrockBreak.status()));
            return;
        }

        // 用真实 NativeBlockBreaking + BlockDigger 逐刻挖掉前方木板，验证多刻推进、破坏落盘与斧耐久消耗。
        NativeBlockBreaking breaking = new NativeBlockBreaking(sender, menuActions, DigToolRule.HELD);
        breaking.aimAt(digTarget);
        AtomicInteger stepTick = new AtomicInteger(0);
        runBreakingLoop(helper, level, server, roster, botId, bot, digTarget, drops,
                sessionToken, input, sender, menuActions, facing, breaking, stepTick);
    }

    private static void runBreakingLoop(GameTestHelper helper, ServerLevel level, MinecraftServer server,
                                        ServerBotRoster roster, UUID botId, ServerBotPlayer bot,
                                        BlockPos digTarget, DropConfirmations drops, Object sessionToken,
                                        PlayerInput input, ServerBotInteractionSender sender,
                                        ServerBotMenuActions menuActions, StandingFacing facing,
                                        NativeBlockBreaking breaking, AtomicInteger stepTick) {
        int elapsed = stepTick.incrementAndGet();
        long tick = server.getTickCount();
        ServerBotPlayerContext ctx = buildContext(bot, level, sessionToken, input, sender, menuActions,
                facing, tick - 20L, tick);
        sender.advance(ctx);
        ActionStatus status = breaking.tick(new SimpleTick(tick, ctx));
        ctx.expire();
        if (status instanceof ActionStatus.Failed failed) {
            cleanupBot(roster, botId);
            helper.fail("服务端 NativeBlockBreaking 失败：" + failed.problem().headline());
            return;
        }
        // NativeBlockBreaking 确认挖掉目标方块后返回 ActionStatus.progressed()（Running(true)）。
        if (status instanceof ActionStatus.Running running && running.progressed()
                && level.getBlockState(digTarget).isAir()) {
            if (bot.getMainHandItem().getDamageValue() <= 0) {
                cleanupBot(roster, botId);
                helper.fail("挖掉木板后主手铁斧耐久应真实消耗，实际 damage=" + bot.getMainHandItem().getDamageValue());
                return;
            }
            verifyDropsAndAttack(helper, level, server, roster, botId, bot, drops,
                    sessionToken, input, sender, menuActions, facing);
            return;
        }
        if (elapsed >= 60) {
            cleanupBot(roster, botId);
            helper.fail("60 刻内未能完成服务端持续挖掘，目标状态=" + level.getBlockState(digTarget));
            return;
        }
        helper.runAfterDelay(1, () -> runBreakingLoop(helper, level, server, roster, botId, bot, digTarget,
                drops, sessionToken, input, sender, menuActions, facing, breaking, stepTick));
    }

    private static void verifyDropsAndAttack(GameTestHelper helper, ServerLevel level, MinecraftServer server,
                                             ServerBotRoster roster, UUID botId, ServerBotPlayer bot,
                                             DropConfirmations drops, Object sessionToken, PlayerInput input,
                                             ServerBotInteractionSender sender, ServerBotMenuActions menuActions,
                                             StandingFacing facing) {
        // 生成一叠钻石在脚边，验证服务端整堆拾取时 DropConfirmations 能准确记下出生与拾取数量。
        long dropCursor = drops.cursor(bot);
        ItemEntity diamondDrop = new ItemEntity(level, bot.getX(), bot.getY() + 0.1, bot.getZ(),
                new ItemStack(Items.DIAMOND, 3));
        diamondDrop.setNoPickUpDelay();
        level.addFreshEntity(diamondDrop);
        UUID dropUuid = diamondDrop.getUUID();
        int dropEntityId = diamondDrop.getId();

        // 在角色身旁生成一只猪并准备铁剑，等待几刻让掉落物被原版拾取并充能完毕后进行攻击测试。
        Pig pig = EntityType.PIG.create(level);
        if (pig == null) {
            cleanupBot(roster, botId);
            helper.fail("无法创建测试猪实体");
            return;
        }
        pig.moveTo(bot.getX() + 1.5, bot.getY(), bot.getZ(), 0.0F, 0.0F);
        pig.setNoAi(true);
        level.addFreshEntity(pig);
        float pigInitialHealth = pig.getHealth();
        bot.getInventory().setItem(1, new ItemStack(Items.IRON_SWORD));
        bot.getInventory().selected = 1;

        helper.runAfterDelay(18, () -> {
            try {
                if (!drops.spawnedAfter(bot, dropUuid, dropCursor)) {
                    helper.fail("服务端掉落物生成未被 DropConfirmations 记录");
                    return;
                }
                int picked = drops.pickedUpEntity(bot, dropEntityId, dropCursor);
                if (picked != 3) {
                    helper.fail("服务端整堆拾取确认数量错误：期望 3，实际 " + picked);
                    return;
                }
                // 攻击充能已恢复，攻击猪后应造成掉血且充能归零。
                long tick = server.getTickCount();
                ServerBotPlayerContext attackCtx = buildContext(bot, level, sessionToken, input, sender,
                        menuActions, facing, tick - 20L, tick);
                if (!AttackCharge.ready(attackCtx)) {
                    attackCtx.expire();
                    helper.fail("等待 18 刻后铁剑攻击充能应已就绪，剩余刻数=" + AttackCharge.ticksToReady(attackCtx));
                    return;
                }
                PendingInteraction struck = sender.attack(attackCtx, pig,
                        InteractionConfirmation.entityStruck(bot, pig), 10);
                int cooldownAfter = AttackCharge.ticksToReady(attackCtx);
                attackCtx.expire();
                if (struck == null || struck.status() != PendingInteraction.Status.CONFIRMED_APPLIED) {
                    helper.fail("服务端近战攻击未确认生效：" + (struck == null ? "null" : struck.status()));
                    return;
                }
                if (pig.getHealth() >= pigInitialHealth) {
                    helper.fail("攻击后目标血量未下降：before=" + pigInitialHealth + " after=" + pig.getHealth());
                    return;
                }
                if (cooldownAfter <= 0) {
                    helper.fail("攻击后 AttackCharge 应进入冷却，实际 ticksToReady=" + cooldownAfter);
                    return;
                }
                helper.succeed();
            } finally {
                pig.discard();
                cleanupBot(roster, botId);
            }
        });
    }

    /**
     * 验证右键开门、动作栏拒睡提示经 ClientGameRefusals 读取、躺床状态屏蔽移动输入不打断睡眠，
     * 以及梯子攀爬与水中上浮物理在 ServerBotPlayer.doTick 中正常运转。
     */
    public static void botBedSafetyLadderClimbAndWaterSwim(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        fillFloor(helper);

        AtomicReference<OverlayMessages.Shown> overlayRef = new AtomicReference<>();
        ServerBotPacketListener.FeedbackSink sink = new ServerBotPacketListener.FeedbackSink() {
            @Override public void onSystemChat(Component content, boolean overlay) {
                if (overlay && content != null) {
                    overlayRef.set(new OverlayMessages.Shown(content.getString(), 60));
                }
            }

            @Override public void onActionBar(Component text) {
                if (text != null) {
                    overlayRef.set(new OverlayMessages.Shown(text.getString(), 60));
                }
            }
        };
        ClientGameRefusals refusals = new ClientGameRefusals(
                overlayRef::get, List::of, server::getTickCount, new ChatEventLog());

        UUID botId = UUID.randomUUID();
        ServerBotRoster.WakeResult wake = roster.wake(
                new GameProfile(botId, "BotBedSwim"), new ServerBotRoster.WakeOptions(4, sink));
        if (!wake.spawned() || wake.bot() == null) {
            helper.fail("唤醒物理与床测试角色失败：" + wake.message());
            return;
        }
        ServerBotPlayer bot = wake.bot();
        bot.setGameMode(GameType.SURVIVAL);
        ServerBotMenuActions menuActions = new ServerBotMenuActions();
        ServerBotInteractionSender sender = new ServerBotInteractionSender(menuActions);
        PlayerInput input = directBotInput(bot);
        StandingFacing facing = new StandingFacing();
        Object sessionToken = new Object();

        // 布置关闭的橡木门与一张床，测试右键开门与躺床物理安全。
        BlockPos stand = helper.absolutePos(new BlockPos(3, 2, 3));
        BlockPos doorLow = helper.absolutePos(new BlockPos(3, 2, 5));
        BlockState doorLower = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.SOUTH)
                .setValue(DoorBlock.OPEN, false)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
        level.setBlockAndUpdate(doorLow, doorLower);
        level.setBlockAndUpdate(doorLow.above(), doorLower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));

        BlockPos bedFoot = helper.absolutePos(new BlockPos(5, 2, 3));
        BlockPos bedHead = bedFoot.east();
        BlockState bedBase = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
        level.setBlockAndUpdate(bedFoot, bedBase.setValue(BedBlock.PART, BedPart.FOOT));
        level.setBlockAndUpdate(bedHead, bedBase.setValue(BedBlock.PART, BedPart.HEAD));

        bot.teleportTo(level, stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0.0F, 0.0F);
        ServerBotPlayerContext doorCtx = buildContext(bot, level, sessionToken, input, sender, menuActions,
                facing, server.getTickCount() - 10L, server.getTickCount());
        BlockHitResult doorHit = new BlockHitResult(Vec3.atCenterOf(doorLow), Direction.NORTH, doorLow, false);
        PendingInteraction opened = sender.useBlock(doorCtx, InteractionHand.MAIN_HAND, doorHit,
                InteractionConfirmation.blockChanged(doorLow, doorLower), 10);
        doorCtx.expire();
        if (opened == null || opened.status() != PendingInteraction.Status.CONFIRMED_APPLIED
                || !level.getBlockState(doorLow).getValue(DoorBlock.OPEN)) {
            cleanupBot(roster, botId);
            helper.fail("右键开门未生效，门状态=" + level.getBlockState(doorLow));
            return;
        }

        // 白天右键床触发动作栏拒睡提示，验证经 ClientGameRefusals 可读且以 CONFIRMED_NOT_APPLIED 立即收场。
        if (level.isDay()) {
            ServerBotPlayerContext bedCtx = buildContext(bot, level, sessionToken, input, sender, menuActions,
                    facing, server.getTickCount() - 10L, server.getTickCount() + 1L);
            BlockHitResult bedHit = new BlockHitResult(Vec3.atCenterOf(bedHead), Direction.UP, bedHead, false);
            PendingInteraction refusedBed = sender.useBlock(bedCtx, InteractionHand.MAIN_HAND, bedHit,
                    ctx -> refusals.shownMessage() != null
                            ? InteractionConfirmation.Outcome.NOT_APPLIED
                            : InteractionConfirmation.Outcome.PENDING, 1);
            bedCtx.expire();
            if (refusedBed == null || refusedBed.status() != PendingInteraction.Status.CONFIRMED_NOT_APPLIED
                    || refusals.shownMessage() == null || refusals.shownMessage().text().isBlank()) {
                cleanupBot(roster, botId);
                helper.fail("白天右键床应通过动作栏收到拒睡提示并返回 CONFIRMED_NOT_APPLIED");
                return;
            }
        }

        // 切至夜晚并等待 1 刻让 ServerLevel.updateSkyBrightness 更新 skyDarken，再通过真实 useBlock 右键床躺下。
        long savedDayTime = level.getDayTime();
        level.setDayTime(14000L);
        BlockPos besideBed = helper.absolutePos(new BlockPos(4, 2, 3));
        bot.teleportTo(level, besideBed.getX() + 0.5, besideBed.getY(), besideBed.getZ() + 0.5, 0.0F, 0.0F);
        helper.runAfterDelay(1, () -> {
            ServerBotPlayerContext sleepCtx = buildContext(bot, level, sessionToken, input, sender, menuActions,
                    facing, server.getTickCount() - 10L, server.getTickCount());
            BlockHitResult nightBedHit = new BlockHitResult(Vec3.atCenterOf(bedHead), Direction.UP, bedHead, false);
            PendingInteraction slept = sender.useBlock(sleepCtx, InteractionHand.MAIN_HAND, nightBedHit,
                    ctx -> ctx.player().isSleeping()
                            ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING, 10);
            sleepCtx.expire();
            if (slept == null || slept.status() != PendingInteraction.Status.CONFIRMED_APPLIED || !bot.isSleeping()) {
                level.setDayTime(savedDayTime);
                cleanupBot(roster, botId);
                helper.fail("夜晚右键床未能真实进入睡眠状态：" + (slept == null ? "null" : slept.status())
                        + " isDay=" + level.isDay() + " overlay=" + refusals.latestMessage());
                return;
            }
            bot.moveInput().setMovement(1.0F, 0.0F, true, true, true, 8);
            helper.runAfterDelay(5, () -> {
                if (!bot.isSleeping() || bot.getSleepTimer() < 3) {
                    level.setDayTime(savedDayTime);
                    cleanupBot(roster, botId);
                    helper.fail("躺床状态下收到移动输入不应打断睡眠且应继续推进睡眠刻，isSleeping="
                            + bot.isSleeping() + " sleepTimer=" + bot.getSleepTimer());
                    return;
                }
                // 起床后恢复测试世界时间，转入水中上浮与梯子攀爬核对。
                ServerBotPlayerContext wakeCtx = buildContext(bot, level, sessionToken, input, sender, menuActions,
                        facing, server.getTickCount() - 10L, server.getTickCount());
                sender.wakeFromBed(wakeCtx, ctx -> ctx.player().isSleeping()
                        ? InteractionConfirmation.Outcome.PENDING : InteractionConfirmation.Outcome.APPLIED, 10);
                wakeCtx.expire();
                level.setDayTime(savedDayTime);
                verifyWaterAndLadderPhysics(helper, level, roster, botId, bot);
            });
        });
    }

    private static void verifyWaterAndLadderPhysics(GameTestHelper helper, ServerLevel level,
                                                    ServerBotRoster roster, UUID botId, ServerBotPlayer bot) {
        // 搭 3x3 玻璃围栏水池（y=2..4 灌水），把角色放到水底并持续按跳跃测试上浮。
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) {
                for (int y = 2; y <= 4; y++) {
                    boolean edge = x == 1 || x == 3 || z == 1 || z == 3;
                    helper.setBlock(x, y, z, edge ? Blocks.GLASS : Blocks.WATER);
                }
            }
        }
        BlockPos waterBottom = helper.absolutePos(new BlockPos(2, 2, 2));
        bot.teleportTo(level, waterBottom.getX() + 0.5, waterBottom.getY() + 0.1, waterBottom.getZ() + 0.5, 0.0F, 0.0F);
        bot.setDeltaMovement(Vec3.ZERO);
        double startWaterY = bot.getY();
        bot.moveInput().setMovement(0.0F, 0.0F, true, false, false, 18);

        helper.runAfterDelay(16, () -> {
            if (bot.getY() <= startWaterY + 0.6) {
                cleanupBot(roster, botId);
                helper.fail("水中按跳跃未稳定上浮：startY=" + startWaterY + " endY=" + bot.getY());
                return;
            }
            // 在 (7, 2..5, 6) 砌墙并在南侧 (7, 2..5, 5) 挂梯子，角色站梯子底部按跳跃与前移爬梯。
            for (int y = 2; y <= 5; y++) {
                helper.setBlock(7, y, 6, Blocks.STONE);
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(7, y, 5)),
                        Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.NORTH));
            }
            BlockPos ladderBottom = helper.absolutePos(new BlockPos(7, 2, 5));
            bot.teleportTo(level, ladderBottom.getX() + 0.5, ladderBottom.getY(), ladderBottom.getZ() + 0.5, 0.0F, 0.0F);
            bot.setDeltaMovement(Vec3.ZERO);
            double startLadderY = bot.getY();
            bot.moveInput().setMovement(1.0F, 0.0F, true, false, false, 18);

            helper.runAfterDelay(15, () -> {
                double endLadderY = bot.getY();
                cleanupBot(roster, botId);
                if (endLadderY <= startLadderY + 1.0) {
                    helper.fail("梯子攀爬未有效上升：startY=" + startLadderY + " endY=" + endLadderY);
                    return;
                }
                helper.succeed();
            });
        });
    }

    private static void fillFloor(GameTestHelper helper) {
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
            }
        }
    }

    private static ServerBotPacketListener.FeedbackSink dropFeedbackSink(
            AtomicReference<ServerBotPlayer> botRef, DropConfirmations drops) {
        return new ServerBotPacketListener.FeedbackSink() {
            @Override public void onEntityAdded(int entityId) {
                ServerBotPlayer bot = botRef.get();
                if (bot != null) drops.entityAdded(bot, bot.serverLevel(), entityId);
            }

            @Override public void onEntitySynced(int entityId) {
                ServerBotPlayer bot = botRef.get();
                if (bot != null) drops.rememberDropItem(bot, bot.serverLevel(), entityId);
            }

            @Override public void onTakeItemEntity(ClientboundTakeItemEntityPacket packet) {
                ServerBotPlayer bot = botRef.get();
                if (bot != null) drops.taking(bot, bot.serverLevel(), packet);
            }
        };
    }

    private static ServerBotPlayerContext buildContext(ServerBotPlayer bot, ServerLevel level, Object sessionToken,
                                                       PlayerInput input, ServerBotInteractionSender sender,
                                                       ServerBotMenuActions menuActions, StandingFacing facing,
                                                       long heldSince, long tick) {
        return new ServerBotPlayerContext(bot, level, sessionToken, input, sender, menuActions,
                facing, heldSince, tick, Long.MIN_VALUE, 0L, ignored -> {});
    }

    private static PlayerInput directBotInput(ServerBotPlayer bot) {
        return new PlayerInput() {
            @Override public boolean automationOwnsControls() { return !bot.isRemoved(); }
            @Override public boolean humanTookOver() { return false; }
            @Override public void applyMovement(Movement movement, long requestTick) {
                bot.moveInput().setMovement(movement.forward(), movement.strafe(),
                        movement.jumping(), movement.sneaking(), movement.sprinting());
            }
            @Override public void requestLook(float yaw, float pitch, long requestTick) {
                bot.setYRot(Mth.wrapDegrees(yaw));
                bot.setXRot(Mth.clamp(pitch, -90.0F, 90.0F));
                bot.setYHeadRot(bot.getYRot());
            }
            @Override public void alignLook(float yaw, float pitch, long requestTick) {
                requestLook(yaw, pitch, requestTick);
            }
            @Override public void clearLook() { bot.moveInput().clearLookTarget(); }
            @Override public void releaseAll() { bot.moveInput().clearAll(); }
            @Override public void lookAt(Player player, Vec3 point) {
                Vec3 delta = point.subtract(player.getEyePosition());
                if (delta.lengthSqr() < 1.0e-8) return;
                double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
                float yaw = (float) (Mth.atan2(delta.z, delta.x) * (double) Mth.RAD_TO_DEG) - 90.0F;
                float pitch = (float) -(Mth.atan2(delta.y, horizontal) * (double) Mth.RAD_TO_DEG);
                requestLook(yaw, pitch, 0L);
            }
            @Override public void halt(Player player) { bot.moveInput().clearMovement(); }
        };
    }

    private static void cleanupBot(ServerBotRoster roster, UUID botId) {
        roster.sleep(botId, ServerBotRoster.SleepMode.FORCE, "stage2_check_done");
    }

    private record SimpleTick(long gameTick, PlayerContext player) implements TickContext {}
}
