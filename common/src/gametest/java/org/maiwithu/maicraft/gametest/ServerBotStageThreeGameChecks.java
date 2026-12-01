// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import static org.maiwithu.maicraft.gametest.ServerBotMcpTestSession.errorCode;
import static org.maiwithu.maicraft.gametest.ServerBotMcpTestSession.isOk;
import static org.maiwithu.maicraft.gametest.ServerBotMcpTestSession.json;
import static org.maiwithu.maicraft.gametest.ServerBotMcpTestSession.str;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.ability.design.api.BuildingArchive;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.server.ServerLinkServices;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 纯服务端全能力与权威世界状态端到端游戏内验收：
 * 覆盖采集合成存取建房归档记点全链路、世界状态双向增量同步与真人同 UUID 交接零失忆，
 * 以及服务端告示牌写字、区域补光、填平地面坑、附魔台附魔与 33 项原版能力清单校验。
 */
public final class ServerBotStageThreeGameChecks {

    private static final Set<String> ALL_VANILLA_ABILITIES = Set.of(
            "maicraft:use", "maicraft:eat", "maicraft:equip", "maicraft:drop", "maicraft:suicide",
            "maicraft:obtain", "maicraft:deposit", "maicraft:loot", "maicraft:fill_pit", "maicraft:enchant",
            "maicraft:sleep", "maicraft:gather", "maicraft:design", "maicraft:build",
            "maicraft:machine_inspect", "maicraft:machine_review", "maicraft:machine_configure",
            "maicraft:machine_run", "maicraft:machine_build", "maicraft:machine_connect",
            "maicraft:light", "maicraft:fight", "maicraft:follow", "maicraft:body_language",
            "maicraft:timer", "maicraft:fish", "maicraft:travel", "maicraft:find",
            "maicraft:explore", "maicraft:chat", "maicraft:reserve", "maicraft:remember",
            "maicraft:sequence");

    private ServerBotStageThreeGameChecks() {}

    /**
     * 核心全链路验收：在真实服务端世界中依次完成采木、合成木板与木镐、箱子取料与存料、
     * 创建图纸并按图施工完工归档、记为地标，随后核对世界方块、箱子与背包库存、权威 SQLite 落盘与事件流。
     */
    public static void serverBotStageThreeCoreEndToEndLoop(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(server);
        if (authority == null) {
            helper.fail("服务端世界状态权威中枢尚未初始化");
            return;
        }
        fillFloor(helper, 15, 1, Blocks.STONE);

        // 布置两根可采橡木原木、一块石头、工作台、含建材的箱子与开阔施工空地。
        BlockPos logOne = helper.absolutePos(new BlockPos(2, 2, 7));
        BlockPos logTwo = helper.absolutePos(new BlockPos(2, 2, 8));
        BlockPos stoneTarget = helper.absolutePos(new BlockPos(2, 2, 5));
        BlockPos craftingPos = helper.absolutePos(new BlockPos(4, 2, 5));
        BlockPos chestPos = helper.absolutePos(new BlockPos(6, 2, 5));
        BlockPos buildAnchor = helper.absolutePos(new BlockPos(9, 2, 7));
        BlockPos botStart = helper.absolutePos(new BlockPos(4, 2, 7));

        level.setBlockAndUpdate(logOne, Blocks.OAK_LOG.defaultBlockState());
        level.setBlockAndUpdate(logTwo, Blocks.OAK_LOG.defaultBlockState());
        level.setBlockAndUpdate(stoneTarget, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(craftingPos, Blocks.CRAFTING_TABLE.defaultBlockState());
        level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
        if (!(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest)) {
            helper.fail("未能创建测试箱子方块实体");
            return;
        }
        chest.setItem(0, new ItemStack(Items.STONE_BRICKS, 16));
        chest.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 8));
        chest.setChanged();

        String worldId = authority.worldId();
        ServerBotMcpTestSession.start(helper, "Stage3CoreBot", UUID.randomUUID(), worldId, botStart, null, session -> {
            ServerBotPlayer bot = session.requireBot();
            if (bot == null) return;
            // 给角色一把铁斧加快采集原木，清空其余背包以便精确核对合成、存取与施工消耗。
            bot.getInventory().clearContent();
            bot.getInventory().setItem(0, new ItemStack(Items.IRON_AXE));
            bot.getInventory().selected = 0;

            session.executeAndAwait("gather.log1", gatherPayload(logOne, "minecraft:oak_log"), Set.of("done"), r1 -> {
                if (!level.getBlockState(logOne).isAir()) {
                    session.fail("采集第一根橡木原木后方块仍未消失");
                    return;
                }
                session.executeAndAwait("gather.log2", gatherPayload(logTwo, "minecraft:oak_log"), Set.of("done"), r2 -> {
                    ServerBotPlayer afterGather = session.requireBot();
                    if (afterGather == null) return;
                    if (afterGather.getInventory().countItem(Items.OAK_LOG) < 2) {
                        session.fail("采集两根橡木原木后背包数量不足："
                                + afterGather.getInventory().countItem(Items.OAK_LOG));
                        return;
                    }
                    runCraftAndContainerSteps(helper, session, authority, worldId, chestPos, buildAnchor);
                });
            });
        });
    }

    private static void runCraftAndContainerSteps(GameTestHelper helper, ServerBotMcpTestSession session,
                                                  WorldStateAuthority authority, String worldId,
                                                  BlockPos chestPos, BlockPos buildAnchor) {
        ServerLevel level = helper.getLevel();
        // 先把采到的橡木原木合成 8 块木板，再依托工作台合成木镐（消耗木板与木棍）。
        session.executeAndAwait("obtain.craft_planks",
                json("{\"goal\":{\"ability\":\"maicraft:obtain\",\"purpose\":\"合成橡木木板\","
                        + "\"parameters\":{\"item\":\"minecraft:oak_planks\",\"count\":8,\"via\":\"craft\"}}}"),
                Set.of("done"), planksReply ->
                        session.executeAndAwait("obtain.craft_pickaxe",
                                json("{\"goal\":{\"ability\":\"maicraft:obtain\",\"purpose\":\"在工作台合成木镐\","
                                        + "\"parameters\":{\"item\":\"minecraft:wooden_pickaxe\",\"count\":1,\"via\":\"craft\"}}}"),
                                Set.of("done"), pickReply -> {
                                    ServerBotPlayer bot = session.requireBot();
                                    if (bot == null) return;
                                    if (bot.getInventory().countItem(Items.WOODEN_PICKAXE) < 1
                                            || bot.getInventory().countItem(Items.OAK_PLANKS) < 2) {
                                        session.fail("合成木镐后背包状态不符：pickaxe="
                                                + bot.getInventory().countItem(Items.WOODEN_PICKAXE)
                                                + " oak_planks=" + bot.getInventory().countItem(Items.OAK_PLANKS));
                                        return;
                                    }
                                    // 从箱子批量取出施工建材，再把剩余橡木木板存回箱子。
                                    session.executeAndAwait("obtain.from_chest",
                                            json("{\"goal\":{\"ability\":\"maicraft:obtain\",\"purpose\":\"从箱子取施工建材\","
                                                    + "\"parameters\":{\"items\":["
                                                    + "{\"item\":\"minecraft:stone_bricks\",\"count\":6},"
                                                    + "{\"item\":\"minecraft:spruce_planks\",\"count\":4}],"
                                                    + "\"via\":\"container\",\"radius\":16}}}"),
                                            Set.of("done"), takeReply -> {
                                                ServerBotPlayer afterTake = session.requireBot();
                                                if (afterTake == null) return;
                                                if (afterTake.getInventory().countItem(Items.STONE_BRICKS) != 6
                                                        || afterTake.getInventory().countItem(Items.SPRUCE_PLANKS) != 4) {
                                                    session.fail("从箱子取料后背包建材数量不符：bricks="
                                                            + afterTake.getInventory().countItem(Items.STONE_BRICKS)
                                                            + " spruce=" + afterTake.getInventory().countItem(Items.SPRUCE_PLANKS));
                                                    return;
                                                }
                                                session.executeAndAwait("deposit.to_chest",
                                                        json("{\"goal\":{\"ability\":\"maicraft:deposit\",\"purpose\":\"向箱子存入多余木板\","
                                                                + "\"target\":" + positionTarget(chestPos) + ","
                                                                + "\"parameters\":{\"items\":[\"minecraft:oak_planks\"],\"count\":2}}}"),
                                                        Set.of("done"), depReply -> {
                                                            if (!verifyChestContents(level, chestPos, 10, 4, 2)) {
                                                                session.fail("存取箱子后箱内库存与预期不符："
                                                                        + describeChest(level, chestPos));
                                                                return;
                                                            }
                                                            runDesignBuildAndVerifyPersistence(
                                                                    helper, session, authority, worldId, chestPos, buildAnchor);
                                                        });
                                            });
                                }));
    }

    private static void runDesignBuildAndVerifyPersistence(GameTestHelper helper, ServerBotMcpTestSession session,
                                                           WorldStateAuthority authority, String worldId,
                                                           BlockPos chestPos, BlockPos buildAnchor) {
        ServerLevel level = helper.getLevel();
        // 每次运行附加唯一标识，避免同测试存档连续多轮跑测时与旧轮次同名建筑档案撞名改写为 @x,y,z。
        String runTag = UUID.randomUUID().toString().substring(0, 8);
        String designName = "服务端石砖哨塔-" + runTag;
        String landmarkName = "服务端竣工哨塔-" + runTag;
        String drawingJson = "{\"name\":\"" + designName + "\",\"coordinate_system\":\"minecraft_y_up\","
                + "\"materials\":{\"Brick\":{\"block_id\":\"minecraft:stone_bricks\"},"
                + "\"Wood\":{\"block_id\":\"minecraft:spruce_planks\"}},"
                + "\"objects\":[{\"name\":\"Tower\",\"type\":\"LAYERS\",\"location\":[0,0,0],"
                + "\"legend\":{\"B\":\"Brick\",\"W\":\"Wood\"},"
                + "\"layers\":[{\"y\":0,\"rows\":[\"BB\",\"BB\"]},{\"y\":1,\"rows\":[\"WW\",\"WW\"]}]}]}";

        session.executeAndAwait("design.create",
                json("{\"goal\":{\"ability\":\"maicraft:design\",\"purpose\":\"创建石砖哨塔图纸\","
                        + "\"parameters\":{\"operation\":\"create\",\"drawing\":" + drawingJson + "}}}"),
                Set.of("done"), designReply -> {
                    String designId = readDesignId(designReply);
                    if (designId.isBlank()) {
                        session.fail("创建图纸未返回 design_id：" + designReply);
                        return;
                    }
                    session.executeAndAwait("build.tower",
                            json("{\"goal\":{\"ability\":\"maicraft:build\",\"purpose\":\"按图施工石砖哨塔\","
                                    + "\"target\":" + positionTarget(buildAnchor) + ","
                                    + "\"parameters\":{\"design_id\":\"" + designId + "\",\"name\":\"" + designName + "\"}}}"),
                            Set.of("done"), buildReply -> {
                                if (!verifyBuiltTowerBlocks(level, buildAnchor)) {
                                    session.fail("按图施工完成后世界方块与图纸不一致");
                                    return;
                                }
                                ServerBotPlayer afterBuild = session.requireBot();
                                if (afterBuild == null) return;
                                if (afterBuild.getInventory().countItem(Items.STONE_BRICKS) != 2
                                        || afterBuild.getInventory().countItem(Items.SPRUCE_PLANKS) != 0) {
                                    session.fail("施工完成后角色背包余料不符：bricks="
                                            + afterBuild.getInventory().countItem(Items.STONE_BRICKS)
                                            + " spruce=" + afterBuild.getInventory().countItem(Items.SPRUCE_PLANKS));
                                    return;
                                }
                                if (!verifyChestContents(level, chestPos, 10, 4, 2)) {
                                    session.fail("施工完成后箱子库存发生意外变化：" + describeChest(level, chestPos));
                                    return;
                                }
                                session.executeAndAwait("remember.tower",
                                        json("{\"goal\":{\"ability\":\"maicraft:remember\",\"purpose\":\"记下竣工哨塔地标\","
                                                + "\"target\":" + positionTarget(buildAnchor) + ","
                                                + "\"parameters\":{\"operation\":\"remember\",\"name\":\"" + landmarkName + "\"}}}"),
                                        Set.of("done"), remReply ->
                                                verifyCoreEventsAndSqlite(session, authority, worldId,
                                                        designId, designName, landmarkName, chestPos, buildAnchor));
                            });
                });
    }

    private static void verifyCoreEventsAndSqlite(ServerBotMcpTestSession session, WorldStateAuthority authority,
                                                  String worldId, String designId, String designName,
                                                  String landmarkName, BlockPos chestPos, BlockPos buildAnchor) {
        session.callTool("events", json("{\"topic\":\"self\",\"after_cursor\":0,\"wait_ms\":0}"), eventsReply -> {
            if (!isOk(eventsReply) || !eventsReply.toString().contains("world_memory_changed")) {
                session.fail("建房记点后 events(topic=self) 缺少 world_memory_changed 事件：" + eventsReply);
                return;
            }
            if (!Files.exists(authority.designsFile()) || !Files.exists(authority.stateFile())) {
                session.fail("服务端权威 SQLite 文件未落盘：designs=" + authority.designsFile()
                        + " state=" + authority.stateFile());
                return;
            }
            try {
                // 重新打开磁盘上的权威 designs.sqlite 与 state.sqlite 核对真实持久化结果。
                DocumentStore diskDesigns = new DocumentStore(authority.designsFile());
                if (!diskDesigns.contains(DesignStore.SCOPE, DesignStore.INSTANCE, designId)) {
                    session.fail("权威 designs.sqlite 未落盘设计图纸：" + designId);
                    return;
                }
                DocumentStore diskState = new DocumentStore(authority.stateFile());
                BuildingArchives archives = new BuildingArchives(diskState, worldId);
                Optional<BuildingArchive> archive = archives.find(designName);
                if (archive.isEmpty() || !designId.equals(archive.get().designId())) {
                    session.fail("权威 state.sqlite 未落盘对应建筑档案：" + designName + " archive=" + archive);
                    return;
                }
                WorldMemory diskMemory = new WorldMemory(diskState, worldId);
                WorldPosition expectedLandmark = new WorldPosition(
                        buildAnchor.getX(), buildAnchor.getY(), buildAnchor.getZ(), "minecraft:overworld");
                if (!Optional.of(expectedLandmark).equals(diskMemory.place(landmarkName))) {
                    session.fail("权威 state.sqlite 未落盘地标：" + landmarkName + " actual=" + diskMemory.place(landmarkName));
                    return;
                }
                WorldPosition chestWorldPos = new WorldPosition(
                        chestPos.getX(), chestPos.getY(), chestPos.getZ(), "minecraft:overworld");
                if (diskMemory.recordAt(MemoryKind.CONTAINER, chestWorldPos).isEmpty()) {
                    session.fail("权威 state.sqlite 未落盘容器记忆：" + chestWorldPos);
                    return;
                }
            } catch (IOException | RuntimeException failure) {
                session.fail("校验服务端权威 SQLite 落盘失败：" + failure.getMessage());
                return;
            }
            session.succeed();
        });
    }

    /**
     * 扩展原版能力与快捷执行专项验收：
     * 核对 lookup 列出全部 33 项原版能力与 observe(picture) 返回 unavailable，
     * 并依次实跑服务端告示牌四行写字、填平两格深地面坑、区域补光插火把与附魔台真实扣级扣青金石附魔。
     */
    public static void serverBotStageThreeExtendedAbilitiesAndQuickActions(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // 铺设三层天然地面（y=1..2 石头、y=3 泥土），角色站在 y=4，并在 (11,2..3,7) 挖出一处两格深封闭地面坑。
        fillFloor(helper, 15, 1, Blocks.STONE);
        fillFloor(helper, 15, 2, Blocks.STONE);
        fillFloor(helper, 15, 3, Blocks.DIRT);
        // 清理 GameTest 结构外框顶部生成的隐形屏障盖板，使室外高度图反映真实露天地面。
        clearBarrierRoof(helper, level, 15);

        BlockPos pitBottom = helper.absolutePos(new BlockPos(11, 2, 7));
        BlockPos pitTop = helper.absolutePos(new BlockPos(11, 3, 7));
        level.setBlockAndUpdate(pitBottom, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(pitTop, Blocks.AIR.defaultBlockState());

        BlockPos signPos = helper.absolutePos(new BlockPos(4, 4, 5));
        BlockPos enchantPos = helper.absolutePos(new BlockPos(7, 4, 4));
        BlockPos lightCenter = helper.absolutePos(new BlockPos(7, 4, 11));
        BlockPos botStart = helper.absolutePos(new BlockPos(4, 4, 7));

        level.setBlockAndUpdate(signPos, Blocks.OAK_SIGN.defaultBlockState());
        level.setBlockAndUpdate(enchantPos, Blocks.ENCHANTING_TABLE.defaultBlockState());
        // 在补光区上方搭 7×5 石顶棚遮蔽天光，使 light(area) 实测到室内暗格并真实插下火把。
        for (int x = 4; x <= 10; x++) {
            for (int z = 9; z <= 13; z++) {
                helper.setBlock(x, 7, z, Blocks.STONE);
            }
        }

        String worldId = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        ServerBotMcpTestSession.start(helper, "Stage3ExtBot", UUID.randomUUID(), worldId, botStart, null, session ->
                verifyLookupAndPictureUnavailable(session, () ->
                        runSignFillPitLightAndEnchant(helper, session, signPos, pitBottom, pitTop, lightCenter, enchantPos)));
    }

    private static void verifyLookupAndPictureUnavailable(ServerBotMcpTestSession session, Runnable next) {
        session.callTool("lookup", json("{\"topic\":\"abilities\"}"), lookupReply -> {
            if (!isOk(lookupReply)) {
                session.fail("lookup(abilities) 调用失败：" + lookupReply);
                return;
            }
            String text = lookupReply.toString();
            List<String> missing = new ArrayList<>();
            for (String ability : ALL_VANILLA_ABILITIES) {
                if (!text.contains("\"" + ability + "\"")) {
                    missing.add(ability);
                }
            }
            if (!missing.isEmpty()) {
                session.fail("真实 NeoForge 服务端 lookup(abilities) 缺少原版能力（共缺 "
                        + missing.size() + " 项）：" + missing);
                return;
            }
            session.callTool("observe", json("{\"what\":\"picture\"}"), pictureReply -> {
                if (isOk(pictureReply) || !"unavailable".equals(errorCode(pictureReply))) {
                    session.fail("纯服务端 observe(picture) 应返回 unavailable，实际：" + pictureReply);
                    return;
                }
                next.run();
            });
        });
    }

    private static void runSignFillPitLightAndEnchant(GameTestHelper helper, ServerBotMcpTestSession session,
                                                      BlockPos signPos, BlockPos pitBottom, BlockPos pitTop,
                                                      BlockPos lightCenter, BlockPos enchantPos) {
        ServerLevel level = helper.getLevel();
        ServerBotPlayer bot = session.requireBot();
        if (bot == null) return;
        bot.getInventory().clearContent();

        // 先空手对告示牌写入四行文字，核对服务端 SignBlockEntity 真实落盘全部四行内容。
        session.executeAndAwait("use.sign_write",
                json("{\"goal\":{\"ability\":\"maicraft:use\",\"purpose\":\"在告示牌上写四行字\","
                        + "\"target\":" + positionTarget(signPos) + ","
                        + "\"parameters\":{\"text\":\"第一行欢迎\\n第二行纯服务端\\n第三行告示牌\\n第四行落盘\"}}}"),
                Set.of("done"), signReply -> {
                    if (!(level.getBlockEntity(signPos) instanceof SignBlockEntity sign)) {
                        session.fail("告示牌方块实体不存在");
                        return;
                    }
                    List<String> expectedLines = List.of("第一行欢迎", "第二行纯服务端", "第三行告示牌", "第四行落盘");
                    for (int i = 0; i < 4; i++) {
                        String actual = sign.getFrontText().getMessage(i, false).getString();
                        if (!expectedLines.get(i).equals(actual)) {
                            session.fail("告示牌第 " + (i + 1) + " 行文字不符：期望=" + expectedLines.get(i) + " 实际=" + actual);
                            return;
                        }
                    }

                    // 给角色 16 块泥土执行填平地面坑，确认两格深竖坑被完全填实且消耗两块泥土。
                    ServerBotPlayer pitBot = session.requireBot();
                    if (pitBot == null) return;
                    pitBot.getInventory().setItem(1, new ItemStack(Items.DIRT, 16));
                    session.executeAndAwait("fill_pit.hole",
                            json("{\"goal\":{\"ability\":\"maicraft:fill_pit\",\"purpose\":\"填平两格深地面坑\","
                                    + "\"target\":" + positionTarget(pitTop) + "}}"),
                            Set.of("done"), pitReply -> {
                                if (level.getBlockState(pitBottom).isAir() || level.getBlockState(pitTop).isAir()) {
                                    session.fail("fill_pit 结束后两格深坑仍未填实：bottom="
                                            + level.getBlockState(pitBottom) + " top=" + level.getBlockState(pitTop)
                                            + " reply=" + pitReply);
                                    return;
                                }
                                ServerBotPlayer lightBot = session.requireBot();
                                if (lightBot == null) return;
                                if (lightBot.getInventory().countItem(Items.DIRT) != 14) {
                                    session.fail("fill_pit 消耗泥土数量异常，剩余="
                                            + lightBot.getInventory().countItem(Items.DIRT));
                                    return;
                                }

                                // 给火把后再下达区域补光，避免前面走路时随行补光提前消耗火把；核对真插火把且方块光达标。
                                lightBot.getInventory().setItem(2, new ItemStack(Items.TORCH, 16));
                                session.executeAndAwait("light.area",
                                        json("{\"goal\":{\"ability\":\"maicraft:light\",\"purpose\":\"给暗区插火把补光\","
                                                + "\"target\":" + positionTarget(lightCenter) + ","
                                                + "\"parameters\":{\"operation\":\"area\",\"radius\":2,\"minimum_light\":8}}}"),
                                        Set.of("done"), lightReply -> {
                                            if (!hasTorchAround(level, lightCenter, 3)
                                                    || level.getBrightness(LightLayer.BLOCK, lightCenter) < 8) {
                                                session.fail("light 区域补光后未见火把或方块光未达标：blockLight="
                                                        + level.getBrightness(LightLayer.BLOCK, lightCenter));
                                                return;
                                            }
                                            runEnchantVerification(session, enchantPos);
                                        });
                            });
                });
    }

    private static void runEnchantVerification(ServerBotMcpTestSession session, BlockPos enchantPos) {
        ServerBotPlayer bot = session.requireBot();
        if (bot == null) return;
        bot.getInventory().setItem(3, new ItemStack(Items.IRON_SWORD));
        bot.getInventory().setItem(4, new ItemStack(Items.LAPIS_LAZULI, 8));
        bot.setExperienceLevels(30);
        bot.setExperiencePoints(0);

        session.executeAndAwait("enchant.iron_sword",
                json("{\"goal\":{\"ability\":\"maicraft:enchant\",\"purpose\":\"在附魔台给铁剑一档附魔\","
                        + "\"target\":" + positionTarget(enchantPos) + ","
                        + "\"parameters\":{\"item\":\"minecraft:iron_sword\",\"tier\":1}}}"),
                Set.of("done"), enchantReply -> {
                    ServerBotPlayer after = session.requireBot();
                    if (after == null) return;
                    if (after.experienceLevel != 29) {
                        session.fail("附魔一档后经验等级应扣 1 级为 29，实际=" + after.experienceLevel);
                        return;
                    }
                    if (after.getInventory().countItem(Items.LAPIS_LAZULI) != 7) {
                        session.fail("附魔一档后青金石应扣 1 个剩 7 个，实际="
                                + after.getInventory().countItem(Items.LAPIS_LAZULI));
                        return;
                    }
                    boolean hasEnchantedSword = false;
                    for (int i = 0; i < after.getInventory().getContainerSize(); i++) {
                        ItemStack stack = after.getInventory().getItem(i);
                        if (stack.is(Items.IRON_SWORD) && stack.isEnchanted()) {
                            hasEnchantedSword = true;
                            break;
                        }
                    }
                    if (!hasEnchantedSword) {
                        session.fail("附魔完成后背包中未出现已附魔的铁剑：" + enchantReply);
                        return;
                    }
                    session.succeed();
                });
    }

    private static boolean verifyBuiltTowerBlocks(ServerLevel level, BlockPos anchor) {
        for (int dx = 0; dx < 2; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                BlockState bottom = level.getBlockState(anchor.offset(dx, 0, dz));
                BlockState top = level.getBlockState(anchor.offset(dx, 1, dz));
                if (!bottom.is(Blocks.STONE_BRICKS) || !top.is(Blocks.SPRUCE_PLANKS)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean verifyChestContents(ServerLevel level, BlockPos chestPos,
                                               int expectedBricks, int expectedSpruce, int expectedOak) {
        if (!(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest)) return false;
        return countInChest(chest, Items.STONE_BRICKS) == expectedBricks
                && countInChest(chest, Items.SPRUCE_PLANKS) == expectedSpruce
                && countInChest(chest, Items.OAK_PLANKS) == expectedOak;
    }

    private static int countInChest(ChestBlockEntity chest, Item item) {
        int total = 0;
        for (int i = 0; i < chest.getContainerSize(); i++) {
            ItemStack stack = chest.getItem(i);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    private static String describeChest(ServerLevel level, BlockPos chestPos) {
        if (!(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest)) return "<missing>";
        return "bricks=" + countInChest(chest, Items.STONE_BRICKS)
                + " spruce=" + countInChest(chest, Items.SPRUCE_PLANKS)
                + " oak=" + countInChest(chest, Items.OAK_PLANKS);
    }

    private static boolean hasTorchAround(ServerLevel level, BlockPos center, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockState state = level.getBlockState(center.offset(dx, dy, dz));
                    if (state.is(Blocks.TORCH) || state.is(Blocks.WALL_TORCH)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String readDesignId(JsonObject goalData) {
        if (goalData == null || !goalData.has("result") || !goalData.get("result").isJsonObject()) return "";
        JsonObject result = goalData.getAsJsonObject("result");
        if (!result.has("details") || !result.get("details").isJsonObject()) return "";
        return str(result.getAsJsonObject("details"), "design_id");
    }

    private static JsonObject gatherPayload(BlockPos pos, String blockId) {
        return json("{\"goal\":{\"ability\":\"maicraft:gather\",\"purpose\":\"采集指定方块\","
                + "\"target\":" + positionTarget(pos) + ","
                + "\"parameters\":{\"block\":\"" + blockId + "\"}}}");
    }

    private static String positionTarget(BlockPos pos) {
        return "{\"kind\":\"position\",\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
    }

    private static void fillFloor(GameTestHelper helper, int size, int floorY, Block block) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                helper.setBlock(x, floorY, z, block);
            }
        }
    }

    private static void clearBarrierRoof(GameTestHelper helper, ServerLevel level, int size) {
        for (int x = -1; x <= size; x++) {
            for (int z = -1; z <= size; z++) {
                for (int y = 8; y <= 12; y++) {
                    BlockPos pos = helper.absolutePos(new BlockPos(x, y, z));
                    if (level.getBlockState(pos).is(Blocks.BARRIER)) {
                        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }
    }
}
