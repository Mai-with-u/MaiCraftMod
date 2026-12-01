// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.world.level.block.entity.SignBlockEntity;

import org.maiwithu.maicraft.game.mixin.AbstractSignEditScreenAccessor;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.network.SignEditSession;

/**
 * 告示牌编辑界面的双端读写入口：此刻开着的编辑界面给出一把手，写字与按完成都在这把手上做。
 *
 * <p>客户端走原生编辑界面行缓冲并在关闭时发包给服务端；纯服务端模式读取服务端角色捕获的告示牌会话，
 * 按完成时经原版 {@link SignBlockEntity#updateSignText} 写入四行文本、标记脏盘、广播方块更新并释放编辑锁，
 * 且用惰性内部类隔离客户端屏幕类型，避免专用服务端触发类加载失败。
 */
public final class SignScreenAccess {

    /** 开着的编辑界面的一把手：行缓冲、正反面、方块上已有的字、关闭。 */
    public interface EditingScreen {
        /** 界面的四行行缓冲，写字直接改进去；按完成时游戏把这几行发出去。 */
        String[] messages();

        /** 编辑的是正面吗。 */
        boolean frontSide();

        /** 方块上此刻已有的字，逐行（编辑前的原文）。 */
        List<String> existingLines();

        /** 按完成，退出编辑界面。 */
        void close();
    }

    private SignScreenAccess() {}

    /** 此刻客户端开着的告示牌编辑界面；没开时给空。 */
    public static Optional<EditingScreen> current() {
        return ClientOnly.current();
    }

    /**
     * 双端获取当前开着的告示牌编辑界面：上下文或角色为空时直接返回空（避免专用服触发客户端类加载）；
     * 服务端上下文读取角色捕获的告示牌会话并校验距离与编辑锁，客户端上下文走原生编辑界面。
     */
    public static Optional<EditingScreen> current(PlayerContext context) {
        if (context == null || context.player() == null) {
            return Optional.empty();
        }
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return currentOnServer(serverPlayer);
        }
        return ClientOnly.current();
    }

    // 服务端路径：先核对角色记录的编辑目标仍在当前已加载世界里、未上蜡且仍持有编辑锁，才交出操作把手。
    private static Optional<EditingScreen> currentOnServer(ServerPlayer player) {
        if (!(player instanceof SignEditSession session)) {
            return Optional.empty();
        }
        Optional<SignEditSession.Target> active = session.activeSignEdit();
        if (active.isEmpty()) {
            return Optional.empty();
        }
        ServerLevel level = player.serverLevel();
        BlockPos pos = active.get().pos();
        if (level == null || !level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof SignBlockEntity sign)) {
            session.clearSignEdit();
            return Optional.empty();
        }
        if (!canServerEditSign(sign, player.getUUID(), sign.playerIsTooFarAwayToEdit(player.getUUID()))) {
            session.clearSignEdit();
            return Optional.empty();
        }
        return Optional.of(forServerSign(player, sign, active.get().frontSide(), session::clearSignEdit));
    }

    /** 服务端告示牌编辑有效性纯判断：未上蜡、编辑锁归属本角色且未走远时允许继续编辑。 */
    static boolean canServerEditSign(SignBlockEntity sign, UUID editorId, boolean tooFarAway) {
        return sign != null
                && editorId != null
                && !sign.isWaxed()
                && !tooFarAway
                && editorId.equals(sign.getPlayerWhoMayEdit());
    }

    /** 为服务端告示牌会话构造操作把手：完成时再次校验距离并走原版 updateSignText 写字、广播更新并释放编辑锁。 */
    static EditingScreen forServerSign(ServerPlayer player, SignBlockEntity sign, boolean frontSide, Runnable onClose) {
        Objects.requireNonNull(player, "player");
        return forServerSign(sign, frontSide, player.getUUID(), lines -> {
            // 与原版服务端更新告示牌包处理对齐：按完成落盘当刻再次核对交互距离，中途走远则放弃写入。
            if (!sign.playerIsTooFarAwayToEdit(player.getUUID())) {
                sign.updateSignText(player, frontSide, lines);
            }
        }, onClose);
    }

    /** 可离线测试的服务端告示牌编辑把手构造器：封装四行缓冲、关闭落盘提交、编辑锁释放与会话清理。 */
    static EditingScreen forServerSign(SignBlockEntity sign, boolean frontSide, UUID editorId,
                                       Consumer<List<FilteredText>> commit, Runnable onClose) {
        Objects.requireNonNull(sign, "sign");
        Objects.requireNonNull(editorId, "editorId");
        Objects.requireNonNull(commit, "commit");
        Runnable closeHook = onClose == null ? () -> {} : onClose;
        String[] buffer = readLinesArray(sign, frontSide);
        return new EditingScreen() {
            @Override public String[] messages() {
                return buffer;
            }

            @Override public boolean frontSide() {
                return frontSide;
            }

            @Override public List<String> existingLines() {
                return readLinesList(sign, frontSide);
            }

            @Override public void close() {
                List<FilteredText> filtered = new ArrayList<>(4);
                for (int line = 0; line < 4; line++) {
                    String value = line < buffer.length && buffer[line] != null ? buffer[line] : "";
                    filtered.add(FilteredText.passThrough(value));
                }
                try {
                    // 走原版 updateSignText：核对未上蜡与编辑锁 -> setText/setChanged -> sendBlockUpdated -> 释放编辑锁。
                    commit.accept(filtered);
                } finally {
                    if (editorId.equals(sign.getPlayerWhoMayEdit())) {
                        sign.setAllowedPlayerEditor(null);
                    }
                    closeHook.run();
                }
            }
        };
    }

    private static String[] readLinesArray(SignBlockEntity sign, boolean frontSide) {
        List<String> lines = readLinesList(sign, frontSide);
        return lines.toArray(new String[4]);
    }

    private static List<String> readLinesList(SignBlockEntity sign, boolean frontSide) {
        var text = sign.getText(frontSide);
        List<String> lines = new ArrayList<>(4);
        for (int line = 0; line < 4; line++) {
            lines.add(text.getMessage(line, false).getString());
        }
        return List.copyOf(lines);
    }

    /** 仅客户端侧的原生告示牌编辑界面读取：惰性隔离客户端类引用，防止专用服务端触发类加载失败。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static Optional<EditingScreen> current() {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft != null && minecraft.screen instanceof AbstractSignEditScreen screen) {
                AbstractSignEditScreenAccessor access = (AbstractSignEditScreenAccessor) (Object) screen;
                return Optional.of(new EditingScreen() {
                    @Override public String[] messages() {
                        return access.maicraft$getMessages();
                    }

                    @Override public boolean frontSide() {
                        return access.maicraft$getIsFrontText();
                    }

                    @Override public List<String> existingLines() {
                        return readLinesList(access.maicraft$getSign(), access.maicraft$getIsFrontText());
                    }

                    @Override public void close() {
                        screen.onClose();
                    }
                });
            }
            return Optional.empty();
        }
    }
}
