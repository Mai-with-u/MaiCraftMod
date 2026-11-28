// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.view;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.perception.EntitySight;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.FakeBlockTags;
import org.maiwithu.maicraft.behavior.perception.NearbyBlocksSight;
import org.maiwithu.maicraft.behavior.perception.OverheadGrid;
import org.maiwithu.maicraft.behavior.perception.RemembersSightings;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneEnvironment;
import org.maiwithu.maicraft.behavior.perception.SelfSight;
import org.maiwithu.maicraft.behavior.perception.SignLines;
import org.maiwithu.maicraft.behavior.perception.SubtitleEar;
import org.maiwithu.maicraft.behavior.perception.spi.ModThing;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** observe(scene) 视图的金样：固定一块场景，交出的 JSON 字段名与形状逐个钉住，字段名改动在这里显形。 */
class SceneViewTest {

    private static final Instant NOW = Instant.ofEpochMilli(1000);

    private Scene scene;

    /** 感知写看见记录的替身：视图测试不关心写进世界记忆的内容，收着不丢就行。 */
    private static final class NoMemory implements RemembersSightings {
        @Override public void containerSeen(WorldPosition position, String blockType, Instant when) {}
        @Override public void workstationSeen(WorldPosition position, String blockType, Instant when) {}
        @Override public void siteSeen(WorldPosition position, List<String> roughlyThere, Instant when) {}
    }

    @BeforeEach
    void freshScene() {
        scene = new Scene(new NoMemory(), new FacilityKinds(FakeBlockTags.vanilla()));
        // 角色站在原点，脸朝北（视角角 180）。
        scene.updateSelf(new SelfSight.Facts(0.5, 64, 0.5, 180f,
                20, 20, 300, 300, null, List.of(), List.of(), true, false));
    }

    @Test
    void sceneJsonShapeIsPinned() {
        scene.updateEnvironment(new SceneEnvironment("黄昏", "晴", 7, "minecraft:plains"));
        // 近处一只眼前盯着角色的僵尸、一只背对着但无遮挡的羊；墙后熊猫过滤不透视；远处三只可见鱿鱼只计数。
        scene.updateEntities(10, List.of(
                new EntitySight.Observation(1, "minecraft:zombie", null, null, WorldPosition.here(0, 65, -12),
                        true, true, true, new EntitySight.Health(14, 20), Map.of(), false, true),
                new EntitySight.Observation(2, "minecraft:sheep", null, null, WorldPosition.here(9, 64, 0),
                        true, false, false, null, Map.of(), false, false),
                new EntitySight.Observation(3, "minecraft:panda", null, null, WorldPosition.here(10, 63, 0),
                        false, false, false, null, Map.of(), false, false),
                new EntitySight.Observation(11, "minecraft:squid", null, null, WorldPosition.here(0, 50, -60),
                        true, false, false, null, Map.of(), false, true),
                new EntitySight.Observation(12, "minecraft:squid", null, null, WorldPosition.here(0, 50, -70),
                        true, false, false, null, Map.of(), false, true),
                new EntitySight.Observation(13, "minecraft:squid", null, null, WorldPosition.here(0, 50, -80),
                        true, false, false, null, Map.of(), false, true)));
        scene.updateSounds(10, List.of(new SubtitleEar.Event("苦力怕嘶嘶声", WorldPosition.here(2, 64, 2))));
        // 网格顶行三格树：聚成一片树林。
        scene.updateGrid(new OverheadGrid.View(new BlockPos(0, 64, -4), 1,
                new char[][] {{'T', 'T', 'T'}, {'.', '.', '.'}, {'.', '.', '.'}}), 10, NOW);
        scene.updateFacilities(10, NOW, List.of(
                new NearbyBlocksSight.BlockSighting(WorldPosition.here(-4, 64, 0), "minecraft:chest")));
        scene.updateSigns(10, List.of(new NearbyBlocksSight.SignSighting(WorldPosition.here(0, 64, -3),
                "minecraft:oak_sign", new SignLines(List.of("", "家 往北", " 一百格 ", ""), List.of("", "", "", "")))));
        JsonObject floor = new JsonObject();
        floor.addProperty("current_floor", "1F");
        scene.updateModThings(10, List.of(
                new ModThing("elevator", ModThing.Identity.BLOCK, "", WorldPosition.here(4, 64, 0), floor, null)));

        JsonObject json = SceneView.scene(scene, false);

        // 顶层字段：环境四项、朝向、速写、五路列表与远处计数。
        assertEquals(List.of("黄昏", "晴", "7", "minecraft:plains"), List.of(
                json.get("time").getAsString(), json.get("weather").getAsString(),
                json.get("light").getAsString(), json.get("biome").getAsString()));
        assertEquals("北", json.get("facing").getAsString());
        assertTrue(json.get("summary").getAsString().contains("附近列出 2 个实体"));

        var entities = json.getAsJsonArray("entities");
        assertEquals(2, entities.size(), "远处鱿鱼只计数不逐只列");
        JsonObject zombie = entities.get(0).getAsJsonObject();
        // 实体条目的字段与取值逐个钉住：血量快照是活体才有。
        assertEquals("e1", zombie.get("id").getAsString());
        assertEquals("minecraft:zombie", zombie.get("type").getAsString());
        assertEquals("前方", zombie.get("direction").getAsString());
        assertEquals("北", zombie.get("compass").getAsString());
        assertEquals(12, zombie.get("distance").getAsInt());
        assertEquals(1, zombie.get("dy").getAsInt());
        assertTrue(zombie.get("visible").getAsBoolean());
        assertTrue(zombie.get("in_view").getAsBoolean(), "屏幕前方可见生物 in_view 为 true");
        assertTrue(zombie.get("hostile").getAsBoolean());
        assertTrue(zombie.get("targeting_me").getAsBoolean());
        assertEquals(14.0, zombie.get("health").getAsDouble());
        assertEquals(20.0, zombie.get("max_health").getAsDouble());
        var sheep = entities.get(1).getAsJsonObject();
        assertTrue(sheep.get("visible").getAsBoolean());
        assertFalse(sheep.get("in_view").getAsBoolean(), "背对着但无遮挡的羊 in_view 为 false");
        assertFalse(sheep.has("health"), "没有血量快照的实体不写 health");
        assertFalse(sheep.has("name"), "没有名字的实体不写 name");

        // 远处的按种类计数：种类 → 只数。
        assertEquals(3, json.getAsJsonObject("distant_entities").get("minecraft:squid").getAsInt());

        var heard = json.getAsJsonArray("heard");
        JsonObject sound = heard.get(0).getAsJsonObject();
        assertEquals("苦力怕嘶嘶声", sound.get("sound").getAsString());
        assertTrue(sound.has("direction") && sound.has("distance"), "声音只有方位与远近，不给坐标");
        assertFalse(sound.has("position"));

        var features = json.getAsJsonArray("features");
        JsonObject forest = features.get(0).getAsJsonObject();
        assertEquals("树林", forest.get("kind").getAsString());
        assertEquals("f1", forest.get("id").getAsString());
        assertEquals("前方", forest.get("direction").getAsString());
        assertTrue(forest.has("size") && forest.has("position") && forest.has("compass") && forest.has("distance"));

        var facilities = json.getAsJsonArray("facilities");
        JsonObject chest = facilities.get(0).getAsJsonObject();
        assertEquals("b1", chest.get("id").getAsString());
        assertEquals("minecraft:chest", chest.get("block").getAsString());
        assertEquals("左侧", chest.get("direction").getAsString());
        assertTrue(chest.has("compass") && chest.has("distance") && chest.has("position"));

        var signs = json.getAsJsonArray("signs");
        JsonObject sign = signs.get(0).getAsJsonObject();
        assertEquals("b2", sign.get("id").getAsString(), "告示牌与设施共用 b# 号段");
        assertEquals("minecraft:oak_sign", sign.get("block").getAsString());
        assertEquals("家 往北 一百格", sign.get("text").getAsString(), "正面几行连成一句");
        JsonObject signPosition = sign.getAsJsonObject("position");
        assertEquals(0, signPosition.get("x").getAsInt());
        assertEquals(64, signPosition.get("y").getAsInt());
        assertEquals(-3, signPosition.get("z").getAsInt());

        // 模组的东西按种类分组，场景那几项原样带着。
        var elevators = json.getAsJsonObject("mod_things").getAsJsonArray("elevator");
        assertEquals(1, elevators.size());
        JsonObject elevator = elevators.get(0).getAsJsonObject();
        assertEquals("b3", elevator.get("id").getAsString());
        assertEquals("1F", elevator.get("current_floor").getAsString(), "场景给的几项原样写进条目");
        assertTrue(elevator.has("direction") && elevator.has("compass") && elevator.has("distance")
                && elevator.has("position"));
        assertFalse(json.has("mod_things_farther"), "没有没列出来的就不写远处计数");
        assertFalse(json.has("grid"), "withGrid 关着就不带俯视网格");
        assertFalse(zombie.has("uuid"), "野生的、怪物不带 UUID");
    }

    @Test
    void playersNamedAndTamedCreaturesCarryTheirUuid() {
        // 别的玩家、挂了命名牌的羊、别人驯服的狼带 UUID；同在近处的野生牛不带。
        scene.updateEntities(10, List.of(
                new EntitySight.Observation(1, "minecraft:player", null, "8667ba71-b85a-4004-af54-457a9734eed7",
                        WorldPosition.here(3, 64, 0), true, false, false, new EntitySight.Health(20, 20), Map.of()),
                new EntitySight.Observation(2, "minecraft:sheep", "小花", "00000000-0000-0000-0000-0000000000a2",
                        WorldPosition.here(-3, 64, 0), true, false, false, new EntitySight.Health(8, 8), Map.of()),
                new EntitySight.Observation(3, "minecraft:wolf", null, "00000000-0000-0000-0000-0000000000a3",
                        WorldPosition.here(0, 64, -3), true, false, false, new EntitySight.Health(20, 20),
                        Map.of("驯服", "别人的"), true),
                new EntitySight.Observation(4, "minecraft:cow", null, "00000000-0000-0000-0000-0000000000a4",
                        WorldPosition.here(0, 64, 3), true, false, false, new EntitySight.Health(10, 10), Map.of())));

        Map<String, JsonObject> byType = new HashMap<>();
        SceneView.scene(scene, false).getAsJsonArray("entities")
                .forEach(entry -> byType.put(entry.getAsJsonObject().get("type").getAsString(), entry.getAsJsonObject()));

        assertEquals("8667ba71-b85a-4004-af54-457a9734eed7", byType.get("minecraft:player").get("uuid").getAsString());
        assertEquals("00000000-0000-0000-0000-0000000000a2", byType.get("minecraft:sheep").get("uuid").getAsString());
        assertEquals("00000000-0000-0000-0000-0000000000a3", byType.get("minecraft:wolf").get("uuid").getAsString());
        assertFalse(byType.get("minecraft:cow").has("uuid"));
        // observe(detail) 的实体 now 与场景同一份形状，UUID 一并带上。
        assertEquals("00000000-0000-0000-0000-0000000000a3",
                SceneView.entity(scene.entities().stream().filter(entity -> entity.type().equals("minecraft:wolf"))
                        .findFirst().orElseThrow()).get("uuid").getAsString());
    }

    @Test
    void onlinePlayersAndNotNearbyFieldsAreAlwaysPresent() {
        // 附近有一位、远处有一位：online_players 给全服其他在线玩家，online_players_not_nearby 只给不在附近的。
        scene.updateEntities(10, List.of(new EntitySight.Observation(1, "minecraft:player", null,
                "8667ba71-b85a-4004-af54-457a9734eed7", WorldPosition.here(3, 64, 0),
                true, false, false, new EntitySight.Health(20, 20), Map.of())));
        scene.updateOnlinePlayers(List.of(
                new Scene.OnlinePlayer("Alex", "8667ba71-b85a-4004-af54-457a9734eed7"),
                new Scene.OnlinePlayer("Bob", "00000000-0000-0000-0000-0000000000b2")));

        JsonObject json = SceneView.scene(scene, false);
        var allOnline = new ArrayList<String>();
        json.getAsJsonArray("online_players").forEach(entry -> allOnline.add(entry.getAsString()));
        assertEquals(List.of("Alex", "Bob"), allOnline);
        var awayNames = new ArrayList<String>();
        json.getAsJsonArray("online_players_not_nearby").forEach(entry -> awayNames.add(entry.getAsString()));
        assertEquals(List.of("Bob"), awayNames);
        assertEquals(1, json.getAsJsonArray("entities").size());

        // 全员都在附近时：online_players 照常列出，online_players_not_nearby 常驻返回空数组而不省略。
        scene.updateOnlinePlayers(List.of(
                new Scene.OnlinePlayer("Alex", "8667ba71-b85a-4004-af54-457a9734eed7")));
        JsonObject allNearby = SceneView.scene(scene, false);
        assertTrue(allNearby.has("online_players"));
        assertTrue(allNearby.has("online_players_not_nearby"));
        assertEquals(1, allNearby.getAsJsonArray("online_players").size());
        assertEquals("Alex", allNearby.getAsJsonArray("online_players").get(0).getAsString());
        assertEquals(0, allNearby.getAsJsonArray("online_players_not_nearby").size());

        // 服内没有其他在线玩家时：两个字段仍常驻返回空数组，调用方一眼确认全服无人。
        scene.updateOnlinePlayers(List.of());
        JsonObject nobodyOnline = SceneView.scene(scene, false);
        assertTrue(nobodyOnline.has("online_players"));
        assertTrue(nobodyOnline.has("online_players_not_nearby"));
        assertEquals(0, nobodyOnline.getAsJsonArray("online_players").size());
        assertEquals(0, nobodyOnline.getAsJsonArray("online_players_not_nearby").size());
    }

    @Test
    void radiusNarrowsTheSceneButKeepsSafetySightingsAndGlobalCounts() {
        // radius 只能收窄：盯着角色的僵尸是安全信息豁免过滤照常列，9 格外的羊超出半径不再逐只列；
        // 远处计数保持全局，收窄前后一样；声音不过滤。
        scene.updateEntities(10, List.of(
                new EntitySight.Observation(1, "minecraft:zombie", null, null, WorldPosition.here(0, 65, -12),
                        true, true, true, new EntitySight.Health(14, 20), Map.of(), false, true),
                new EntitySight.Observation(2, "minecraft:sheep", null, null, WorldPosition.here(9, 64, 0),
                        true, false, false, null, Map.of(), false, false),
                new EntitySight.Observation(11, "minecraft:squid", null, null, WorldPosition.here(0, 50, -60),
                        true, false, false, null, Map.of(), false, true),
                new EntitySight.Observation(12, "minecraft:squid", null, null, WorldPosition.here(0, 50, -70),
                        true, false, false, null, Map.of(), false, true)));
        scene.updateSounds(10, List.of(new SubtitleEar.Event("苦力怕嘶嘶声", WorldPosition.here(2, 64, 2))));
        scene.updateFacilities(10, NOW, List.of(
                new NearbyBlocksSight.BlockSighting(WorldPosition.here(-4, 64, 0), "minecraft:chest")));
        scene.updateGrid(new OverheadGrid.View(new BlockPos(0, 64, -4), 1,
                new char[][] {{'T', 'T', 'T'}, {'.', '.', '.'}, {'.', '.', '.'}}), 10, NOW);

        JsonObject narrowed = SceneView.scene(scene, false, null, ReadsLocalizedNames.NONE, 5);
        var entities = narrowed.getAsJsonArray("entities");
        assertEquals(1, entities.size(), "9 格外的羊超出收窄半径，不再逐只列：" + narrowed);
        assertEquals("minecraft:zombie", entities.get(0).getAsJsonObject().get("type").getAsString(),
                "盯着角色的敌对生物豁免过滤照常列");
        assertEquals(1, narrowed.getAsJsonArray("facilities").size(), "4 格的箱子在半径内照常列");
        assertEquals(1, narrowed.getAsJsonArray("features").size(), "中心点 4 格的树林在半径内照常列");
        assertEquals(1, narrowed.getAsJsonArray("heard").size(), "声音不过滤");
        assertEquals(2, narrowed.getAsJsonObject("distant_entities").get("minecraft:squid").getAsInt(),
                "远处计数保持全局");
        assertTrue(narrowed.get("summary").getAsString().contains("收窄到 5 格"), narrowed::toString);

        // 收得更紧时设施与地形也按各自距离收掉：箱子 4 格、树林中心 4 格，都在 2 格半径外。
        JsonObject tight = SceneView.scene(scene, false, null, ReadsLocalizedNames.NONE, 2);
        assertEquals(0, tight.getAsJsonArray("facilities").size(), tight::toString);
        assertEquals(0, tight.getAsJsonArray("features").size(), tight::toString);
        assertEquals(2, tight.getAsJsonObject("distant_entities").get("minecraft:squid").getAsInt(),
                "远处计数不随收窄变");

        // 不带 radius 的视图与原来一致：羊在 32 格内照常逐只列。
        JsonObject unfiltered = SceneView.scene(scene, false);
        assertEquals(2, unfiltered.getAsJsonArray("entities").size());
    }
}
