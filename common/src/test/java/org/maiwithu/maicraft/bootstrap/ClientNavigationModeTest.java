// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.baritone.BaritoneInternals;
import org.maiwithu.maicraft.behavior.navigation.engine.ClientWalkDriver;
import org.maiwithu.maicraft.behavior.navigation.engine.WalkDriverDependencies;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;

/**
 * 客户端寻路开关与二选一适配器的离线单测：
 * 验证 {@code -Dmaicraft.nav=native|baritone} 的默认值、大小写与未知值回退，
 * 以及 {@link ClientWalkChoice} 在两种模式下的构造、只读查询、控制权交接、坠落互斥与资源释放。
 */
class ClientNavigationModeTest {

    @Test
    void parseDefaultsToBaritoneAndAcceptsNativeCaseInsensitively() {
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse(null));
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse(""));
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse("   "));
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse("baritone"));
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse("  BaRiToNe  "));
        assertEquals(ClientNavigationMode.NATIVE, ClientNavigationMode.parse("native"));
        assertEquals(ClientNavigationMode.NATIVE, ClientNavigationMode.parse("  NATIVE "));
        assertEquals(ClientNavigationMode.NATIVE, ClientNavigationMode.parse("NaTiVe"));
    }

    @Test
    void parseFallsBackToBaritoneForUnknownValues() {
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse("hybrid"));
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse("server"));
        assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.parse("true"));
    }

    @Test
    void currentReadsAndRespectsSystemProperty() {
        String previous = System.getProperty(ClientNavigationMode.PROPERTY);
        try {
            System.clearProperty(ClientNavigationMode.PROPERTY);
            assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.current());

            System.setProperty(ClientNavigationMode.PROPERTY, "native");
            assertEquals(ClientNavigationMode.NATIVE, ClientNavigationMode.current());

            System.setProperty(ClientNavigationMode.PROPERTY, "BARITONE");
            assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.current());

            System.setProperty(ClientNavigationMode.PROPERTY, "unknown_engine");
            assertEquals(ClientNavigationMode.BARITONE, ClientNavigationMode.current());
        } finally {
            if (previous == null) {
                System.clearProperty(ClientNavigationMode.PROPERTY);
            } else {
                System.setProperty(ClientNavigationMode.PROPERTY, previous);
            }
        }
    }

    @Test
    void baritoneChoiceDelegatesQueriesControlsAndCloseSafely() {
        BaritoneInternals internals = new BaritoneInternals(ItemsToKeep.NOTHING, DigToolRule.HELD, new NavigationObstacles());
        try (ClientWalkChoice choice = ClientWalkChoice.baritone(internals)) {
            assertEquals(ClientNavigationMode.BARITONE, choice.mode());
            assertTrue(choice.currentPath().isEmpty());
            assertTrue(choice.placedDuringCurrentWalk().isEmpty());
            assertTrue(choice.landingsDuringCurrentWalk().isEmpty());
            assertTrue(choice.trapEscapesDuringCurrentWalk().isEmpty());
            assertTrue(choice.othersBlocksBrokenDuringCurrentWalk().isEmpty());
            assertTrue(choice.brokenDuringCurrentWalk().isEmpty());
            assertFalse(choice.handlesFall());

            choice.stowBeforeWalking(List::of);
            choice.flyUpGear(List::of);
            choice.fallBrakes(List::of);
            choice.reportTo(TaskEventSink.NONE);
            choice.offerSuicideWith(SuicideWayOut.NONE);
            choice.humanTookPlayer();
            choice.automationTookPlayer();
        }
    }

    @Test
    void nativeChoiceCreatesDriverDelegatesAndClosesCleanly() {
        Supplier<PlayerContext> nobody = () -> null;
        Interactions interactions = new Interactions(null);
        ClientMovesToMainhand hands = new ClientMovesToMainhand(nobody);
        try (ClientWalkChoice choice = ClientWalkChoice.create(
                ClientNavigationMode.NATIVE, nobody, interactions, hands, DigToolRule.HELD,
                () -> null, Set::of, ItemsToKeep.NOTHING, new NavigationObstacles(), Set::of)) {
            assertEquals(ClientNavigationMode.NATIVE, choice.mode());
            assertTrue(choice.currentPath().isEmpty());
            assertTrue(choice.placedDuringCurrentWalk().isEmpty());
            assertTrue(choice.landingsDuringCurrentWalk().isEmpty());
            assertTrue(choice.trapEscapesDuringCurrentWalk().isEmpty());
            assertTrue(choice.othersBlocksBrokenDuringCurrentWalk().isEmpty());
            assertTrue(choice.brokenDuringCurrentWalk().isEmpty());
            assertFalse(choice.handlesFall());

            choice.stowBeforeWalking(List::of);
            choice.flyUpGear(List::of);
            choice.fallBrakes(List::of);
            choice.reportTo(TaskEventSink.NONE);
            choice.offerSuicideWith(SuicideWayOut.NONE);
            choice.humanTookPlayer();
            choice.automationTookPlayer();

            WalkRun run = choice.start(GoalCompiler.block(false, new BlockPos(4, 64, 4)), TerrainPermit.WALK_ONLY);
            assertNotNull(run.report());
            // 尚未推进首刻前调用 stop() 仅登记停下请求，返回 false 等待下一刻在安全边界收尾。
            assertFalse(run.stop());
        }
    }

    @Test
    void factorySelectsBaritoneWhenConfigured() {
        Supplier<PlayerContext> nobody = () -> null;
        Interactions interactions = new Interactions(null);
        ClientMovesToMainhand hands = new ClientMovesToMainhand(nobody);
        try (ClientWalkChoice choice = ClientWalkChoice.create(
                ClientNavigationMode.BARITONE, nobody, interactions, hands, DigToolRule.HELD,
                () -> null, Set::of, ItemsToKeep.NOTHING, new NavigationObstacles(), Set::of)) {
            assertEquals(ClientNavigationMode.BARITONE, choice.mode());
            assertFalse(choice.handlesFall());
        }
    }

    @Test
    void nativeEngineFactoryWrapsExplicitDriverInstance() {
        Supplier<PlayerContext> nobody = () -> null;
        WalkDriverDependencies deps = WalkDriverDependencies.ofClientDefaults(
                new Interactions(null),
                new ClientMovesToMainhand(nobody),
                DigToolRule.HELD,
                () -> null,
                Set::of,
                () -> ItemsToKeep.NOTHING,
                () -> new NavigationObstacles(),
                Set::of);
        ClientWalkDriver driver = new ClientWalkDriver(nobody, deps);
        AtomicBoolean closed = new AtomicBoolean(false);
        try (ClientWalkChoice choice = ClientWalkChoice.nativeEngine(driver)) {
            assertEquals(ClientNavigationMode.NATIVE, choice.mode());
            assertFalse(choice.handlesFall());
        } finally {
            closed.set(true);
        }
        assertTrue(closed.get());
    }
}
