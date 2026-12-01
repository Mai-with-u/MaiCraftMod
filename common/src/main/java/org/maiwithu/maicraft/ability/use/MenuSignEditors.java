// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.interaction.ClientSignEditor;
import org.maiwithu.maicraft.behavior.interaction.SignEditor;
import org.maiwithu.maicraft.game.interaction.SignScreenAccess;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 告示牌界面读端的双端接缝实现：按当前角色上下文读取打开的告示牌编辑会话（客户端走原生屏幕，
 * 服务端走服务端角色捕获的告示牌会话）；未打开时给空，由写字任务按"界面迟迟不开"如实上报。
 */
final class MenuSignEditors implements UseSeams.ReadsSignEditor {

    private final Supplier<PlayerContext> contexts;

    /** 无上下文的兼容构造（仅客户端旧调用使用，直接读原生客户端编辑界面）。 */
    MenuSignEditors() {
        this.contexts = null;
    }

    MenuSignEditors(Supplier<PlayerContext> contexts) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    @Override
    public Optional<SignEditor> current() {
        if (contexts == null) {
            return SignScreenAccess.current().map(ClientSignEditor::new);
        }
        return ClientSignEditor.current(contexts.get());
    }
}
