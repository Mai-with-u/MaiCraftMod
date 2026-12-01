// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.suicide;

import java.util.List;
import java.util.Objects;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.maiwithu.maicraft.game.ChatChannel;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ClientCommandTree;

/**
 * 用命令死的生产实现：经双端命令树读当前角色可用的寻死命令，经双端命令发送与回显入口发命令
 * （由服务器按角色真实权限裁决），发完从聊天记录读服务器回的话。
 */
final class LiveDeathCommands implements DeathCommands {

    private final Supplier<PlayerContext> contexts;
    private final ClientCommandTree tree;
    private final Predicate<String> sendCommand;
    private final LongSupplier chatMark;
    private final LongFunction<List<String>> shownSince;

    LiveDeathCommands(Supplier<PlayerContext> contexts, ClientCommandTree tree, ChatChannel chat) {
        this(contexts, tree, Objects.requireNonNull(chat, "chat")::send, chat::mark, chat::shownSince);
    }

    LiveDeathCommands(Supplier<PlayerContext> contexts, ClientCommandTree tree,
                      Predicate<String> sendCommand, LongSupplier chatMark, LongFunction<List<String>> shownSince) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.tree = Objects.requireNonNull(tree, "tree");
        this.sendCommand = Objects.requireNonNull(sendCommand, "sendCommand");
        this.chatMark = Objects.requireNonNull(chatMark, "chatMark");
        this.shownSince = Objects.requireNonNull(shownSince, "shownSince");
    }

    @Override public boolean offered(String root) {
        return tree.offered(contexts.get(), root);
    }

    // 先记下聊天栏的记号再发：之后冒出来的才是这条命令的回话。
    @Override public long send(String command) {
        long mark = chatMark.getAsLong();
        return sendCommand.test("/" + command) ? mark : -1;
    }

    @Override public List<String> repliesSince(long mark) {
        return shownSince.apply(mark);
    }
}
