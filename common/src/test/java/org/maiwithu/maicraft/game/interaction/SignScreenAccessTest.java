// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.SharedConstants;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.network.FilteredText;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.ClientSignEditor;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.ClientCommandTree;

/** 服务端告示牌编辑入口与操作端的离线单测：验证编辑权校验、逐行写入、完成落盘、释放编辑锁与异常清理。 */
class SignScreenAccessTest {

    @BeforeAll
    static void 引导方块注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 服务端告示牌编辑权校验拒绝上蜡越距与他人锁定的告示牌() {
        UUID botId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        SignBlockEntity sign = new StubSignBlockEntity(BlockPos.ZERO);

        assertFalse(SignScreenAccess.canServerEditSign(null, botId, false));
        assertFalse(SignScreenAccess.canServerEditSign(sign, botId, false), "未持有编辑锁时不得编辑");

        sign.setAllowedPlayerEditor(otherId);
        assertFalse(SignScreenAccess.canServerEditSign(sign, botId, false), "他人持有编辑锁时不得编辑");

        sign.setAllowedPlayerEditor(botId);
        assertTrue(SignScreenAccess.canServerEditSign(sign, botId, false));
        assertFalse(SignScreenAccess.canServerEditSign(sign, botId, true), "角色走远后不得继续编辑");

        sign.setWaxed(true);
        assertFalse(SignScreenAccess.canServerEditSign(sign, botId, false), "已上蜡的告示牌不得编辑");
    }

    @Test
    void 服务端告示牌写入并按完成后提交四行文本并释放编辑锁() {
        UUID botId = UUID.randomUUID();
        SignBlockEntity sign = new StubSignBlockEntity(new BlockPos(3, 64, -2));
        sign.setText(new SignText().setMessage(0, Component.literal("旧标题")), true);
        sign.setAllowedPlayerEditor(botId);

        List<String> committed = new ArrayList<>();
        AtomicInteger closedCalls = new AtomicInteger();

        SignScreenAccess.EditingScreen screen = SignScreenAccess.forServerSign(
                sign,
                true,
                botId,
                lines -> {
                    for (FilteredText line : lines) {
                        committed.add(line.raw());
                    }
                },
                closedCalls::incrementAndGet);

        ClientSignEditor editor = new ClientSignEditor(screen);
        assertTrue(editor.editScreenOpen());
        assertEquals(List.of("旧标题", "", "", ""), editor.frontText().orElseThrow());

        editor.typeLine(0, "仓储区");
        editor.typeLine(1, "圆石与原木");
        editor.pressDone();

        assertFalse(editor.editScreenOpen(), "按完成后编辑界面应标记为已关闭");
        assertEquals(List.of("仓储区", "圆石与原木", "", ""), committed);
        assertEquals(List.of("仓储区", "圆石与原木", "", ""), editor.frontText().orElseThrow());
        assertNull(sign.getPlayerWhoMayEdit(), "按完成后必须释放告示牌编辑锁");
        assertEquals(1, closedCalls.get(), "按完成后必须清理角色上的告示牌编辑会话");
    }

    @Test
    void 服务端告示牌提交异常时仍释放编辑锁并清理会话() {
        UUID botId = UUID.randomUUID();
        SignBlockEntity sign = new StubSignBlockEntity(BlockPos.ZERO);
        sign.setAllowedPlayerEditor(botId);
        AtomicInteger closedCalls = new AtomicInteger();

        SignScreenAccess.EditingScreen screen = SignScreenAccess.forServerSign(
                sign,
                false,
                botId,
                lines -> {
                    throw new IllegalStateException("模拟提交异常");
                },
                closedCalls::incrementAndGet);

        assertFalse(screen.frontSide());
        assertThrows(IllegalStateException.class, screen::close);
        assertNull(sign.getPlayerWhoMayEdit(), "提交抛异常后仍必须释放编辑锁");
        assertEquals(1, closedCalls.get(), "提交抛异常后仍必须清理编辑会话");
    }

    @Test
    void 空上下文或空角色时双端入口早退且绝不穿透客户端单例() {
        PlayerContext emptyPlayer = new PlayerContext() {
            @Override public LocalPlayer localPlayer() {
                throw new AssertionError("空角色上下文不应穿透触发客户端 localPlayer()");
            }

            @Override public Player player() { return null; }
            @Override public Level gameLevel() { return null; }
            @Override public PlayerInput input() { return null; }
            @Override public InteractionSender interactionSender() { return null; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return true; }
            @Override public boolean tryClaimInteraction() { return true; }
        };

        // SignScreenAccess、UseKeyPress、ClientCommandTree 在 context == null 或 player == null 时均直接返回安全默认值。
        assertTrue(SignScreenAccess.current(null).isEmpty());
        assertTrue(SignScreenAccess.current(emptyPlayer).isEmpty());
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.signEditorScreenOpened().observe(null));
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.signEditorScreenOpened().observe(emptyPlayer));

        UseKeyPress keys = new UseKeyPress();
        assertFalse(keys.aimsAtNothing(null, () -> null));
        assertFalse(keys.aimsAtNothing(emptyPlayer, () -> null));
        assertFalse(keys.worldInFront(null));
        assertFalse(keys.worldInFront(emptyPlayer));
        keys.press(null);
        keys.press(emptyPlayer);

        ClientCommandTree tree = new ClientCommandTree();
        assertFalse(tree.offered(null, "suicide"));
        assertFalse(tree.offered(emptyPlayer, "suicide"));
        assertFalse(tree.adminOnly(null, "kill"));
        assertFalse(tree.adminOnly(emptyPlayer, "kill"));
    }

    /** 离线告示牌方块实体替身：脱离真实世界实例读写正反面文本与上蜡状态，避免无世界时调用广播空指针。 */
    private static final class StubSignBlockEntity extends SignBlockEntity {
        private SignText front = new SignText();
        private SignText back = new SignText();
        private boolean waxed;

        private StubSignBlockEntity(BlockPos pos) {
            super(pos, Blocks.OAK_SIGN.defaultBlockState());
        }

        @Override public SignText getText(boolean isFrontText) {
            return isFrontText ? front : back;
        }

        @Override public boolean setText(SignText text, boolean isFrontText) {
            if (isFrontText) {
                front = text;
            } else {
                back = text;
            }
            return true;
        }

        @Override public boolean isWaxed() {
            return waxed;
        }

        @Override public boolean setWaxed(boolean value) {
            waxed = value;
            return true;
        }
    }
}
