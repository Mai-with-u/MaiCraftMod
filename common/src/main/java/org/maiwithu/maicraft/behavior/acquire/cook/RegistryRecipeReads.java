// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.recipe.RecipeDefinitions;

/**
 * 配方与燃料读取接口的注册表实现：能做出一种东西的有哪些做法、一件东西能烧多久，
 * 都从角色所在世界真实的配方管理器与燃料表读（服务端同步给客户端的数据，含模组配方）。
 *
 * <p>配方按设施种类分开问：合成一条（含石切台）、烧炼一条（熔炉、高炉、烟熏炉）、锻造台升级一条，
 * via 参数认的就是这个分法。
 * 产出写具体物品；原料优先写成标签（配方的原料本来就是"这一类都行"），
 * 对不上任何标签才落成具体物品；注册表里查不到的物品如实说没有做法，不猜。
 *
 * <p>配方按产出物品分好再查（见 {@link RecipesByResult}），配方表换了才重分一次。
 */
public final class RegistryRecipeReads implements ReadsRecipes, ReadsFuels {

    /** 锻造升级配方定义里三格的字段名，按界面上从左到右的先后：模板、要升级的物品、升级材料。 */
    private static final List<String> SMITHING_SLOTS = List.of("template", "base", "addition");

    private final Supplier<PlayerContext> context;
    private final ReadsItemTags tags;
    private final FurnaceFuels fuels;
    /** 按产出分好的配方，与它是照哪一份配方表分的；配方表换了就整份重分。 */
    private RecipesByResult byResult;
    private Collection<RecipeHolder<?>> sortedTable;

    /** @param fuels 一件东西能烧多久，由加载器回答（含模组燃料） */
    public RegistryRecipeReads(Supplier<PlayerContext> context, ReadsItemTags tags, FurnaceFuels fuels) {
        this.fuels = Objects.requireNonNull(fuels, "fuels");
        this.context = Objects.requireNonNull(context, "context");
        this.tags = Objects.requireNonNull(tags, "tags");
    }

    @Override
    public List<WorkstationRecipe> recipesProducing(WantedItem wanted) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            return List.of();
        }
        return byResult(current).producing(wanted, tags);
    }

    // 估一次价要问几十次做法：配方表没换就沿用分好的那份。重进世界、换服务器、重载数据包时服务端重发配方，
    // 配方管理器换上新的一张表，它交出的配方集合也换成新的一份，凭这个认出来再重分。
    private RecipesByResult byResult(PlayerContext current) {
        Collection<RecipeHolder<?>> table = current.gameLevel().getRecipeManager().getRecipes();
        if (byResult == null || sortedTable != table) {
            byResult = new RecipesByResult(table(current));
            sortedTable = table;
        }
        return byResult;
    }

    // 整张配方表按设施种类排成一列：先合成，再熔炉、高炉、烟熏炉，然后石切台，最后锻造台。
    private List<RecipesByResult.Entry> table(PlayerContext current) {
        RecipeManager manager = current.gameLevel().getRecipeManager();
        List<RecipesByResult.Entry> table = new ArrayList<>();
        collect(current, manager, RecipeType.CRAFTING, WorkstationRecipe.Kind.CRAFTING, table);
        collect(current, manager, RecipeType.SMELTING, WorkstationRecipe.Kind.SMELTING, table);
        // 高炉、烟熏炉各有自己的配方表（矿石、金属装备进高炉，食物进烟熏炉），同一件东西可能两种炉子都能烧。
        collect(current, manager, RecipeType.BLASTING, WorkstationRecipe.Kind.BLASTING, table);
        collect(current, manager, RecipeType.SMOKING, WorkstationRecipe.Kind.SMOKING, table);
        collect(current, manager, RecipeType.STONECUTTING, WorkstationRecipe.Kind.STONECUTTING, table);
        collectSmithing(current, manager, table);
        return table;
    }

    @Override
    public int burnTicks(String itemId) {
        var item = BuiltInRegistries.ITEM.getOptional(ResourceLocation.tryParse(itemId.toLowerCase(Locale.ROOT)));
        // 燃料按加载器自己的登记回答（原版燃料与模组燃料都在内）；烧不起来的东西就是 0 刻。
        return item.map(value -> fuels.burnTicks(new ItemStack(value))).orElse(0);
    }

    // 按设施种类收配方：只记下做出什么，原料清单等第一次被问到时才拼（要一格格对标签，整张表都拼太慢）。
    private <I extends RecipeInput, T extends Recipe<I>> void collect(PlayerContext current, RecipeManager manager,
            RecipeType<T> type, WorkstationRecipe.Kind kind, List<RecipesByResult.Entry> table) {
        for (RecipeHolder<?> holder : manager.getAllRecipesFor(type)) {
            var result = holder.value().getResultItem(current.gameLevel().registryAccess());
            if (result == null || result.isEmpty()) {
                continue;
            }
            String resultId = BuiltInRegistries.ITEM.getKey(result.getItem()).toString();
            int count = result.getCount();
            table.add(new RecipesByResult.Entry(resultId, () -> {
                // 合成配方按游戏自己的判断看摆不摆得进 2×2：摆得进的在背包合成格里做，不用先有工作台。
                boolean fitsInInventory = kind == WorkstationRecipe.Kind.CRAFTING
                        && holder.value().canCraftInDimensions(2, 2);
                return Optional.of(new WorkstationRecipe(holder.id().toString(), kind,
                        WantedItem.ofItem(resultId), count, ingredients(holder.value().getIngredients()),
                        fitsInInventory));
            }));
        }
    }

    // 锻造台只收升级配方（钻石装备加下界合金锭这类，出一件新物品）；纹饰配方只给盔甲加花纹、不出新物品，不算做法。
    // 这类配方不交出原料列表（getIngredients 是空的），模板、要升级的物品、升级材料三格从配方自己的序列化格式读回来，
    // 读不回来的那条不算做法，不猜。
    private void collectSmithing(PlayerContext current, RecipeManager manager, List<RecipesByResult.Entry> table) {
        HolderLookup.Provider registries = current.gameLevel().registryAccess();
        for (RecipeHolder<?> holder : manager.getAllRecipesFor(RecipeType.SMITHING)) {
            if (!(holder.value() instanceof SmithingTransformRecipe upgrade)) continue;
            ItemStack result = upgrade.getResultItem(registries);
            if (result == null || result.isEmpty()) continue;
            String resultId = BuiltInRegistries.ITEM.getKey(result.getItem()).toString();
            int count = result.getCount();
            table.add(new RecipesByResult.Entry(resultId, () -> smithingSlots(upgrade, registries)
                    .map(slots -> new WorkstationRecipe(holder.id().toString(), WorkstationRecipe.Kind.SMITHING,
                            WantedItem.ofItem(resultId), count, ingredients(slots)))));
        }
    }

    // 锻造升级配方的三格：按模板、要升级的物品、升级材料的先后，从序列化出来的定义里逐格解回原料；有一格解不回来就整条不要。
    private static Optional<List<Ingredient>> smithingSlots(SmithingTransformRecipe recipe, HolderLookup.Provider registries) {
        JsonObject definition = RecipeDefinitions.of(recipe, registries);
        if (definition == null) return Optional.empty();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        List<Ingredient> slots = new ArrayList<>();
        for (String field : SMITHING_SLOTS) {
            JsonElement written = definition.get(field);
            if (written == null) return Optional.empty();
            Optional<Ingredient> slot = Ingredient.CODEC.parse(ops, written).result();
            if (slot.isEmpty() || slot.get().isEmpty()) return Optional.empty();
            slots.add(slot.get());
        }
        return Optional.of(List.copyOf(slots));
    }

    // 一条配方的原料清单：每格一份，同一种写法合并计数。一格收好几样又对不上标签时（给床换颜色要的
    // "别的颜色的任一张床"），连同收的全部物品一起记下，备料时身上有哪样用哪样、缺了挑最省的那样，不只认第一样。
    private List<WorkstationRecipe.IngredientStack> ingredients(List<Ingredient> ingredients) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        Map<String, List<String>> choices = new LinkedHashMap<>();
        Map<String, String> returned = new LinkedHashMap<>();
        for (Ingredient ingredient : ingredients) {
            specifierOf(ingredient).ifPresent(specifier -> {
                List<String> accepted = specifier.startsWith("#") ? List.of() : itemIds(ingredient.getItems());
                // 同一种写法、收的东西也一样才算同一样原料，合并计数。
                String key = accepted.size() > 1 ? String.join("|", accepted) : specifier;
                merged.merge(key, 1, Integer::sum);
                choices.putIfAbsent(key, accepted.size() > 1 ? accepted : List.of());
                String back = returnedBy(ingredient);
                if (returned.containsKey(key) && !Objects.equals(returned.get(key), back)) {
                    returned.put(key, null);
                } else {
                    returned.putIfAbsent(key, back);
                }
            });
        }
        List<WorkstationRecipe.IngredientStack> stacks = new ArrayList<>();
        for (var entry : merged.entrySet()) {
            String key = entry.getKey();
            List<String> accepted = choices.get(key);
            String specifier = accepted.isEmpty() ? key : accepted.getFirst();
            stacks.add(new WorkstationRecipe.IngredientStack(
                    specifier.startsWith("#")
                            ? WantedItem.ofTag(specifier.substring(1))
                            : WantedItem.ofItem(specifier),
                    entry.getValue(), accepted, returned.get(key)));
        }
        return List.copyOf(stacks);
    }

    // 这一格原料做一次返还的容器：这一格收的物品都返还同一种才算，没写或得不一致时为 null。
    static String returnedBy(Ingredient ingredient) {
        boolean seen = false;
        String outcome = null;
        for (ItemStack stack : ingredient.getItems()) {
            Item remaining = stack.getItem().getCraftingRemainingItem();
            String id = remaining == null ? null : BuiltInRegistries.ITEM.getKey(remaining).toString();
            if (!seen) {
                outcome = id;
                seen = true;
            } else if (!Objects.equals(outcome, id)) {
                return null;
            }
        }
        return outcome;
    }

    // 一格收的全部物品 ID，按配方给的先后，去重。
    private static List<String> itemIds(ItemStack[] items) {
        List<String> ids = new ArrayList<>();
        for (ItemStack stack : items) {
            String id = itemId(stack);
            if (!ids.contains(id)) ids.add(id);
        }
        return List.copyOf(ids);
    }

    // 一格原料想要什么：配方的原料多半是"这一类都行"。能对上一张装的物品与这一格完全相同的物品标签
    // 就写成标签；对不上才落成第一种具体物品，这一格照样计数，不能因为没有标签就少算一份原料。
    // 一格什么都不要的不算原料。
    private static Optional<String> specifierOf(Ingredient ingredient) {
        ItemStack[] items = ingredient.getItems();
        if (items.length == 0) {
            return Optional.empty();
        }
        if (items.length == 1) {
            return Optional.of(itemId(items[0]));
        }
        return Optional.of(exactTag(items).map(tag -> "#" + tag.location()).orElse(itemId(items[0])));
    }

    // 找装的物品与这一格接受的完全相同的标签：只认相同，不认更大的——更大的标签里有配方不收的东西，
    // 照它备料会去弄一样放不进合成格的物品。
    private static Optional<TagKey<Item>> exactTag(ItemStack[] items) {
        var wanted = new HashSet<String>();
        for (ItemStack stack : items) {
            wanted.add(itemId(stack));
        }
        for (var tag : BuiltInRegistries.ITEM.getTagNames().toList()) {
            var contents = BuiltInRegistries.ITEM.getTag(tag).orElse(null);
            if (contents == null || contents.size() != wanted.size()) continue;
            boolean same = contents.stream()
                    .allMatch(holder -> wanted.contains(BuiltInRegistries.ITEM.getKey(holder.value()).toString()));
            if (same) {
                return Optional.of(tag);
            }
        }
        return Optional.empty();
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
