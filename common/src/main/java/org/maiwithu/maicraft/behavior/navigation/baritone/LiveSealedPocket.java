// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;

import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 封死的坑按这一刻的客户端现场回答：卡坑判断读真实世界，额外当障碍的格叠在它上面。
 * 角色不在世界里时答出得去：不猜，不为说不清的情况拦砌筑。每刻从角色上下文取世界，
 * 重生、换世界之后上下文换掉，不会读到旧世界。
 */
public final class LiveSealedPocket implements SealedPocket {

    private final Supplier<PlayerContext> context;

    public LiveSealedPocket(Supplier<PlayerContext> context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    @Override public boolean sealed(BlockPos feet, Set<BlockPos> extra, int maxDrop) {
        PlayerContext current = context.get();
        ClientLevel level = current == null ? null : current.level();
        return level != null && sealed(new LiveTrapCells(level), feet, extra, maxDrop);
    }

    // 问一片格子封没封死：extra 里的格本来能走、马上也会挡路（施工还没砌的蓝图格），叠在现场读数上一起算。
    static boolean sealed(TrapCheck.Cells cells, BlockPos feet, Set<BlockPos> extra, int maxDrop) {
        if (feet == null) return false;
        return TrapCheck.trapped(extra.isEmpty() ? cells : withExtra(cells, extra), feet, maxDrop);
    }

    // 包装现场读数：格子本来能走、又在 extra 里时当挡路算（放好了就是一堵墙），能踩、水、见天、加载照旧问现场。
    private static TrapCheck.Cells withExtra(TrapCheck.Cells cells, Set<BlockPos> extra) {
        return new TrapCheck.Cells() {
            @Override public boolean open(int x, int y, int z) {
                return cells.open(x, y, z) && !extra.contains(new BlockPos(x, y, z));
            }

            @Override public boolean floor(int x, int y, int z) { return cells.floor(x, y, z); }

            @Override public boolean water(int x, int y, int z) { return cells.water(x, y, z); }

            @Override public boolean sky(int x, int y, int z) { return cells.sky(x, y, z); }

            @Override public boolean loaded(int x, int z) { return cells.loaded(x, z); }
        };
    }
}
