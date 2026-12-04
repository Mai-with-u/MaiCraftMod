// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.planning;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneSign;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 观察编号的读取接口：出行按观察编号（e12、f3、b5、s2）找"当时看到的东西在哪"，答案来自感知的场景表。
 *
 * <p>场景由接线侧构造并逐刻更新；这里只拿当前的场景去查。场景还没建好、编号已失效
 * （走远、被拆、保留期过了）都返回空，出行对 seen 目标以"东西不在了"如实收场。
 */
public final class SceneSeenTargets implements ReadsSeenTargets {

    private final Supplier<Scene> scene;

    public SceneSeenTargets(Supplier<Scene> scene) {
        this.scene = Objects.requireNonNull(scene, "scene");
    }

    @Override
    public Optional<WorldPosition> positionOf(String observationId) {
        Scene current = scene.get();
        if (current == null || observationId == null) {
            return Optional.empty();
        }
        return current.lookup(observationId).map(entry -> entry.position());
    }

    // 地标名没记过时按牌子认地方：读的是 observe 里同一份告示牌，看不见的、墙后的不在里面。
    @Override
    public List<SceneSign> signs() {
        Scene current = scene.get();
        return current == null ? List.of() : current.signs();
    }
}
