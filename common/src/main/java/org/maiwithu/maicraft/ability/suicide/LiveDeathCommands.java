// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.suicide;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.maiwithu.maicraft.game.ChatChannel;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ClientCommandTree;

/**
 * 用命令死的生产实现：经双端命令树读当前角色可用的寻死命令，经聊天通道发命令（由服务器按角色真实权限裁决），
 * 发完从聊天记录读服务器回的话。
 */
final class LiveDeathCommands implements DeathCommands {

    private final Supplier<PlayerContext> contexts;
    private final ClientCommandTree tree;
    private final ChatChannel chat;

    LiveDeathCommands(Supplier<PlayerContext> contexts, ClientCommandTree tree, ChatChannel chat) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.tree = Objects.requireNonNull(tree, "tree");
        this.chat = Objects.requireNonNull(chat, "chat");
    }

    @Override public boolean offered(String root) {
        return tree.offered(contexts.get(), root);
    }

    // 先记下聊天栏的记号再发：之后冒出来的才是这条命令的回话。
    @Override public long send(String command) {
        long mark = chat.mark();
        return chat.send("/" + command) ? mark : -1;
    }

    @Override public List<String> repliesSince(long mark) {
        return chat.shownSince(mark);
    }
}
