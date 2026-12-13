// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotRuntime;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端移动、感知、睡觉、战斗与安全生存需求的端到端游戏内验收：
 * 经完整 {@code /control/wake} 与同端口 MCP 工具（{@code execute}/{@code goal}/{@code observe}/{@code events}）
 * 实跑 {@code travel}、{@code follow}、{@code find}、{@code explore}、{@code sleep}、{@code fight} 与遇敌自卫。
 */
public final class ServerBotStageTwoAbilitiesGameChecks {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotStageTwoAbilitiesGameChecks.class);
    private static final String TOKEN = "gametest-stage2-token";
    private static final String PROTOCOL_VERSION = "2025-11-25";

    private ServerBotStageTwoAbilitiesGameChecks() {}

    /** 场景 1：travel 穿关着的木门到达目标、find 扫描方块与实体、explore 执行地面探索。 */
    public static void serverBotTravelThroughDoorFindAndExplore(GameTestHelper helper) {
        fillFloor(helper, 15, 1);
        for (int z = 0; z < 15; z++) {
            for (int y = 2; y <= 4; y++) {
                if (z == 7 && (y == 2 || y == 3)) continue;
                helper.setBlock(7, y, z, Blocks.STONE);
            }
        }
        BlockPos doorLower = helper.absolutePos(new BlockPos(7, 2, 7));
        BlockState closedDoor = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.EAST)
                .setValue(DoorBlock.OPEN, false)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
        helper.getLevel().setBlockAndUpdate(doorLower, closedDoor);
        helper.getLevel().setBlockAndUpdate(doorLower.above(), closedDoor.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));

        BlockPos diamondPos = helper.absolutePos(new BlockPos(10, 2, 5));
        helper.getLevel().setBlockAndUpdate(diamondPos, Blocks.DIAMOND_BLOCK.defaultBlockState());

        Pig pig = EntityType.PIG.create(helper.getLevel());
        if (pig == null) {
            helper.fail("无法创建测试猪实体");
            return;
        }
        BlockPos pigPos = helper.absolutePos(new BlockPos(10, 2, 9));
        pig.moveTo(pigPos.getX() + 0.5, pigPos.getY(), pigPos.getZ() + 0.5, 0.0F, 0.0F);
        pig.setNoAi(true);
        helper.getLevel().addFreshEntity(pig);

        BlockPos start = helper.absolutePos(new BlockPos(3, 2, 7));
        BlockPos travelGoal = helper.absolutePos(new BlockPos(11, 2, 7));

        McpSession.start(helper, "TravelFindBot", start, () -> pig.discard(), session ->
                session.executeAndAwait("travel.door",
                        json("{\"goal\":{\"ability\":\"maicraft:travel\",\"purpose\":\"穿过木门走到门后\","
                                + "\"target\":{\"kind\":\"position\",\"x\":" + travelGoal.getX()
                                + ",\"y\":" + travelGoal.getY() + ",\"z\":" + travelGoal.getZ() + "},"
                                + "\"parameters\":{\"radius\":1}}}"),
                        Set.of("done"),
                        travelData -> {
                            ServerBotPlayer bot = session.requireBot();
                            if (bot == null) return;
                            BlockState doorAfter = helper.getLevel().getBlockState(doorLower);
                            if (!doorAfter.is(Blocks.OAK_DOOR) || !doorAfter.getValue(DoorBlock.OPEN)) {
                                session.fail("travel 穿门后木门应保持完好且打开，实际=" + doorAfter);
                                return;
                            }
                            if (bot.blockPosition().distSqr(travelGoal) > 4.0) {
                                session.fail("travel 结束后角色未到达门后目标：pos=" + bot.blockPosition() + " goal=" + travelGoal);
                                return;
                            }
                            verifyFindAndExplore(session);
                        }));
    }

    private static void verifyFindAndExplore(McpSession session) {
        session.executeAndAwait("find.diamond_block",
                json("{\"goal\":{\"ability\":\"maicraft:find\",\"purpose\":\"寻找钻石块\","
                        + "\"parameters\":{\"block\":\"minecraft:diamond_block\",\"count\":1,\"radius\":16}}}"),
                Set.of("done"),
                blockData -> {
                    String blockText = blockData.toString();
                    if (!blockText.contains("diamond_block") || !blockText.contains("\"id\":\"b")) {
                        session.fail("find(block) 未返回钻石块与观察编号：" + blockData);
                        return;
                    }
                    session.executeAndAwait("find.pig",
                            json("{\"goal\":{\"ability\":\"maicraft:find\",\"purpose\":\"寻找猪\","
                                    + "\"parameters\":{\"entity\":[\"minecraft:pig\"],\"count\":1,\"radius\":16}}}"),
                            Set.of("done"),
                            entityData -> {
                                String entityText = entityData.toString();
                                if (!entityText.contains("minecraft:pig") || !entityText.contains("\"id\":\"e")) {
                                    session.fail("find(entity) 未返回猪实体与观察编号：" + entityData);
                                    return;
                                }
                                // GameTest 为 15x15 悬浮空岛，全向 min_distance=0 可在平台内通过群系注册表校验、脚下群系实测与世界记忆落账完成闭环。
                                session.executeAndAwait("explore.biome",
                                        json("{\"goal\":{\"ability\":\"maicraft:explore\",\"purpose\":\"全向探索核实平原群系\","
                                                + "\"parameters\":{\"target\":\"minecraft:plains\","
                                                + "\"min_distance\":0,\"max_distance\":64,\"max_seconds\":15}}}"),
                                        Set.of("done"),
                                        exploreData -> {
                                            if (!exploreData.toString().contains("minecraft:plains")) {
                                                session.fail("explore 完成后结果缺少 minecraft:plains 发现：" + exploreData);
                                                return;
                                            }
                                            session.succeed();
                                        });
                            });
                });
    }

    /** 场景 2：follow 跟随移动中的模拟玩家并保持近距随行，领队停步后保持稳定在旁。 */
    public static void serverBotFollowMovingPlayerAndKeepPace(GameTestHelper helper) {
        fillFloor(helper, 15, 1);
        BlockPos botStart = helper.absolutePos(new BlockPos(2, 2, 7));
        BlockPos leaderStart = helper.absolutePos(new BlockPos(4, 2, 7));
        BlockPos leaderStop = helper.absolutePos(new BlockPos(12, 2, 7));

        UUID leaderId = UUID.randomUUID();
        AtomicReference<ServerBotRoster> rosterRef = new AtomicReference<>();
        McpSession.start(helper, "FollowBot", botStart, () -> {
            ServerBotRoster roster = rosterRef.get();
            if (roster != null) {
                roster.sleep(leaderId, ServerBotRoster.SleepMode.FORCE, "follow_leader_cleanup");
            }
        }, session -> {
            ServerBotRoster roster = session.runtime.roster();
            rosterRef.set(roster);

            ServerBotRoster.WakeResult leaderWake = roster.wake(
                    new GameProfile(leaderId, "LeaderBot"), new ServerBotRoster.WakeOptions(4, null));
            if (!leaderWake.spawned() || leaderWake.bot() == null) {
                session.fail("创建领队模拟玩家失败：" + leaderWake.message());
                return;
            }
            ServerBotPlayer leader = leaderWake.bot();
            leader.setGameMode(GameType.SURVIVAL);
            leader.teleportTo(helper.getLevel(), leaderStart.getX() + 0.5, leaderStart.getY(),
                    leaderStart.getZ() + 0.5, -90.0F, 0.0F);
            leader.setDeltaMovement(Vec3.ZERO);

            session.callTool("execute",
                    json("{\"goal\":{\"ability\":\"maicraft:follow\",\"purpose\":\"跟随领队玩家\","
                            + "\"target\":{\"kind\":\"player\",\"name\":\"LeaderBot\"},"
                            + "\"parameters\":{\"distance\":3}}}"),
                    reply -> {
                        if (!isOk(reply)) {
                            session.fail("follow 下达失败：" + reply);
                            return;
                        }
                        long goalId = reply.getAsJsonObject("data").get("goal_id").getAsLong();
                        driveLeaderAndVerifyFollow(helper, session, leader, leaderStop, goalId, 0);
                    });
        });
    }

    private static void driveLeaderAndVerifyFollow(GameTestHelper helper, McpSession session, ServerBotPlayer leader,
                                                   BlockPos leaderStop, long goalId, int step) {
        if (session.finished.get()) return;
        ServerBotPlayer follower = session.requireBot();
        if (follower == null) return;
        // 前 8 步领队稳步沿 +X 前进至终点，之后原地站定让跟随角色走近停稳。
        if (step >= 2 && step < 10) {
            double nextX = Math.min(leaderStop.getX() + 0.5, leader.getX() + 1.0);
            leader.teleportTo(helper.getLevel(), nextX, leaderStop.getY(), leaderStop.getZ() + 0.5, -90.0F, 0.0F);
            leader.setDeltaMovement(Vec3.ZERO);
        }
        if (step >= 12) {
            double dist = follower.distanceTo(leader);
            if (dist <= 4.5 && follower.getX() > leaderStop.getX() - 5.0) {
                session.callTool("goal", json("{\"operation\":\"get\",\"goal_id\":" + goalId + "}"), reply -> {
                    if (!isOk(reply)) {
                        session.fail("follow 查询目标状态失败：" + reply);
                        return;
                    }
                    String state = str(reply.getAsJsonObject("data"), "state");
                    if ("cancelled".equals(state)) {
                        session.fail("follow 随行期间被意外取消：" + reply);
                        return;
                    }
                    session.succeed();
                });
                return;
            }
        }
        if (step >= 45) {
            session.fail("follow 跟随领队超时：follower=" + follower.position()
                    + " leader=" + leader.position() + " dist=" + follower.distanceTo(leader));
            return;
        }
        helper.runAfterDelay(6, () -> driveLeaderAndVerifyFollow(helper, session, leader, leaderStop, goalId, step + 1));
    }

    /** 场景 3：sleep 白天拒睡与动作栏反馈验证，调夜后自主走近床并成功躺床睡觉。 */
    public static void serverBotSleepDayRefusalAndNightSuccess(GameTestHelper helper) {
        fillFloor(helper, 15, 1);
        ServerLevel level = helper.getLevel();
        BlockPos bedFoot = helper.absolutePos(new BlockPos(9, 2, 7));
        BlockPos bedHead = bedFoot.east();
        BlockState bedBase = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
        level.setBlockAndUpdate(bedFoot, bedBase.setValue(BedBlock.PART, BedPart.FOOT));
        level.setBlockAndUpdate(bedHead, bedBase.setValue(BedBlock.PART, BedPart.HEAD));

        long savedDayTime = level.getDayTime();
        level.setDayTime(6000L);
        BlockPos start = helper.absolutePos(new BlockPos(4, 2, 7));
        BlockPos besideBed = helper.absolutePos(new BlockPos(8, 2, 7));

        AtomicReference<String> actionBarText = new AtomicReference<>("");
        McpSession.start(helper, "SleepBot", start, () -> level.setDayTime(savedDayTime), session -> {
            // 先测白天尝试直接点床收到服务端真实动作栏拒睡提示，验证环回通道与拒睡反馈真实可达。
            ServerBotPlayer bot = session.requireBot();
            if (bot == null) return;
            bot.teleportTo(level, besideBed.getX() + 0.5, besideBed.getY(), besideBed.getZ() + 0.5, -90.0F, 0.0F);
            ServerBotPacketListener.FeedbackSink originalSink = bot.feedbackSink();
            ServerBotPacketListener.FeedbackSink probeSink = new ServerBotPacketListener.FeedbackSink() {
                @Override public void onActionBar(Component text) {
                    if (text != null) actionBarText.set(text.getString());
                    if (originalSink != null) originalSink.onActionBar(text);
                }

                @Override public void onSystemChat(Component content, boolean overlay) {
                    if (overlay && content != null) actionBarText.set(content.getString());
                    if (originalSink != null) originalSink.onSystemChat(content, overlay);
                }
            };
            bot.setFeedbackSink(probeSink);
            BlockHitResult dayBedHit = new BlockHitResult(Vec3.atCenterOf(bedHead), Direction.UP, bedHead, false);
            bot.gameMode.useItemOn(bot, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, dayBedHit);
            bot.setFeedbackSink(originalSink);
            if (actionBarText.get().isBlank()) {
                session.fail("白天点床未收到服务端动作栏拒睡提示");
                return;
            }
            // 把角色挪回远离床的位置，先核对白天 execute(sleep) 如实报现在睡不了。
            bot.teleportTo(level, start.getX() + 0.5, start.getY(), start.getZ() + 0.5, -90.0F, 0.0F);

            session.executeAndAwait("sleep.daytime",
                    json("{\"goal\":{\"ability\":\"maicraft:sleep\",\"purpose\":\"白天尝试睡觉\"}}"),
                    Set.of("partial"),
                    dayData -> {
                        if (!dayData.toString().contains("现在睡不了")) {
                            session.fail("白天 execute(sleep) 应回报现在睡不了，实际：" + dayData);
                            return;
                        }
                        // 先临时关闭夜里自动去睡，避免调夜后到显式 execute(sleep) 到达之间的 2 刻被 NightfallNeed 抢先占床等天亮
                        // （测试服存在多个未睡觉的模拟玩家，等天亮不会跳过夜晚）；显式下达 sleep 仍照常走近床并躺下即完成。
                        session.executeAndAwait("sleep.auto_off",
                                json("{\"goal\":{\"ability\":\"maicraft:sleep\",\"purpose\":\"关闭自动夜休以便验证显式睡觉\","
                                        + "\"parameters\":{\"operation\":\"auto_off\",\"max_seconds\":600}}}"),
                                Set.of("done"),
                                autoOffData -> {
                                    level.setDayTime(14000L);
                                    helper.runAfterDelay(2, () -> session.executeAndAwait("sleep.night",
                                            json("{\"goal\":{\"ability\":\"maicraft:sleep\",\"purpose\":\"夜里走近床睡觉\"}}"),
                                            Set.of("done"),
                                            nightData -> {
                                                ServerBotPlayer sleepingBot = session.requireBot();
                                                if (sleepingBot == null) return;
                                                boolean slept = sleepingBot.isSleeping()
                                                        || nightData.toString().contains("躺下");
                                                if (!slept) {
                                                    session.fail("夜晚 sleep 结束后角色未确认入睡：isSleeping="
                                                            + sleepingBot.isSleeping() + " data=" + nightData);
                                                    return;
                                                }
                                                session.succeed();
                                            }));
                                });
                    });
        });
    }

    /** 场景 4：带遮阳屋顶场地中，验证 fight 主动击杀敌对生物与空闲态 SelfDefenseNeed 自动自卫击杀。 */
    public static void serverBotFightAndSelfDefenseAgainstHostile(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        fillFloor(helper, 15, 1);
        // 搭围墙与实心顶棚遮阳，避免白天日光把僵尸烧死干扰击杀归属与自卫判断。
        for (int x = 1; x <= 13; x++) {
            for (int z = 1; z <= 13; z++) {
                helper.setBlock(x, 6, z, Blocks.STONE);
                boolean border = x == 1 || x == 13 || z == 1 || z == 13;
                if (border) {
                    for (int y = 2; y <= 5; y++) {
                        helper.setBlock(x, y, z, Blocks.STONE);
                    }
                }
            }
        }
        BlockPos start = helper.absolutePos(new BlockPos(5, 2, 7));
        BlockPos firstZombiePos = helper.absolutePos(new BlockPos(8, 2, 7));
        BlockPos secondZombiePos = helper.absolutePos(new BlockPos(7, 2, 7));

        AtomicReference<Zombie> firstRef = new AtomicReference<>();
        AtomicReference<Zombie> secondRef = new AtomicReference<>();
        McpSession.start(helper, "FightBot", start, () -> {
            if (firstRef.get() != null) firstRef.get().discard();
            if (secondRef.get() != null) secondRef.get().discard();
        }, session -> {
            ServerBotPlayer bot = session.requireBot();
            if (bot == null) return;
            equipFighter(bot);

            Zombie first = spawnHostileZombie(level, firstZombiePos, bot);
            if (first == null) {
                session.fail("无法创建第一只测试僵尸");
                return;
            }
            firstRef.set(first);

            session.executeAndAwait("fight.zombie",
                    json("{\"goal\":{\"ability\":\"maicraft:fight\",\"purpose\":\"清理前方僵尸\","
                            + "\"parameters\":{\"radius\":12}}}"),
                    Set.of("done"),
                    fightData -> {
                        if (first.isAlive()) {
                            session.fail("fight 结束后第一只僵尸仍存活");
                            return;
                        }
                        // 恢复满血与满饱食，放置第二只贴脸敌对僵尸且不下达新目标，验证 SelfDefenseNeed 自主自卫击杀。
                        ServerBotPlayer idleBot = session.requireBot();
                        if (idleBot == null) return;
                        idleBot.setHealth(idleBot.getMaxHealth());
                        idleBot.getFoodData().setFoodLevel(20);
                        Zombie second = spawnHostileZombie(level, secondZombiePos, idleBot);
                        if (second == null) {
                            session.fail("无法创建第二只测试僵尸");
                            return;
                        }
                        secondRef.set(second);
                        awaitSelfDefenseKill(helper, session, second, 0);
                    });
        });
    }

    private static void awaitSelfDefenseKill(GameTestHelper helper, McpSession session, Zombie zombie, int attempt) {
        if (session.finished.get()) return;
        if (!zombie.isAlive() || zombie.isDeadOrDying()) {
            session.callTool("events", json("{\"topic\":\"self\",\"after_cursor\":0,\"wait_ms\":0}"), reply -> {
                if (!isOk(reply)) {
                    session.fail("读取自卫事件流失败：" + reply);
                    return;
                }
                String text = reply.toString();
                if (!text.contains("自卫") && !text.contains("temp_task")) {
                    session.fail("自卫击杀后 events(topic=self) 缺少自卫相关事件：" + reply);
                    return;
                }
                session.succeed();
            });
            return;
        }
        if (attempt >= 80) {
            session.fail("SelfDefenseNeed 未能在限定时间内自卫击杀贴脸僵尸：zombieHp=" + zombie.getHealth());
            return;
        }
        helper.runAfterDelay(5, () -> awaitSelfDefenseKill(helper, session, zombie, attempt + 1));
    }

    private static void equipFighter(ServerBotPlayer bot) {
        bot.setGameMode(GameType.SURVIVAL);
        bot.getInventory().clearContent();
        bot.setHealth(bot.getMaxHealth());
        bot.getFoodData().setFoodLevel(20);
        bot.getFoodData().setSaturation(20.0F);
        bot.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
        bot.getInventory().selected = 0;
        bot.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        bot.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        bot.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        bot.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
    }

    private static Zombie spawnHostileZombie(ServerLevel level, BlockPos pos, ServerBotPlayer target) {
        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) return null;
        zombie.setBaby(false);
        zombie.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 90.0F, 0.0F);
        zombie.setHealth(12.0F);
        zombie.setTarget(target);
        level.addFreshEntity(zombie);
        return zombie;
    }

    private static void fillFloor(GameTestHelper helper, int size, int floorY) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                helper.setBlock(x, floorY, z, Blocks.STONE);
            }
        }
    }

    /** 复用真实同端口 HTTP（/control/wake + /mcp）与每刻服务端推进的端到端测试会话。 */
    private static final class McpSession {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final MinecraftServer server;
        private final UUID botUuid;
        private final Path tempConfigDir;
        private final ServerBotRuntime runtime;
        private final Runnable extraCleanup;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean pendingSuccess = new AtomicBoolean(false);
        private final AtomicReference<String> pendingFailure = new AtomicReference<>();
        private final HttpClient http = HttpClient.newHttpClient();
        private final String baseUrl;
        private final AtomicInteger rpcId = new AtomicInteger(1);
        private volatile String sessionId;

        private McpSession(GameTestHelper helper, UUID botUuid, Path tempConfigDir,
                           ServerBotRuntime runtime, Runnable extraCleanup) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.server = level.getServer();
            this.botUuid = botUuid;
            this.tempConfigDir = tempConfigDir;
            this.runtime = runtime;
            this.extraCleanup = extraCleanup == null ? () -> {} : extraCleanup;
            this.baseUrl = "http://127.0.0.1:" + runtime.listeningSocketNumber();
        }

        static void start(GameTestHelper helper, String botName, BlockPos spawnPos,
                          Runnable extraCleanup, Consumer<McpSession> onReady) {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            UUID botUuid = UUID.randomUUID();
            String worldId = UUID.randomUUID().toString().replace("-", "")
                    + UUID.randomUUID().toString().replace("-", "");
            Path tempConfigDir;
            try {
                tempConfigDir = Files.createTempDirectory("maicraft-stage2-gametest-");
                ServerBotGuardrail testGuardrail = new ServerBotGuardrail(
                        ServerBotGuardrail.DEFAULT_ZONE_ID, List.of(),
                        ServerBotGuardrail.DEFAULT_MAX_SESSION_DURATION_SECONDS,
                        ServerBotGuardrail.DEFAULT_IDLE_TIMEOUT_SECONDS, 0.0, true);
                ServerBotConfig config = new ServerBotConfig(
                        true, "127.0.0.1", 0, TOKEN, botName, botUuid, 4, 1800, testGuardrail);
                config.save(tempConfigDir);
            } catch (IOException failure) {
                helper.fail("创建纯服务端测试配置目录失败：" + failure.getMessage());
                return;
            }
            ServerBotRuntime runtime = ServerBotRuntime.create(server, tempConfigDir, worldId);
            if (!runtime.httpRunning() || runtime.listeningSocketNumber() <= 0) {
                cleanupResources(runtime, tempConfigDir, extraCleanup);
                helper.fail("纯服务端 HTTP 服务未能正常启动");
                return;
            }
            McpSession session = new McpSession(helper, botUuid, tempConfigDir, runtime, extraCleanup);
            helper.onEachTick(session::onTick);
            // 经真实同端口 HTTP /control/wake 唤醒角色，随后完成 MCP initialize 再进入场景步骤。
            session.sendRaw(session.controlPost("/control/wake", "{\"reason\":\"阶段二端到端验收\"}"), response -> {
                if (response.statusCode() != 200) {
                    session.fail("经 /control/wake 唤醒服务端角色失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                ServerBotPlayer bot = session.requireBot();
                if (bot == null) return;
                bot.setGameMode(GameType.SURVIVAL);
                bot.teleportTo(level, spawnPos.getX() + 0.5, spawnPos.getY(), spawnPos.getZ() + 0.5, -90.0F, 0.0F);
                bot.setDeltaMovement(Vec3.ZERO);
                bot.getFoodData().setFoodLevel(20);
                bot.getFoodData().setSaturation(20.0F);
                session.ensureInitialized(() -> onReady.accept(session));
            });
        }

        private void onTick() {
            String error = pendingFailure.getAndSet(null);
            if (error != null) {
                helper.fail(error);
                return;
            }
            if (pendingSuccess.compareAndSet(true, false)) {
                helper.succeed();
                return;
            }
            if (!finished.get()) {
                try {
                    runtime.tickEnd(server);
                } catch (Throwable failure) {
                    LOG.error("纯服务端阶段测试每刻推进异常", failure);
                    if (finished.compareAndSet(false, true)) {
                        cleanupResources(runtime, tempConfigDir, extraCleanup);
                    }
                    helper.fail("纯服务端每刻推进异常：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
                }
            }
        }

        void executeAndAwait(String label, JsonObject arguments, Set<String> acceptedStatuses,
                             Consumer<JsonObject> onFinished) {
            ensureInitialized(() -> callTool("execute", arguments, reply -> {
                if (!isOk(reply)) {
                    fail(label + " 下达失败：" + reply);
                    return;
                }
                JsonObject data = reply.getAsJsonObject("data");
                if (handleTerminal(label, data, acceptedStatuses, onFinished)) return;
                if (finished.get()) return;
                long goalId = data.get("goal_id").getAsLong();
                pollGoal(label, goalId, 0, acceptedStatuses, onFinished);
            }));
        }

        private void pollGoal(String label, long goalId, int attempts, Set<String> acceptedStatuses,
                              Consumer<JsonObject> onFinished) {
            if (finished.get()) return;
            if (attempts > 120) {
                fail(label + " 轮询等待超时（goal_id=" + goalId + "）");
                return;
            }
            helper.runAfterDelay(4, () -> {
                if (finished.get()) return;
                callTool("goal", json("{\"operation\":\"get\",\"goal_id\":" + goalId + "}"), reply -> {
                    if (!isOk(reply)) {
                        fail(label + " 查询目标失败：" + reply);
                        return;
                    }
                    JsonObject data = reply.getAsJsonObject("data");
                    if (handleTerminal(label, data, acceptedStatuses, onFinished)) return;
                    if (!finished.get()) {
                        pollGoal(label, goalId, attempts + 1, acceptedStatuses, onFinished);
                    }
                });
            });
        }

        private boolean handleTerminal(String label, JsonObject data, Set<String> acceptedStatuses,
                                       Consumer<JsonObject> onFinished) {
            String state = str(data, "state");
            if ("finished".equals(state)) {
                JsonObject result = data.has("result") && data.get("result").isJsonObject()
                        ? data.getAsJsonObject("result") : null;
                String status = result == null ? "" : str(result, "status");
                if (acceptedStatuses.contains(status)) {
                    onFinished.accept(data);
                    return true;
                }
                fail(label + " 结束状态不符合预期（期望 " + acceptedStatuses + "）：" + data);
                return true;
            }
            if ("cancelled".equals(state)) {
                fail(label + " 被意外取消：" + data);
                return true;
            }
            return false;
        }

        void callTool(String toolName, JsonObject arguments, Consumer<JsonObject> onReply) {
            ensureInitialized(() -> {
                JsonObject params = new JsonObject();
                params.addProperty("name", toolName);
                params.add("arguments", arguments);
                JsonObject rpc = new JsonObject();
                rpc.addProperty("jsonrpc", "2.0");
                rpc.addProperty("id", rpcId.incrementAndGet());
                rpc.addProperty("method", "tools/call");
                rpc.add("params", params);
                sendRaw(mcpPost(rpc.toString(), sessionId), response -> {
                    if (response.statusCode() != 200) {
                        fail("MCP tools/call(" + toolName + ") HTTP 状态异常：" + response.statusCode());
                        return;
                    }
                    JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
                    if (envelope.has("error")) {
                        fail("MCP tools/call(" + toolName + ") 返回 JSON-RPC 错误：" + envelope);
                        return;
                    }
                    JsonArray content = envelope.getAsJsonObject("result").getAsJsonArray("content");
                    String payloadText = content.get(0).getAsJsonObject().get("text").getAsString();
                    onReply.accept(JsonParser.parseString(payloadText).getAsJsonObject());
                });
            });
        }

        private void ensureInitialized(Runnable afterInit) {
            if (sessionId != null) {
                afterInit.run();
                return;
            }
            String initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"parameters\":{"
                    + "\"protocolVersion\":\"" + PROTOCOL_VERSION + "\",\"capabilities\":{},"
                    + "\"clientInfo\":{\"name\":\"gametest\",\"version\":\"1.0\"}}}";
            sendRaw(mcpPost(initBody, null), response -> {
                if (response.statusCode() != 200) {
                    fail("MCP initialize 失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                sessionId = response.headers().firstValue("MCP-Session-Id").orElse(null);
                if (sessionId == null || sessionId.isBlank()) {
                    fail("MCP initialize 未返回 MCP-Session-Id");
                    return;
                }
                afterInit.run();
            });
        }

        ServerBotPlayer requireBot() {
            if (server.getPlayerList().getPlayer(botUuid) instanceof ServerBotPlayer bot) {
                return bot;
            }
            fail("服务端角色当前不在 PlayerList 中");
            return null;
        }

        void succeed() {
            if (finished.compareAndSet(false, true)) {
                cleanupResources(runtime, tempConfigDir, extraCleanup);
                pendingSuccess.set(true);
            }
        }

        void fail(String message) {
            if (finished.compareAndSet(false, true)) {
                cleanupResources(runtime, tempConfigDir, extraCleanup);
                pendingFailure.set(message);
            }
        }

        private HttpRequest mcpPost(String payload, String currentSession) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + "/mcp"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("MCP-Protocol-Version", PROTOCOL_VERSION);
            if (currentSession != null) {
                builder.header("MCP-Session-Id", currentSession);
            }
            return builder.POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        }

        private HttpRequest controlPost(String path, String payload) {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        }

        private void sendRaw(HttpRequest request, Consumer<HttpResponse<String>> onResponse) {
            CompletableFuture<HttpResponse<String>> future =
                    http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            future.whenComplete((response, failure) -> server.execute(() -> {
                if (finished.get()) return;
                if (failure != null) {
                    fail("异步 HTTP 请求失败：" + failure.getMessage());
                    return;
                }
                try {
                    onResponse.accept(response);
                } catch (Throwable error) {
                    fail("端到端测试出现未捕获异常：" + error.getMessage());
                }
            }));
        }
    }

    private static void cleanupResources(ServerBotRuntime runtime, Path tempConfigDir, Runnable extraCleanup) {
        if (extraCleanup != null) {
            try {
                extraCleanup.run();
            } catch (RuntimeException ignored) {
                // 清理测试辅助实体失败不掩盖主结论。
            }
        }
        if (runtime != null) {
            runtime.close();
        }
        if (tempConfigDir != null && Files.exists(tempConfigDir)) {
            try (Stream<Path> walk = Files.walk(tempConfigDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 忽略临时目录清理错误。
                    }
                });
            } catch (IOException ignored) {
                // 忽略临时目录遍历错误。
            }
        }
    }

    private static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    private static boolean isOk(JsonObject reply) {
        return reply != null && reply.has("ok") && reply.get("ok").getAsBoolean();
    }

    private static String str(JsonObject object, String key) {
        if (object == null || !object.has(key)) return "";
        JsonElement value = object.get(key);
        return value.isJsonPrimitive() ? value.getAsString() : "";
    }
}
