// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ftbquests;

import java.lang.ref.WeakReference;
import java.util.UUID;

import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.TeamData;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;

import org.maiwithu.maicraft.compat.ftbquests.QuestBook;

/**
 * FTB 任务的客户端读写实现：直接调用 FTB 任务的公开接口，把客户端同步到的任务书与自己队伍的进度原样翻出来；只翻译，不判断。
 *
 * <p>FTB 退出服务器时不清空客户端的任务书对象：进了一个没有任务书的服务器，读到的会是上一个服务器的书。
 * 所以在 NeoForge 的客户端登录事件里记下当时的任务书对象（登录事件早于服务器发来新书），
 * 之后还是这个对象就当没同步过来，换成新对象才算这个服务器的书。
 *
 * <p>这个类不直接实现 QuestBook（QuestBook 的内部类型和 FTB 的类同名，会挡住 FTB 的类），联动清单用 read 的方法引用交出去。
 */
public final class FtbQuestsClientReads {

    private volatile WeakReference<ClientQuestFile> leftOver = new WeakReference<>(null);

    public FtbQuestsClientReads() {
        NeoForge.EVENT_BUS.addListener(this::loggedIn);
    }

    // 进服的那一刻，客户端手上的任务书还是上一个服务器的（或者没有）：记下来，之后还是它就不算数。
    private void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        leftOver = new WeakReference<>(ClientQuestFile.INSTANCE);
    }

    /** 此刻的任务书：实现 QuestBook.read。 */
    public QuestBook.Snapshot read() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_IN_WORLD);
        }
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        if (file == null || file == leftOver.get() || !file.isValid()) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_SYNCED);
        }
        TeamData team = file.selfTeamData;
        // 队伍数据还是占位（编号全零）或属于旧任务书：等同步。
        if (team == null || Util.NIL_UUID.equals(team.getTeamId()) || team.getFile() != file) {
            return QuestBook.Snapshot.unreadable(QuestBook.Access.NOT_SYNCED);
        }
        if (file.isDisableGui()) return QuestBook.Snapshot.unreadable(QuestBook.Access.BOOK_DISABLED);
        if (team.isLocked()) return QuestBook.Snapshot.unreadable(QuestBook.Access.TEAM_LOCKED);
        UUID player = minecraft.player.getUUID();
        return new QuestBook.Snapshot(QuestBook.Access.READABLE, team.getName(),
                FtbQuestSnapshots.chapters(file, team, player));
    }
}
