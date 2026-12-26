// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeCandidates;
import org.maiwithu.maicraft.behavior.perception.looking.LooksAfterReading;
import org.maiwithu.maicraft.behavior.perception.looking.WhatWasRead;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.LocalizedIdResolver;
import org.maiwithu.maicraft.game.world.ReadsItemDescriptions;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.game.world.ReadsRegisteredIds;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.ability.RequiredMod;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.knowledge.KnowledgeDocument;
import org.maiwithu.maicraft.kernel.knowledge.KnowledgeNotReady;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.mcp.knowledge.KnowledgeLibrary;
import org.maiwithu.maicraft.mcp.knowledge.KnowledgePages;
import org.maiwithu.maicraft.mcp.knowledge.RecipePages;
import org.maiwithu.maicraft.mcp.knowledge.web.WebKnowledgeService;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * lookup：查资料。不带 id 和 query 时返回全部能力的一行签名，宿主开局可以直接放进上下文；
 * 带 id 时返回这个能力的完整说明与参数表；带 query 时按名字和用途搜索。列能力时顶上附一行
 * installed_mods：这局装上了哪些联动模组（只列 ID）。宿主可以据此判断模组相关能力可不可用；
 * 随包的玩法技能由服务端自己按它筛，不再需要宿主转手。
 *
 * <p>topic=knowledge 查资料：随包的机制常识、物品资料页、联动模组登记的资料（思索、任务书……）。
 * 不带 id、query 列目录并附各来源现状，query 按关键词找，id 读一篇；id 给物品的注册 ID 读它的物品资料页。
 * 目录与搜索清单装到一次回包的预算以内，装不下的行折起来记账；正文太长时按行装一页，照 offset 翻页读得回全文。
 * 物品资料页与模组的资料要读游戏现场，在客户端线程上读；角色不在世界里时只查得到随包常识，并如实说明。
 *
 * <p>topic=recipe 查配方：id 是物品 ID，默认给配方页（怎么做出它），uses=true 给用途页（能拿它做什么、
 * 它当工作站能做什么）；query 单独给时按名字找物品 ID，与 id 一起给时按词过滤那一页（产出或原料沾词的才留），
 * 命中太多的一段只给总数与缩窄建议；条数不多但条目太大装不下时，装得下的类别组照常列出，
 * 装不下的组折起来记账（folded），不再整包退回 too_large。配方要读游戏现场，角色不在世界里时回答 not_in_world。
 *
 * <p>topic=wiki 联网查 Minecraft Wiki 与 MC百科（{@link WikiTopic}）：在 MCP 请求线程上联网，不交给客户端线程；
 * 启动开关关着时照实说关着。
 */
public final class LookupTool implements McpTool {
    private static final List<String> TOPICS = List.of("abilities", "knowledge", "wiki", "recipe");
    /** 一篇资料一刻准备不完时最多等多久；客户端每刻接着准备一点。 */
    private static final Duration PREPARE_WAIT = Duration.ofSeconds(10);

    private final AbilityRegistry registry;
    private final KnowledgeLibrary knowledge;
    // 角色不在世界里时的退路：只有随包常识，不碰游戏现场。
    private final KnowledgeLibrary offline = KnowledgeLibrary.offline();
    private final RecipeLookup recipes;
    private final ReadsItemDescriptions items;
    private final ReadsRegisteredIds registered;
    private final GameThread gameThread;
    private final Supplier<List<String>> installedMods;
    private final WikiTopic wiki;
    /** 查完配方告诉闲时看：角色闲着时翻开那一页给观众看，查到的内容不变。 */
    private final LooksAfterReading looks;
    /** 当前游戏语言的名称读取接口：topic=recipe / knowledge 的 id 写了中文名时反查标准英文 ID。 */
    private final ReadsLocalizedNames localizedNames;
    /** 能做出一样东西的候选做法清单（照身上现货对照缺料）：topic=recipe 时附在配方页后面；没接上时不附。 */
    private final RecipeCandidates craftable;

    /**
     * @param knowledge    知识库：随包常识、物品资料页与联动模组的资料来源
     * @param recipes      配方查询
     * @param items        读物品名字、按名字找物品
     * @param registered   本实例注册了哪些 ID：物品 ID 写错时从这里挑相近的名字
     * @param gameThread   读游戏现场的部分交给游戏主线程
     * @param installedMods 这局登记上的联动模组 ID：每次列能力时问一遍，联动中途停用的就不再列
     * @param web          联网查 Wiki：开关关着时传 {@link WebKnowledgeService#off()}
     */
    public LookupTool(AbilityRegistry registry, KnowledgeLibrary knowledge, RecipeLookup recipes,
                      ReadsItemDescriptions items, ReadsRegisteredIds registered, GameThread gameThread,
                      Supplier<List<String>> installedMods, WebKnowledgeService web) {
        this(registry, knowledge, recipes, items, registered, gameThread, installedMods, web, LooksAfterReading.NONE);
    }

    /** @param looks 查完配方告诉闲时看；不演的给 {@link LooksAfterReading#NONE} */
    public LookupTool(AbilityRegistry registry, KnowledgeLibrary knowledge, RecipeLookup recipes,
                      ReadsItemDescriptions items, ReadsRegisteredIds registered, GameThread gameThread,
                      Supplier<List<String>> installedMods, WebKnowledgeService web, LooksAfterReading looks) {
        this(registry, knowledge, recipes, items, registered, gameThread, installedMods, web, looks,
                ReadsLocalizedNames.NONE);
    }

    /** @param localizedNames 当前游戏语言的名称读取接口：id 写了中文名时反查标准英文 ID */
    public LookupTool(AbilityRegistry registry, KnowledgeLibrary knowledge, RecipeLookup recipes,
                      ReadsItemDescriptions items, ReadsRegisteredIds registered, GameThread gameThread,
                      Supplier<List<String>> installedMods, WebKnowledgeService web, LooksAfterReading looks,
                      ReadsLocalizedNames localizedNames) {
        this(registry, knowledge, recipes, items, registered, gameThread, installedMods, web, looks,
                localizedNames, null);
    }

    /**
     * @param craftable 候选做法清单：角色自己动手做每条配方照身上现货缺什么；启动时没接上（角色还没进世界）给 null，
     *                  topic=recipe 就不附这一节
     */
    public LookupTool(AbilityRegistry registry, KnowledgeLibrary knowledge, RecipeLookup recipes,
                      ReadsItemDescriptions items, ReadsRegisteredIds registered, GameThread gameThread,
                      Supplier<List<String>> installedMods, WebKnowledgeService web, LooksAfterReading looks,
                      ReadsLocalizedNames localizedNames, RecipeCandidates craftable) {
        this.looks = Objects.requireNonNull(looks, "looks");
        this.localizedNames = Objects.requireNonNull(localizedNames, "localizedNames");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.knowledge = Objects.requireNonNull(knowledge, "knowledge");
        this.recipes = Objects.requireNonNull(recipes, "recipes");
        this.items = Objects.requireNonNull(items, "items");
        this.registered = Objects.requireNonNull(registered, "registered");
        this.gameThread = Objects.requireNonNull(gameThread, "gameThread");
        this.installedMods = Objects.requireNonNull(installedMods, "installedMods");
        this.craftable = craftable;
        this.wiki = new WikiTopic(web);
    }

    /** 离线的 lookup：角色永远不在世界里，只查得到能力与随包常识，没有联动模组，联网查询关着；接口快照与离线测试用。 */
    public LookupTool(AbilityRegistry registry, KnowledgeLibrary knowledge) {
        this(registry, knowledge, new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)), NO_ITEMS,
                NO_IDS, NEVER_IN_WORLD, List::of, WebKnowledgeService.off());
    }

    /** 离线时没有注册表可读：写错的 ID 只说不存在。 */
    private static final ReadsRegisteredIds NO_IDS = new ReadsRegisteredIds() {
        @Override public List<String> ids(IdKind kind) {
            return List.of();
        }

        @Override public List<String> tags(IdKind kind) {
            return List.of();
        }
    };

    /** 离线时没有物品可读。 */
    private static final ReadsItemDescriptions NO_ITEMS = new ReadsItemDescriptions() {
        @Override public Optional<ItemDescription> describe(String itemId) {
            return Optional.empty();
        }

        @Override public List<String> search(List<String> terms) {
            return List.of();
        }

        @Override public String nameOf(String itemId) {
            return itemId;
        }
    };

    /** 离线时角色永远不在世界里。 */
    private static final GameThread NEVER_IN_WORLD = new GameThread() {
        @Override public <T> T call(Function<TickContext, T> work) {
            throw new NotInWorld();
        }
    };

    @Override public String name() {
        return ToolCatalog.LOOKUP;
    }

    @Override public JsonObject call(JsonObject arguments) {
        RequestCheck check = new RequestCheck();
        check.rejectUnknownFields(arguments, "", List.of("topic", "id", "query", "url", "uses", "offset"));
        String topic = check.choice(arguments, "topic", "topic", TOPICS);
        String id = check.text(arguments, "id", "id", false);
        String query = check.text(arguments, "query", "query", false);
        String url = check.text(arguments, "url", "url", false);
        Boolean uses = check.bool(arguments, "uses", "uses");
        Integer offset = check.integer(arguments, "offset", "offset", false);
        // 查配方是唯一的例外：id 精确点名、query 按词收窄，一起给就是"它里面沾这些词的部分"。
        if (id != null && query != null && !"recipe".equals(topic)) {
            check.error("query", "id 和 query 只能给一个", "精确查用 id，搜索用 query");
        }
        if (url != null && !"wiki".equals(topic)) check.error("url", "url 只在 topic=wiki 时用", null);
        // offset 翻页只在读一篇时用：wiki 读条目按段翻，knowledge 读资料正文按行翻。
        if (offset != null && !"wiki".equals(topic) && !"knowledge".equals(topic)) {
            check.error("offset", "offset 只在 topic=wiki 或 topic=knowledge 读一篇时用", null);
        }
        if (offset != null && "knowledge".equals(topic) && id == null) {
            check.error("offset", "offset 在 topic=knowledge 读一篇（给 id）时用", "照抄上一页的 next_offset");
        }
        if (offset != null && offset < 0) check.error("offset", "offset 不能是负数", "0 或更大的整数");
        if ("wiki".equals(topic)) wiki.check(check, id, query, url, offset);
        if (uses != null && !"recipe".equals(topic)) check.error("uses", "uses 只在 topic=recipe 时用", null);
        if ("recipe".equals(topic) && id == null && query == null) {
            check.error("id", "topic=recipe 要给物品 ID（id）或名字（query）", "例如 id=\"minecraft:furnace\"");
        }
        if (!check.ok()) {
            return ToolReply.error(ErrorCode.INVALID_PARAMETER, "参数有 " + check.errors().size() + " 处问题",
                    check.errors(), null);
        }
        if ("knowledge".equals(topic)) {
            return knowledgeNow(id, query, offset, check);
        }
        if ("recipe".equals(topic)) {
            return recipeNow(id, query, Boolean.TRUE.equals(uses), check);
        }
        if ("wiki".equals(topic)) {
            return wiki.answer(query, url, offset, check.notes());
        }
        if (id != null) {
            return ability(id, check);
        }
        String needle = query == null ? null : query.toLowerCase(Locale.ROOT);
        JsonArray list = new JsonArray();
        for (AbilityModule module : registry.all()) {
            AbilitySpec spec = module.spec();
            if (spec.listing() != Listing.LISTED) continue;
            if (needle != null && !spec.id().contains(needle) && !spec.summary().toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            list.add(signature(spec));
        }
        JsonObject data = new JsonObject();
        // 顶上一行这局装了哪些联动模组：靠模组的能力 required_mods 不一定写全，宿主拿这一行判断就够。
        JsonArray mods = new JsonArray();
        installedMods.get().forEach(mods::add);
        data.add("installed_mods", mods);
        data.add("abilities", list);
        return ToolReply.ok(data, check.notes(), null);
    }

    // 查资料在客户端线程上做：物品资料页与模组的资料都读游戏现场。一篇资料一刻准备不完（思索场景要在演示世界里放一遍）
    // 就下一刻接着读同一篇，等到准备好或超时；超时如实说还在准备，不拿半截冒充完整的。
    // 角色不在世界里时退到只有随包常识的那份，并如实说这一次查不到物品与模组的资料；客户端迟迟轮不到就回答 busy。
    private JsonObject knowledgeNow(String id, String query, Integer offset, RequestCheck check) {
        long deadline = System.nanoTime() + PREPARE_WAIT.toNanos();
        while (true) {
            try {
                return knowledgeOnce(id, query, offset, check);
            } catch (KnowledgeNotReady preparing) {
                if (System.nanoTime() > deadline) {
                    return ToolReply.error(ErrorCode.BUSY, "这篇资料还在准备：" + preparing.getMessage() + "；过一会儿再读同一篇");
                }
            }
        }
    }

    private JsonObject knowledgeOnce(String id, String query, Integer offset, RequestCheck check) {
        try {
            return gameThread.call(context -> knowledge(knowledge, id, query, offset,
                    new ArrayList<>(check.notes()), localizedNames));
        } catch (GameThread.NotInWorld absent) {
            List<String> notes = new ArrayList<>(check.notes());
            notes.add("角色不在世界里：这次只查得到随包的机制常识，物品资料页与模组的资料要进了世界才读得到");
            return knowledge(offline, id, query, offset, notes, localizedNames);
        } catch (GameThread.Busy busy) {
            return ToolReply.error(ErrorCode.BUSY, "游戏这会儿腾不出手查资料：" + busy.getMessage() + "；稍后再试");
        }
    }

    /**
     * 查资料：给 id 读一篇正文（完整地址、末段名或物品的注册 ID 都行，正文太长时按行翻页），给 query 按关键词找，
     * 都不给就列出目录并附各来源现状。常识只讲游戏规则，让角色去做时看对应能力的说明。
     */
    private static JsonObject knowledge(KnowledgeLibrary knowledge, String id, String query, Integer offset,
            List<String> notes, ReadsLocalizedNames localizedNames) {
        if (id != null) {
            KnowledgeDocument document = knowledge.find(id).orElse(null);
            if (document == null) {
                // 资料目录未直接命中且传入了中文等非命名空间名称时，反查物品 ID 读物品资料页。
                LocalizedIdResolver.Resolution resolved = LocalizedIdResolver.resolve(localizedNames, IdKind.ITEM, id);
                if (resolved instanceof LocalizedIdResolver.Resolution.Resolved matched) {
                    document = knowledge.find(matched.id()).orElse(null);
                } else if (resolved instanceof LocalizedIdResolver.Resolution.Ambiguous ambiguous) {
                    return ToolReply.error(ErrorCode.INVALID_PARAMETER,
                            LocalizedIdResolver.ambiguousMessage(IdKind.ITEM, id, ambiguous));
                }
            }
            if (document == null) {
                return ToolReply.error(ErrorCode.UNKNOWN_ID, "没有这篇资料：" + id
                        + "；不带 id 调用 lookup(topic=knowledge) 看目录，或者用 query 按关键词找");
            }
            if (!document.uri().equals(id.strip())) {
                notes.add("id \"" + id + "\" 按 " + document.uri() + " 读取");
            }
            int totalLines = KnowledgePages.lines(document.text());
            int fromLine = offset == null ? 0 : offset;
            if (fromLine > 0 && fromLine >= totalLines) {
                return ToolReply.error(ErrorCode.INVALID_PARAMETER, "参数有 1 处问题",
                        List.of(new FieldError("offset",
                                totalLines == 0 ? "这篇没有正文，没有下一页"
                                        : "这一篇共 " + totalLines + " 行，offset 最大是 " + (totalLines - 1),
                                "0")), null);
            }
            KnowledgePages.Page page = KnowledgePages.document(document.uri(), document.title(), document.text(), fromLine);
            JsonObject next = null;
            if (page.nextLine() != null) {
                // 正文长到折了账：告诉调用方这次给了多少、怎么接着读，folded 里的字数是没给出来的那部分。
                notes.add("这篇正文共 " + page.totalLines() + " 行约 " + document.text().length() + " 字，一次给不下；"
                        + "这次从第 " + (fromLine + 1) + " 行读起，folded 里是没给出来的字数，照抄 next 读下一页");
                JsonObject arguments = new JsonObject();
                arguments.addProperty("topic", "knowledge");
                arguments.addProperty("id", document.uri());
                arguments.addProperty("offset", page.nextLine());
                next = ToolReply.next(ToolCatalog.LOOKUP, arguments);
            }
            return ToolReply.ok(page.content(), notes, next);
        }
        List<KnowledgeDocument.Entry> entries = query == null ? knowledge.listing() : knowledge.matching(query);
        KnowledgePages.Listing listing = KnowledgePages.listing(entries,
                query == null ? knowledge.sourceStatuses() : null);
        if (listing.foldedRows() > 0) {
            // 装不下的行折在 folded 里记账：总数如实，指一条把问题收窄的路。
            notes.add(query == null
                    ? "资料目录共 " + entries.size() + " 篇，一次列不下，这次列出前 " + listing.listedRows()
                            + " 篇；给 query 按关键词找要读的那篇"
                    : "命中 " + entries.size() + " 篇，按相关度列出最靠前的 " + listing.listedRows()
                            + " 篇；换个更具体的关键词再查");
        }
        JsonObject data = listing.content();
        JsonObject next = null;
        if (query != null) {
            // 找到了就建议读排在最前的那篇；没找到不等于没有这条规则，建议列出完整目录自己挑。
            JsonObject arguments = new JsonObject();
            arguments.addProperty("topic", "knowledge");
            if (!entries.isEmpty()) arguments.addProperty("id", entries.getFirst().uri());
            next = ToolReply.next(ToolCatalog.LOOKUP, arguments);
        }
        return ToolReply.ok(data, notes, next);
    }

    // 查配方在游戏主线程上做：配方查看器与游戏配方表都在游戏主线程上读。角色不在世界里时没有配方表可读。
    // 给了 id 就查它的页（query 有就当过滤词），只给 query 才是按名字找物品。
    private JsonObject recipeNow(String id, String query, boolean uses, RequestCheck check) {
        try {
            return gameThread.call(context -> id != null ? recipe(id, uses, query, check) : recipeSearch(query, check));
        } catch (GameThread.NotInWorld absent) {
            return ToolReply.error(ErrorCode.NOT_IN_WORLD, "角色不在世界里，读不到配方；进了世界再查");
        } catch (GameThread.Busy busy) {
            return ToolReply.error(ErrorCode.BUSY, "游戏这会儿腾不出手查配方：" + busy.getMessage() + "；稍后再试");
        }
    }

    // 配方页或用途页：物品 ID 要在注册表里（给中文名时唯一命中自动反查，多候选报错给清单）；
    // 给了过滤词就只留沾词的配方，跳过了哪个配方查看器、为什么写进 notes。
    private JsonObject recipe(String rawId, boolean uses, String query, RequestCheck check) {
        String itemId = rawId.strip().toLowerCase(Locale.ROOT);
        List<String> notes = new ArrayList<>(check.notes());
        Optional<ReadsItemDescriptions.ItemDescription> item = items.describe(itemId);
        if (item.isEmpty()) {
            LocalizedIdResolver.Resolution resolved = LocalizedIdResolver.resolve(localizedNames, IdKind.ITEM, rawId);
            if (resolved instanceof LocalizedIdResolver.Resolution.Resolved matched) {
                itemId = matched.id();
                item = items.describe(itemId);
                if (item.isPresent()) {
                    notes.add("id \"" + rawId.strip() + "\" 按 " + itemId + "（" + matched.label() + "）读取");
                }
            } else if (resolved instanceof LocalizedIdResolver.Resolution.Ambiguous ambiguous) {
                return ToolReply.error(ErrorCode.INVALID_PARAMETER,
                        LocalizedIdResolver.ambiguousMessage(IdKind.ITEM, rawId, ambiguous));
            }
        }
        if (item.isEmpty()) {
            // 写岔的物品 ID 带上本实例里相近的名字，再提示只知道名字时怎么找。
            return ToolReply.error(ErrorCode.UNKNOWN_ID, registered.missing(IdKind.ITEM, rawId.strip())
                    + "；只知道名字时用 lookup(topic=recipe, query=名字) 找它的 ID");
        }
        List<String> terms = terms(query);
        JsonObject data;
        if (uses) {
            RecipeLookup.Answer asIngredient = recipes.using(itemId);
            RecipeLookup.Answer asWorkstation = recipes.atWorkstation(itemId);
            data = RecipePages.uses(itemId, item.get().name(), asIngredient, asWorkstation, terms);
            addAll(notes, asIngredient.notes());
            addAll(notes, asWorkstation.notes());
            // 过滤后两段全空：直说不沾边，换个词或者放弃。
            if (!terms.isEmpty() && !RecipePages.hasMatch(asIngredient, terms) && !RecipePages.hasMatch(asWorkstation, terms)) {
                notes.add("它的用途里没有沾「" + query.strip() + "」的配方；换个更具体的词，或不带 query 重查");
            }
        } else {
            RecipeLookup.Answer making = recipes.making(itemId);
            data = RecipePages.making(itemId, item.get().name(), making, terms);
            addAll(notes, making.notes());
            if (making.answered() && making.recipes().isEmpty()) {
                notes.add("在 " + making.readFrom() + " 里没有做出它的配方；这不代表拿不到，可能要挖、打、交易或在世界里找");
            } else if (!terms.isEmpty() && !RecipePages.hasMatch(making, terms)) {
                notes.add("做出它的配方里没有沾「" + query.strip() + "」的；换个更具体的词，或不带 query 重查");
            }
            // 角色自己动手做的候选做法附在页后：每条带配方注册 ID（obtain 的 recipe 参数点名就用它）与身上现货对照的缺料。
            // 要读游戏配方表与背包，已经在游戏主线程的这一问里；没接上（还没进世界建好）就不附这一节。
            if (craftable != null) {
                data.add("craftable", RecipePages.craftable(
                        craftable.of(new WantedItem(itemId), 1)));
            }
        }
        // 查了这一样的配方：角色闲着时翻开查看器的那一页（没装查看器就对着背包盘算一会儿）。
        looks.justRead(WhatWasRead.recipe(itemId, uses));
        return ToolReply.ok(data, notes, null);
    }

    // 按空白与标点切词、全部小写：找物品与过滤配方共用这一套切法；过滤时每个词都要命中，越给越窄。
    private static List<String> terms(String query) {
        if (query == null) return List.of();
        return Arrays.stream(query.toLowerCase(Locale.ROOT).split("[\\s,，、;；。?？!！]+"))
                .filter(term -> !term.isEmpty()).toList();
    }

    // 按名字找物品 ID：名字或 ID 对得上全部关键词的都列出来；next 建议读第一个的配方页。
    private JsonObject recipeSearch(String query, RequestCheck check) {
        List<String> terms = terms(query);
        List<String> found = terms.isEmpty() ? List.of() : items.search(terms);
        JsonArray list = new JsonArray();
        for (String itemId : found) {
            JsonObject row = new JsonObject();
            row.addProperty("id", itemId);
            row.addProperty("name", items.nameOf(itemId));
            list.add(row);
        }
        JsonObject data = new JsonObject();
        data.add("items", list);
        JsonObject next = null;
        if (!found.isEmpty()) {
            JsonObject arguments = new JsonObject();
            arguments.addProperty("topic", "recipe");
            arguments.addProperty("id", found.getFirst());
            next = ToolReply.next(ToolCatalog.LOOKUP, arguments);
        }
        return ToolReply.ok(data, check.notes(), next);
    }

    // 两份说明合并时去掉重复的句子：用途页的两部分多半由同一个查看器回答，跳过的原因会重复。
    private static void addAll(List<String> notes, List<String> more) {
        more.stream().filter(note -> !notes.contains(note)).forEach(notes::add);
    }

    /** 一个能力的完整说明：用途、能力说明正文、参数表、接受的目标对象、执行方式、需要的模组。 */
    private JsonObject ability(String rawId, RequestCheck check) {
        String id = rawId.contains(":") ? rawId.toLowerCase(Locale.ROOT)
                : registry.all().stream().map(module -> module.spec().id())
                .filter(candidate -> candidate.endsWith(":" + rawId.toLowerCase(Locale.ROOT))).findFirst()
                .orElse(ModIdentity.MOD_ID + ":" + rawId.toLowerCase(Locale.ROOT));
        AbilityModule module = registry.find(id).orElse(null);
        if (module == null) {
            List<String> missing = registry.missingModsFor(id);
            if (!missing.isEmpty()) {
                return ToolReply.error(ErrorCode.UNKNOWN_ABILITY, "能力 " + rawId + " 需要模组 "
                        + String.join("、", missing) + "，这个实例没装");
            }
            return ToolReply.error(ErrorCode.UNKNOWN_ABILITY, "没有能力 " + rawId + "；" + SimilarAbilities.hint(registry, id));
        }
        AbilitySpec spec = module.spec();
        JsonObject data = signature(spec);
        data.add("parameters", spec.paramSpecs().describe());
        JsonArray mods = new JsonArray();
        spec.requiredMods().stream().map(RequiredMod::modId).sorted().forEach(mods::add);
        data.add("required_mods", mods);
        JsonArray knowledge = new JsonArray();
        spec.knowledgeUris().forEach(knowledge::add);
        data.add("knowledge", knowledge);
        List<String> notes = new ArrayList<>(check.notes());
        try {
            data.addProperty("doc", spec.doc().load());
        } catch (IllegalStateException missing) {
            notes.add("这个能力还没有能力说明正文");
        }
        return ToolReply.ok(data, notes, null);
    }

    /** 一行签名：能力 ID、用途、参数名与类型和能取的值、接受的目标对象、执行方式。 */
    private static JsonObject signature(AbilitySpec spec) {
        JsonObject json = new JsonObject();
        json.addProperty("ability", spec.id());
        json.addProperty("summary", spec.summary());
        List<String> params = new ArrayList<>();
        for (ParamSpec param : spec.paramSpecs().all()) {
            String type = param.type().schemaType();
            // 取值写进签名：选项参数列出全部可选值，数值参数写出上下限。宿主只看得到这一行，
            // 不写清楚它就只能猜，猜错的名字会被参数校验拒下。
            String constraint = param.valueConstraint();
            String values = constraint.isEmpty() ? "" : " (" + constraint + ")";
            if (param.required()) {
                params.add(param.name() + ": " + type + values);
            } else if (param.defaultValue() != null) {
                params.add(param.name() + ": " + type + values + " = " + param.defaultValue());
            } else {
                params.add(param.name() + "?: " + type + values);
            }
        }
        json.addProperty("parameters", String.join(", ", params));
        JsonArray targets = new JsonArray();
        spec.targets().stream().map(ResultJson::lower).sorted().forEach(targets::add);
        json.add("targets", targets);
        json.addProperty("mode", ResultJson.lower(spec.mode()));
        return json;
    }
}
