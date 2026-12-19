// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.nio.file.Path;
import java.util.function.Supplier;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 决策旁路记录的总入口：默认关闭；只有显式用启动参数 {@code -Dmaicraft.decision-log.dir=<目录>}
 * 指一个调试实例本地目录时才写日志，目录下再按存档编号与角色分开，不让一次调试的日志混进正式存档或别的人。
 */
public final class DecisionLogs {

    /** 打开决策日志的启动参数：给了本地目录才开，空着不开。 */
    public static final String DIRECTORY_PROPERTY = "maicraft.decision-log.dir";

    private DecisionLogs() {}

    /**
     * 按启动参数决定开不开旁路日志。
     *
     * @param worldKey  当前存档或服务器的编号：日志按它分目录
     * @param character 当刻角色：写的时候取角色 UUID 分文件，取不到就落 unknown
     */
    public static DecisionLog optIn(String worldKey, Supplier<PlayerContext> character) {
        String configured = System.getProperty(DIRECTORY_PROPERTY, "").trim();
        if (configured.isEmpty()) return DecisionLog.NONE;
        String world = worldKey == null || worldKey.isBlank() ? "unknown" : worldKey;
        return new JsonlDecisionLog(Path.of(configured), world, () -> characterName(character));
    }

    // 角色只写 UUID 作文件名：不写聊天、账号名或别的东西；读不到当前角色时落 unknown。
    private static String characterName(Supplier<PlayerContext> character) {
        try {
            PlayerContext current = character == null ? null : character.get();
            if (current == null || current.player() == null) return "unknown";
            return String.valueOf(current.player().getUUID());
        } catch (RuntimeException unavailable) {
            return "unknown";
        }
    }
}
