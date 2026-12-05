// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.engine.ServerWalkDriver;
import org.maiwithu.maicraft.behavior.navigation.engine.WalkDriverDependencies;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedRegion;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.player.ServerBotPlayerContext;
import org.maiwithu.maicraft.game.player.StandingFacing;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;

/**
 * 纯服务端寻路驱动 {@link ServerWalkDriver} 的游戏内真实地形核对场景：
 * 使用真实 {@link ServerBotPlayer} 与原版服务端物理逐刻实证五类典型地形——
 * 平地拐角绕墙走、楼梯与半砖上坡、关着木门通道交互开门不拆门、跨水坑游泳并爬上岸沿，
 * 以及浅坑垫临时方块出坑与受保护封闭石室报 {@code noRouteFromHere} 不拆墙。
 */
public final class ServerBotNavigationGameChecks {

    private ServerBotNavigationGameChecks() {}

    /** 场景 1：平地拐角绕墙走（8 向与斜走防卡角），验证绕开石墙到达背面目标且不破坏墙体。 */
    public static void botWalksAroundCornerWallWithServerWalkDriver(GameTestHelper helper) {
        fillFlatFloor(helper, 15, 1);
        for (int z = 2; z <= 10; z++) {
            for (int y = 2; y <= 4; y++) {
                helper.setBlock(7, y, z, Blocks.STONE);
            }
        }
        BlockPos start = helper.absolutePos(new BlockPos(3, 2, 6));
        BlockPos goal = helper.absolutePos(new BlockPos(11, 2, 6));

        BotSession session = spawnSession(helper, "NavCorner", start, null);
        if (session == null) return;
        WalkRun run = session.driver.start(GoalCompiler.standOn(goal), TerrainPermit.WALK_ONLY);

        driveWalkUntilTerminal(helper, session, run, 260, report -> {
            if (report.state() != WalkReport.State.ARRIVED) {
                helper.fail("平地绕墙未能到达目标，state=" + report.state()
                        + " feet=" + report.feet() + " problem=" + report.problem());
                return;
            }
            if (!goal.equals(report.feet())) {
                helper.fail("绕墙到达脚位不符：期望 " + goal + "，实际 " + report.feet());
                return;
            }
            if (!helper.getLevel().getBlockState(helper.absolutePos(new BlockPos(7, 2, 6))).is(Blocks.STONE)) {
                helper.fail("WALK_ONLY 绕墙不应破坏中间石墙");
                return;
            }
            helper.succeed();
        });
    }

    /** 场景 2：楼梯与下半砖上坡，验证低阶自然迈步与高阶上坡平滑登上高台。 */
    public static void botClimbsStairsAndSlabsWithServerWalkDriver(GameTestHelper helper) {
        fillFlatFloor(helper, 15, 1);
        // 沿 +X 方向搭一条宽 5 格（z=5..9）的混合上坡通道：下半砖 -> 整格台阶 -> 橡木楼梯 -> y=4 高台。
        for (int z = 5; z <= 9; z++) {
            helper.setBlock(5, 2, z, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
            helper.setBlock(6, 2, z, Blocks.STONE);
            helper.setBlock(7, 2, z, Blocks.STONE);
            helper.setBlock(7, 3, z, Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
            for (int x = 8; x <= 12; x++) {
                helper.setBlock(x, 2, z, Blocks.STONE);
                helper.setBlock(x, 3, z, Blocks.STONE);
            }
        }
        // 两侧加护栏，保证路线沿半砖与楼梯正面登台。
        for (int x = 1; x <= 12; x++) {
            for (int y = 2; y <= 5; y++) {
                helper.setBlock(x, y, 4, Blocks.GLASS);
                helper.setBlock(x, y, 10, Blocks.GLASS);
            }
        }
        BlockPos start = helper.absolutePos(new BlockPos(2, 2, 7));
        BlockPos goal = helper.absolutePos(new BlockPos(11, 4, 7));

        BotSession session = spawnSession(helper, "NavStairs", start, null);
        if (session == null) return;
        WalkRun run = session.driver.start(GoalCompiler.standOn(goal), TerrainPermit.WALK_ONLY);

        driveWalkUntilTerminal(helper, session, run, 260, report -> {
            if (report.state() != WalkReport.State.ARRIVED || !goal.equals(report.feet())) {
                helper.fail("楼梯与半砖上坡未到达高台：state=" + report.state()
                        + " feet=" + report.feet() + " problem=" + report.problem());
                return;
            }
            helper.succeed();
        });
    }

    /** 场景 3：关着木门通道，验证识别门并右键交互打开后穿过，绝不挖毁木门。 */
    public static void botOpensWoodenDoorAndPassesWithoutBreaking(GameTestHelper helper) {
        fillFlatFloor(helper, 15, 1);
        for (int z = 0; z < 15; z++) {
            for (int y = 2; y <= 5; y++) {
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

        BlockPos start = helper.absolutePos(new BlockPos(3, 2, 7));
        BlockPos goal = helper.absolutePos(new BlockPos(11, 2, 7));

        BotSession session = spawnSession(helper, "NavDoor", start, null);
        if (session == null) return;
        // 故意给予铁斧与 NATURAL 许可，验证驱动仍优先开门且严禁破坏木门。
        session.bot.getInventory().setItem(0, new ItemStack(Items.IRON_AXE));
        session.bot.getInventory().selected = 0;
        WalkRun run = session.driver.start(GoalCompiler.standOn(goal), TerrainPermit.NATURAL);

        driveWalkUntilTerminal(helper, session, run, 260, report -> {
            if (report.state() != WalkReport.State.ARRIVED || !goal.equals(report.feet())) {
                helper.fail("关门通道未到达门后目标：state=" + report.state()
                        + " feet=" + report.feet() + " problem=" + report.problem());
                return;
            }
            BlockState afterLower = helper.getLevel().getBlockState(doorLower);
            BlockState afterUpper = helper.getLevel().getBlockState(doorLower.above());
            if (!afterLower.is(Blocks.OAK_DOOR) || !afterUpper.is(Blocks.OAK_DOOR)) {
                helper.fail("过门时木门被破坏：lower=" + afterLower + " upper=" + afterUpper);
                return;
            }
            if (!afterLower.getValue(DoorBlock.OPEN)) {
                helper.fail("木门应处于交互打开状态，实际 OPEN=false");
                return;
            }
            helper.succeed();
        });
    }

    /** 场景 4：跨水坑游泳并成功上岸，验证涉水标记与爬上一格岸沿站实干地。 */
    public static void botSwimsAcrossWaterPoolAndClimbsOntoShore(GameTestHelper helper) {
        fillFlatFloor(helper, 15, 1);
        // 两岸平台顶在 y=2（站位 y=3），中间 x=5..8 为静水池（水面 y=2），两侧 z=4 与 z=10 砌玻璃墙防绕水。
        for (int x = 1; x <= 13; x++) {
            for (int z = 5; z <= 9; z++) {
                boolean waterZone = x >= 5 && x <= 8;
                helper.setBlock(x, 2, z, waterZone ? Blocks.WATER : Blocks.STONE);
            }
            for (int y = 2; y <= 5; y++) {
                helper.setBlock(x, y, 4, Blocks.GLASS);
                helper.setBlock(x, y, 10, Blocks.GLASS);
            }
        }
        BlockPos start = helper.absolutePos(new BlockPos(2, 3, 7));
        BlockPos goal = helper.absolutePos(new BlockPos(12, 3, 7));

        BotSession session = spawnSession(helper, "NavSwim", start, null);
        if (session == null) return;
        WalkRun run = session.driver.start(GoalCompiler.standOn(goal), TerrainPermit.WALK_ONLY);

        driveWalkUntilTerminal(helper, session, run, 340, report -> {
            if (report.state() != WalkReport.State.ARRIVED || !goal.equals(report.feet())) {
                helper.fail("跨水坑游泳未成功上岸到达：state=" + report.state()
                        + " feet=" + report.feet() + " problem=" + report.problem());
                return;
            }
            if (!report.crossedWater()) {
                helper.fail("跨水坑路径应如实报告 crossedWater=true");
                return;
            }
            if (!session.bot.onGround() || session.bot.isInWater()) {
                helper.fail("到达东岸后角色应站实干地，onGround=" + session.bot.onGround()
                        + " inWater=" + session.bot.isInWater());
                return;
            }
            helper.succeed();
        });
    }

    /** 场景 5：浅坑垫临时方块出坑并记账，随后在受保护封闭石室内快速报 noRouteFromHere 且不拆墙。 */
    public static void botPillarsOutOfShallowPitAndRefusesProtectedRoom(GameTestHelper helper) {
        fillFlatFloor(helper, 15, 1);
        // 左侧高台（x=1..8, z=4..10, y=2..3），在 (4, 2..3, 7) 留 1x1、2 格深浅坑（脚底在 y=2，坑口站位 y=4）。
        for (int x = 1; x <= 8; x++) {
            for (int z = 4; z <= 10; z++) {
                if (x == 4 && z == 7) continue;
                helper.setBlock(x, 2, z, Blocks.STONE);
                helper.setBlock(x, 3, z, Blocks.STONE);
            }
        }
        BlockPos pitBottom = helper.absolutePos(new BlockPos(4, 2, 7));
        BlockPos pitExitGoal = helper.absolutePos(new BlockPos(7, 4, 7));

        BotSession pitSession = spawnSession(helper, "NavPit", pitBottom, null);
        if (pitSession == null) return;
        pitSession.bot.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 8));
        pitSession.bot.getInventory().selected = 0;

        WalkRun escapeRun = pitSession.driver.start(GoalCompiler.standOn(pitExitGoal), TerrainPermit.TEMPORARY);
        driveWalkUntilTerminal(helper, pitSession, escapeRun, 260, pitReport -> {
            if (pitReport.state() != WalkReport.State.ARRIVED || !pitExitGoal.equals(pitReport.feet())) {
                helper.fail("浅坑垫块未能脱困到达坑外高台：state=" + pitReport.state()
                        + " feet=" + pitReport.feet() + " problem=" + pitReport.problem());
                return;
            }
            if (pitSession.driver.placedDuringCurrentWalk().isEmpty()) {
                helper.fail("浅坑垫块脱困后 ReadsPlacedBlocks 应记录放下的临时方块坐标");
                return;
            }
            verifyProtectedClosedStoneRoom(helper);
        });
    }

    private static void verifyProtectedClosedStoneRoom(GameTestHelper helper) {
        // 右侧（x=10..14, z=5..9, y=2..4）建封闭圆石石室，内部空腔 (11..13, 2..3, 6..8)，并用 Protection 整区保护。
        for (int x = 10; x <= 14; x++) {
            for (int z = 5; z <= 9; z++) {
                for (int y = 2; y <= 4; y++) {
                    boolean interior = x >= 11 && x <= 13 && z >= 6 && z <= 8 && y <= 3;
                    helper.setBlock(x, y, z, interior ? Blocks.AIR : Blocks.COBBLESTONE);
                }
            }
        }
        BlockPos roomCenter = helper.absolutePos(new BlockPos(12, 2, 7));
        BlockPos wallSample = helper.absolutePos(new BlockPos(10, 2, 7));
        BlockPos outsideGoal = helper.absolutePos(new BlockPos(2, 4, 7));

        String dim = helper.getLevel().dimension().location().toString();
        RememberedRegion roomRegion = new RememberedRegion(
                "受保护石室",
                new WorldPosition(roomCenter.getX(), roomCenter.getY(), roomCenter.getZ(), dim),
                5);
        Protection protection = new Protection(
                (dimension, x, y, z) -> Optional.empty(),
                () -> List.of(roomRegion),
                new ReadsRememberedPlaces() {
                    @Override public Optional<WorldPosition> place(String name) { return Optional.empty(); }
                    @Override public Map<String, WorldPosition> places() { return Map.of(); }
                },
                "test-bot");

        BotSession roomSession = spawnSession(helper, "NavRoom", roomCenter, protection);
        if (roomSession == null) return;
        roomSession.bot.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
        roomSession.bot.getInventory().selected = 0;

        WalkRun blockedRun = roomSession.driver.start(GoalCompiler.standOn(outsideGoal), TerrainPermit.ANY);
        driveWalkUntilTerminal(helper, roomSession, blockedRun, 120, report -> {
            if (report.state() != WalkReport.State.FAILED || !report.noRouteFromHere()) {
                helper.fail("受保护封闭石室应以 noRouteFromHere 失败，实际 state=" + report.state()
                        + " noRouteFromHere=" + report.noRouteFromHere());
                return;
            }
            if (!helper.getLevel().getBlockState(wallSample).is(Blocks.COBBLESTONE)) {
                helper.fail("受保护石室墙面不应被破坏，实际状态=" + helper.getLevel().getBlockState(wallSample));
                return;
            }
            helper.succeed();
        });
    }

    private static void fillFlatFloor(GameTestHelper helper, int size, int floorY) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                helper.setBlock(x, floorY, z, Blocks.STONE);
            }
        }
    }

    private static BotSession spawnSession(GameTestHelper helper, String name, BlockPos spawnPos,
                                           Protection protection) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        UUID botId = UUID.randomUUID();
        ServerBotRoster.WakeResult wake = roster.wake(
                new GameProfile(botId, name), new ServerBotRoster.WakeOptions(4, null));
        if (!wake.spawned() || wake.bot() == null) {
            helper.fail("唤醒导航测试角色失败：" + wake.message());
            return null;
        }
        ServerBotPlayer bot = wake.bot();
        bot.setGameMode(GameType.SURVIVAL);
        bot.teleportTo(level, spawnPos.getX() + 0.5, spawnPos.getY(), spawnPos.getZ() + 0.5, 0.0F, 0.0F);
        bot.setDeltaMovement(Vec3.ZERO);

        ServerBotMenuActions menuActions = new ServerBotMenuActions();
        ServerBotInteractionSender sender = new ServerBotInteractionSender(menuActions);
        PlayerInput input = smoothBotInput(bot);
        StandingFacing facing = new StandingFacing();
        Object sessionToken = new Object();
        AtomicReference<PlayerContext> activeContext = new AtomicReference<>();

        Interactions interactions = new Interactions(null);
        ClientMovesToMainhand hands = new ClientMovesToMainhand(activeContext::get);
        ItemsToKeep keepNothingExtra = itemId -> 0;
        // 障碍服务装上空的一份联动来源：原版硬碰撞实体源（船、潜影贝等）由服务自动排前，场景里对它们的避让与原先一致。
        NavigationObstacles obstacles = new NavigationObstacles();
        obstacles.install(List.of());
        WalkDriverDependencies deps = WalkDriverDependencies.ofServerDefaults(
                interactions, hands, DigToolRule.HELD, protection, Set::of, () -> keepNothingExtra,
                obstacles, Set::of);
        ServerWalkDriver driver = new ServerWalkDriver(activeContext::get, deps);
        return new BotSession(roster, botId, bot, level, server, sessionToken, input, sender,
                menuActions, facing, activeContext, driver);
    }

    private static void driveWalkUntilTerminal(GameTestHelper helper, BotSession session, WalkRun run,
                                               int maxTicks, Consumer<WalkReport> onTerminal) {
        AtomicInteger elapsed = new AtomicInteger();
        AtomicBoolean done = new AtomicBoolean();
        stepWalkLoop(helper, session, run, maxTicks, elapsed, done, onTerminal);
    }

    private static void stepWalkLoop(GameTestHelper helper, BotSession session, WalkRun run,
                                     int maxTicks, AtomicInteger elapsed, AtomicBoolean done,
                                     Consumer<WalkReport> onTerminal) {
        if (done.get()) return;
        int tickCount = elapsed.incrementAndGet();
        long tick = session.server.getTickCount();
        ServerBotPlayerContext ctx = new ServerBotPlayerContext(
                session.bot, session.level, session.sessionToken, session.input, session.sender,
                session.menuActions, session.facing, tick - 20L, tick, Long.MIN_VALUE, 0L, ignored -> {});
        session.activeContext.set(ctx);
        try {
            session.sender.advance(ctx);
            run.tick(new SimpleTick(tick, ctx));
        } finally {
            ctx.expire();
            session.activeContext.set(null);
        }

        WalkReport report = run.report();
        boolean terminal = report.state() == WalkReport.State.ARRIVED
                || report.state() == WalkReport.State.STOPPED
                || report.state() == WalkReport.State.FAILED;
        if (terminal) {
            if (done.compareAndSet(false, true)) {
                try {
                    onTerminal.accept(report);
                } finally {
                    session.close();
                }
            }
            return;
        }
        if (tickCount >= maxTicks) {
            if (done.compareAndSet(false, true)) {
                session.close();
                helper.fail("导航在 " + maxTicks + " 刻内未结束，最后状态=" + report.state()
                        + " feet=" + report.feet() + " pos=" + session.bot.position());
            }
            return;
        }
        helper.runAfterDelay(1, () -> stepWalkLoop(helper, session, run, maxTicks, elapsed, done, onTerminal));
    }

    // 贴近生产环境的平滑转头输入适配：移动输入保留 2 刻容错，视角按 ServerBotMoveInput 角速度平滑收敛。
    private static PlayerInput smoothBotInput(ServerBotPlayer bot) {
        return new PlayerInput() {
            @Override public boolean automationOwnsControls() { return !bot.isRemoved(); }
            @Override public boolean humanTookOver() { return false; }

            @Override public void applyMovement(Movement movement, long requestTick) {
                bot.moveInput().setMovement(movement.forward(), movement.strafe(),
                        movement.jumping(), movement.sneaking(), movement.sprinting(), 2);
            }

            @Override public void requestLook(float yaw, float pitch, long requestTick) {
                bot.moveInput().setLookTarget(yaw, pitch);
            }

            @Override public void alignLook(float yaw, float pitch, long requestTick) {
                bot.moveInput().clearLookTarget();
                bot.setYRot(Mth.wrapDegrees(yaw));
                bot.setXRot(Mth.clamp(pitch, -90.0F, 90.0F));
                bot.setYHeadRot(bot.getYRot());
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

    private record SimpleTick(long gameTick, PlayerContext player) implements TickContext {}

    private record BotSession(
            ServerBotRoster roster,
            UUID botId,
            ServerBotPlayer bot,
            ServerLevel level,
            MinecraftServer server,
            Object sessionToken,
            PlayerInput input,
            ServerBotInteractionSender sender,
            ServerBotMenuActions menuActions,
            StandingFacing facing,
            AtomicReference<PlayerContext> activeContext,
            ServerWalkDriver driver) implements AutoCloseable {

        @Override public void close() {
            driver.close();
            roster.sleep(botId, ServerBotRoster.SleepMode.FORCE, "nav_gametest_done");
        }
    }
}
