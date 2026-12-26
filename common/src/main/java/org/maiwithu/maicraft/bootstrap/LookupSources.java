// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryRecipeReads;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeCandidates;
import org.maiwithu.maicraft.behavior.perception.looking.LooksAfterReading;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.GameRecipes;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ClientItemDescriptions;
import org.maiwithu.maicraft.game.world.ClientLocalizedNames;
import org.maiwithu.maicraft.game.world.ClientRegisteredIds;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.game.world.ReadsItemDescriptions;
import org.maiwithu.maicraft.game.world.ReadsRegisteredIds;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.knowledge.KnowledgeSource;
import org.maiwithu.maicraft.mcp.knowledge.IdCatalogPages;
import org.maiwithu.maicraft.mcp.knowledge.ItemPages;
import org.maiwithu.maicraft.mcp.knowledge.KnowledgeLibrary;
import org.maiwithu.maicraft.mcp.knowledge.web.WebHttpClient;
import org.maiwithu.maicraft.mcp.knowledge.web.WebKnowledgeService;
import org.maiwithu.maicraft.mcp.tool.GameThread;
import org.maiwithu.maicraft.mcp.tool.LookupTool;

/**
 * lookup 查得到的东西从哪来：配方先问联动登记的配方查看器，都答不了退到游戏配方表；
 * 知识库 = 物品资料页（总入口）+ 本实例的群系与结构目录 + 联动模组登记的资料来源，物品资料页列各来源跟这件物品有关的条目；
 * 联网查 Wiki 按启动开关建，关着就不发任何请求。启动在联动清单检查完、登记表定下来之后建一次。
 */
public final class LookupSources {

    private LookupSources() {}

    /**
     * @param abilities  能力注册表：查能力说明
     * @param compat     联动登记表：配方查看器、资料来源与这局装上了哪些联动模组
     * @param now        当刻的角色上下文：物品说明、配方表都从角色所在的世界读
     * @param gameThread 读游戏现场的部分交给游戏主线程
     * @param wikiOnline 启动开关：联网查 Wiki 开不开
     * @param minecraftVersion 本实例的 Minecraft 版本：联网查到的网页随回答带上它，版本对不上时一眼看得出
     * @param looks      查完配方告诉闲时看：角色闲着时翻开那一页给观众看
     * @param craftable  能做出一样东西的候选做法清单（照身上现货对照缺料）：还没进世界建不出来时给 null，
     *                   topic=recipe 就不附这一节
     */
    public static LookupTool lookupTool(AbilityRegistry abilities, CompatRegistry compat, Supplier<PlayerContext> now,
            GameThread gameThread, boolean wikiOnline, String minecraftVersion, LooksAfterReading looks,
            RecipeCandidates craftable) {
        RecipeLookup recipes = new RecipeLookup(compat.recipeViewers(), new GameRecipeTable(GameRecipes.fromPlayer(now)));
        ReadsItemDescriptions items = new ClientItemDescriptions(now);
        // 群系与结构目录、配方里物品 ID 写错时挑相近的名字，都读这一份：群系从角色当刻所在世界的注册表读。
        ReadsRegisteredIds registered = new ClientRegisteredIds(now);
        List<KnowledgeSource> modSources = compat.knowledgeSources();
        List<KnowledgeSource> sources = new ArrayList<>();
        sources.add(new ItemPages(items, recipes, modSources));
        // 群系与结构目录：探索认不出群系时指到这一页。
        sources.add(new IdCatalogPages(registered));
        sources.addAll(modSources);
        // 联网查 Wiki 在 MCP 请求线程上联网，开关关着时连 HTTP 客户端都不建。
        WebKnowledgeService wiki = wikiOnline ? new WebKnowledgeService(new WebHttpClient(), true, minecraftVersion)
                : WebKnowledgeService.off();
        // 列能力时顶上那一行装了哪些联动模组，照登记表此刻的样子给：进没进世界都一样。
        return new LookupTool(abilities, new KnowledgeLibrary(sources), recipes, items, registered, gameThread,
                compat::installedModIds, wiki, looks, ClientLocalizedNames.builtIn(), craftable);
    }

    /**
     * 能做出一样东西的候选做法清单：配方从游戏的配方表读，逐条照背包与副手的现货对照缺几样。
     * topic=recipe 的回包用它附一节，obtain 的 recipe 参数点名就点这里给出的配方 ID。
     */
    public static RecipeCandidates craftableCandidates(Supplier<PlayerContext> now, FurnaceFuels fuels) {
        ReadsItemTags tags = LiveCarryReads.itemTags();
        return new RecipeCandidates(new RegistryRecipeReads(now, tags, fuels),
                PlayerViews.backpack(now), LiveCarryReads.offhand(now), tags);
    }
}
