// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Objects;

import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.game.SubtitleFeed;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;

/**
 * 看世界与量光的读取接口原料：方块扫描、字幕流、亮度读取、照明现场与取画面观察口——
 * 感知场景整理、观察读取接口与世界读取接口都从这里拿。新加一路进世界要读的游戏事实，加在这里并传入所在组即可。
 */
record ObservationSources(
        BlockScanService blockScans,
        SubtitleFeed subtitles,
        ReadsLightLevels lightLevels,
        LightingWorld lightingWorld,
        /** 取画面观察口：拍照能力与 observe(picture) 共用；离线测试无画面时为 null。 */
        CameraPictures cameraPictures) {

    ObservationSources {
        Objects.requireNonNull(blockScans, "blockScans");
        Objects.requireNonNull(subtitles, "subtitles");
        Objects.requireNonNull(lightLevels, "lightLevels");
        Objects.requireNonNull(lightingWorld, "lightingWorld");
    }
}
