// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.nio.file.Path;

import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.photograph.LivePhotoScene;
import org.maiwithu.maicraft.ability.photograph.PhotographModule;
import org.maiwithu.maicraft.behavior.interaction.LiveHoldsSneak;
import org.maiwithu.maicraft.game.picture.ClientCameraBooth;

/**
 * 拍照能力的启动接线：把客户端取帧机位、场景、记忆、建筑档案、容器打开、寻路与联动载具镜头拼成一份 {@link PhotographModule}，
 * 落盘目录指向当前游戏实例的 {@code screenshots/maicraft}。
 */
final class PhotographWiring {

    private PhotographWiring() {}

    /** 按本世界依赖组装拍照能力模块；离线清单无取帧口时照常登记，真正执行时如实回答不支持。 */
    static PhotographModule photographModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        Path screenshots = deps.stores().configDirectory().resolveSibling("screenshots").resolve("maicraft");
        BuildingArchives archives = new BuildingArchives(deps.stores().worldDocuments(), deps.stores().worldKey());
        return PhotographModule.live(new LivePhotoScene(
                new ClientCameraBooth(deps.world().cameraPictures()),
                deps.world()::scene,
                deps.world().memory(),
                archives,
                shared.bringClose(),
                deps.hands().interactions(),
                deps.compat().menuLayouts(),
                shared.toMainhand(),
                new LiveHoldsSneak(deps.hands().inputs(), deps.character().context()),
                deps.travel().walks(),
                deps.character().context(),
                deps.compat().vehicleCameras(),
                screenshots));
    }
}
