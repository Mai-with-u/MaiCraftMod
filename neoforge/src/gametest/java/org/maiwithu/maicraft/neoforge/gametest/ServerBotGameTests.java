// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.gametest;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.gametest.ServerBotControlGameChecks;
import org.maiwithu.maicraft.gametest.ServerBotGameChecks;
import org.maiwithu.maicraft.gametest.ServerBotMvpGameChecks;
import org.maiwithu.maicraft.gametest.ServerBotNavigationGameChecks;
import org.maiwithu.maicraft.gametest.ServerBotStageThreeGameChecks;
import org.maiwithu.maicraft.gametest.ServerBotStageTwoAbilitiesGameChecks;
import org.maiwithu.maicraft.gametest.ServerBotStageTwoGameChecks;

/**
 * 服务端角色本体、物理驱动、同 UUID 原子交接与控制端点的 NeoForge 游戏内测试登记入口。
 */
@GameTestHolder(ModIdentity.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ServerBotGameTests {

    @GameTest(template = "empty9x7x9", timeoutTicks = 100)
    public static void botSpawnsIntoPlayerListAndInterceptsFeedback(GameTestHelper helper) {
        ServerBotGameChecks.botSpawnsIntoPlayerListAndInterceptsFeedback(helper);
    }

    @GameTest(template = "empty9x7x9", timeoutTicks = 100)
    public static void botMovesWithServerPhysicsAndLandsOnFloor(GameTestHelper helper) {
        ServerBotGameChecks.botMovesWithServerPhysicsAndLandsOnFloor(helper);
    }

    @GameTest(template = "empty9x7x9", timeoutTicks = 100)
    public static void realPlayerLoginAtomicallyHandoversAndKeepsArchive(GameTestHelper helper) {
        ServerBotGameChecks.realPlayerLoginAtomicallyHandoversAndKeepsArchive(helper);
    }

    @GameTest(template = "empty9x7x9", timeoutTicks = 200)
    public static void controlHttpCommandScheduleAndHandoverEvents(GameTestHelper helper) {
        ServerBotControlGameChecks.controlHttpCommandScheduleAndHandoverEvents(helper);
    }

    @GameTest(template = "empty9x7x9", timeoutTicks = 200)
    public static void listeningSocketSwitchMovesServiceConfigAndKeepsAccounts(GameTestHelper helper) {
        ServerBotControlGameChecks.listeningSocketSwitchMovesServiceConfigAndKeepsAccounts(helper);
    }

    @GameTest(template = "empty9x7x9", timeoutTicks = 800)
    public static void serverBotMvpElevenAbilitiesAndOnlineStateGate(GameTestHelper helper) {
        ServerBotMvpGameChecks.serverBotMvpElevenAbilitiesAndOnlineStateGate(helper);
    }

    @GameTest(template = "empty9x7x9", timeoutTicks = 200)
    public static void botBreaksBlockAttacksEntityAndConfirmsDrops(GameTestHelper helper) {
        ServerBotStageTwoGameChecks.botBreaksBlockAttacksEntityAndConfirmsDrops(helper);
    }

    // 该测试会改写全局昼夜时刻到夜晚，放进独立批次避免与默认批次的白天测试并发争抢昼夜触发自动备床。
    @GameTest(template = "empty9x7x9", batch = "server_bot_bed_safety", timeoutTicks = 200)
    public static void botBedSafetyLadderClimbAndWaterSwim(GameTestHelper helper) {
        ServerBotStageTwoGameChecks.botBedSafetyLadderClimbAndWaterSwim(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 320)
    public static void botWalksAroundCornerWallWithServerWalkDriver(GameTestHelper helper) {
        ServerBotNavigationGameChecks.botWalksAroundCornerWallWithServerWalkDriver(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 320)
    public static void botClimbsStairsAndSlabsWithServerWalkDriver(GameTestHelper helper) {
        ServerBotNavigationGameChecks.botClimbsStairsAndSlabsWithServerWalkDriver(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 320)
    public static void botOpensWoodenDoorAndPassesWithoutBreaking(GameTestHelper helper) {
        ServerBotNavigationGameChecks.botOpensWoodenDoorAndPassesWithoutBreaking(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 400)
    public static void botSwimsAcrossWaterPoolAndClimbsOntoShore(GameTestHelper helper) {
        ServerBotNavigationGameChecks.botSwimsAcrossWaterPoolAndClimbsOntoShore(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 440)
    public static void botPillarsOutOfShallowPitAndRefusesProtectedRoom(GameTestHelper helper) {
        ServerBotNavigationGameChecks.botPillarsOutOfShallowPitAndRefusesProtectedRoom(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 700)
    public static void serverBotTravelThroughDoorFindAndExplore(GameTestHelper helper) {
        ServerBotStageTwoAbilitiesGameChecks.serverBotTravelThroughDoorFindAndExplore(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 500)
    public static void serverBotFollowMovingPlayerAndKeepPace(GameTestHelper helper) {
        ServerBotStageTwoAbilitiesGameChecks.serverBotFollowMovingPlayerAndKeepPace(helper);
    }

    // 睡觉测试需要独占改写昼夜时刻，放进独立批次，避免与默认批次里其他改时间的床测试并发争抢昼夜。
    @GameTest(template = "empty15x9x15", batch = "server_bot_sleep", timeoutTicks = 500)
    public static void serverBotSleepDayRefusalAndNightSuccess(GameTestHelper helper) {
        ServerBotStageTwoAbilitiesGameChecks.serverBotSleepDayRefusalAndNightSuccess(helper);
    }

    @GameTest(template = "empty15x9x15", timeoutTicks = 700)
    public static void serverBotFightAndSelfDefenseAgainstHostile(GameTestHelper helper) {
        ServerBotStageTwoAbilitiesGameChecks.serverBotFightAndSelfDefenseAgainstHostile(helper);
    }

    // 阶段三三项端到端验收涉及权威库读写、同 UUID 交接与多步施工，分批独立运行避免并发干扰。
    @GameTest(template = "empty15x9x15", batch = "server_bot_stage3_core", timeoutTicks = 1200)
    public static void serverBotStageThreeCoreEndToEndLoop(GameTestHelper helper) {
        ServerBotStageThreeGameChecks.serverBotStageThreeCoreEndToEndLoop(helper);
    }

    @GameTest(template = "empty15x9x15", batch = "server_bot_stage3_sync", timeoutTicks = 800)
    public static void serverBotStageThreeWorldStateSyncAndHandover(GameTestHelper helper) {
        ServerBotStageThreeGameChecks.serverBotStageThreeWorldStateSyncAndHandover(helper);
    }

    @GameTest(template = "empty15x9x15", batch = "server_bot_stage3_ext", timeoutTicks = 1000)
    public static void serverBotStageThreeExtendedAbilitiesAndQuickActions(GameTestHelper helper) {
        ServerBotStageThreeGameChecks.serverBotStageThreeExtendedAbilitiesAndQuickActions(helper);
    }
}
