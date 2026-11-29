// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.gametest;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.gametest.ServerBotGameChecks;

/**
 * 服务端角色本体、物理驱动与同 UUID 原子交接的 NeoForge 游戏内测试登记入口。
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
}
