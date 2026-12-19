// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Objects;

import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.behavior.perception.ClientCampPitSight;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;

/**
 * 世界与观察的读取接口：感知场景、世界记忆、方块扫描、设施分类、亮度与照明现场、死亡不掉落、别的玩家冲角色做的肢体动作、
 * 世界生成铺的地形方块、看得见结论表——
 * 角色周围是什么、记得什么，都从这一组读。新加一个读世界事实的读取接口，加在这里并传入所在组即可。
 */
record WorldReads(
        Scene scene,
        WorldMemory memory,
        BlockScanService blockScans,
        /** 设施分类：容器与工作设施按这个世界同步过来的方块标签认。 */
        FacilityKinds facilities,
        ReadsLightLevels lightLevels,
        LightingWorld lightingWorld,
        /** 死亡不掉落：单人读本机，连服务器读服务端报的；寻死与 observe(self) 读同一份。 */
        KeepInventoryRule keepInventory,
        /** 和别的玩家之间肢体动作的你来我往：最近谁冲角色做过、谁扔了东西过来，回过他了告诉回头看。 */
        NonverbalExchange nonverbal,
        /** 这个世界的世界生成铺的地形方块：采掘、挖楼梯、设计读现场认天然地形时在标签之外也认它。 */
        GeneratedTerrain generatedTerrain,
        /** 营地地面坑的客户端扫描读取接口：场景刷新与填坑能力共用同一份。 */
        ClientCampPitSight campPits,
        /** 取画面观察口：拍照能力用来向渲染线程要一帧干净画面；离线清单为 null。 */
        CameraPictures cameraPictures,
        /** 实体看得见结论表：感知每刻驱动，战斗与扫描读表内结论，这个世界一份。 */
        EntityVisibilityTable entitySight,
        /** 方块看得见结论表：感知每刻驱动，find 与采掘的扫描读表内结论，第一次问一格当刻现算。 */
        BlockVisibilityTable blockSight,
        /** 真实重生点：本机集成服务端线程上读，睡觉的选床比较与收场交代按它说。 */
        RespawnPoint respawnPoint) {

    WorldReads {
        Objects.requireNonNull(scene, "scene");
        Objects.requireNonNull(memory, "memory");
        Objects.requireNonNull(blockScans, "blockScans");
        Objects.requireNonNull(facilities, "facilities");
        Objects.requireNonNull(lightLevels, "lightLevels");
        Objects.requireNonNull(lightingWorld, "lightingWorld");
        Objects.requireNonNull(keepInventory, "keepInventory");
        Objects.requireNonNull(nonverbal, "nonverbal");
        Objects.requireNonNull(generatedTerrain, "generatedTerrain");
        Objects.requireNonNull(campPits, "campPits");
        Objects.requireNonNull(entitySight, "entitySight");
        Objects.requireNonNull(blockSight, "blockSight");
        Objects.requireNonNull(respawnPoint, "respawnPoint");
    }
}
