// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.field;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;

/**
 * 猎物视线核对的生产实现：按实体编号找回这只，读实体看得见结论表看它现在看得见没有
 * （与观察、find 同一条事实）。不在渲染范围里（走远了）与死了都算"不在了"——两种都不该再追着打。
 */
public final class ClientCreatureSight implements SeesCreatures {

    private final Supplier<PlayerContext> context;
    private final EntityVisibilityTable entitySight;

    public ClientCreatureSight(Supplier<PlayerContext> context, EntityVisibilityTable entitySight) {
        this.context = Objects.requireNonNull(context, "context");
        this.entitySight = Objects.requireNonNull(entitySight, "entitySight");
    }

    @Override public Optional<Boolean> visible(int entityId) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null || current.player() == null) {
            return Optional.empty();
        }
        var entity = current.gameLevel().getEntity(entityId);
        if (entity == null || entity.isRemoved() || !entity.isAlive()) {
            return Optional.empty();
        }
        return Optional.of(entitySight.visible(entity));
    }
}
