// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ftbquests;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.TeamData;
import net.minecraft.Util;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.compat.ftbquests.QuestBook;

/**
 * FTB 任务的服务端读写实现：在纯服务端模式下直接读取 {@link ServerQuestFile#INSTANCE} 与角色所属队伍的权威进度，
 * 零客户端依赖、零反射，与客户端读取实现共用同一套任务书快照翻译逻辑。
 */
public final class FtbQuestsServerReads {

    private final Supplier<ServerPlayer> playerSupplier;

    public FtbQuestsServerReads(Supplier<ServerPlayer> playerSupplier) {
        this.playerSupplier = Objects.requireNonNull(playerSupplier, "playerSupplier");
    }

    /** 读取当前服务端角色可见的任务书权威快照：实现 QuestBook.read。 */
    public QuestBook.Snapshot read() {
        ServerPlayer player = playerSupplier.get();
        if (player == null || player.level() == null) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_IN_WORLD);
        }
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        if (file == null || !file.isValid()) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_SYNCED);
        }
        Optional<TeamData> teamOpt = file.getTeamData(player);
        if (teamOpt.isEmpty()) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_SYNCED);
        }
        TeamData team = teamOpt.get();
        if (Util.NIL_UUID.equals(team.getTeamId()) || team.getFile() != file) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_SYNCED);
        }
        if (file.isDisableGui()) return QuestBook.Snapshot.unreadable(QuestBook.Access.BOOK_DISABLED);
        if (team.isLocked()) return QuestBook.Snapshot.unreadable(QuestBook.Access.TEAM_LOCKED);
        return new QuestBook.Snapshot(QuestBook.Access.READABLE, team.getName(),
                FtbQuestSnapshots.chapters(file, team, player.getUUID()));
    }
}
