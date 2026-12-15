// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.game.interaction.ToolSelect;
import org.maiwithu.maicraft.game.player.EverydayFood;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.ScanQuietness;
import org.maiwithu.maicraft.game.world.ScanTargets;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.behavior.acquire.field.VanillaCropProducts;
import org.maiwithu.maicraft.behavior.acquire.field.ScansMatureCrops;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.field.CropSpot;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.navigation.util.ClientSurfaceHeight;

/**
 * 按产出扫方块的读取接口：要一件东西时，把"挖掉会掉它"或"熟了能收它"的方块登记进
 * 方块扫描服务，再从索引里把这一片的角色附近的候选格找出来。
 *
 * <p>方块与产出对不上号的部分如实说没有：客户端读不到掉落表，会掉什么按原版常识对照
 * （见 VanillaBlockDrops、VanillaCropProducts），对照没有的物品报"附近没有"，
 * 不冒充找遍了。概率掉落（砾石出燧石、草出种子、树叶出树苗）也报，每格带上挖一块掉它的机会：
 * 按挖的时候会拿的那件工具（不拿剪刀和精准采集，时运高的优先）读时运算。LLM 给了掉落线索时，线索点名的方块（含方块标签下的）也当作会掉想要的东西去找，
 * 是作物的熟了才收。扫描分刻推进，没扫完时返回已找到的部分，"没扫完"不冒充"没有"。
 *
 * <p>采掘候选不透视：只算从角色眼睛看得见的那几格（读方块看得见结论表，与观察、find 同一条事实），
 * 埋在石头里的不算，要先下矿洞、挖开或走近。索引只是帮忙快点找到，不是"世界里哪里有矿"的答案。
 */
public final class ClientYieldScans implements ScansMinables, ScansMatureCrops {

    // 与附近搜索同一套预算：一刻扫不完就分刻扫；候选给够数量，距离与许可由来源再筛。
    private static final int WANT = 64;
    // 采掘只认看得见的：最近的几十格里可能全是埋在石头里的，露在洞壁上的排得更远，候选要多取一些再筛。
    private static final int MINABLE_WANT = 512;
    private static final int MAX_CHUNK_RADIUS = 6;
    private static final int BUILD_BUDGET = 4096;

    private final BlockScanService scans;
    private final Supplier<PlayerContext> context;
    /** 这个世界的世界生成铺的地形方块：只挖地图上自然长的，这些也算。 */
    private final GeneratedTerrain generated;
    /** 方块看得见结论表：候选格的视线闸读它，第一次问一格当刻现算，感知每刻驱动它。 */
    private final BlockVisibilityTable blockSight;
    /** 每次要找的方块都不一样（要煤找煤矿、要土豆找土豆地）：每次查询前按维度补登记。 */
    private final ScanTargets registered;
    /** 附近索引的视野账安静了没有：补账没停时空的结果只是"还没看清"，来源要回答"再问"。 */
    private final ScanQuietness quietness = new ScanQuietness();
    /** 最近一次查索引有没有把附近扫完；没扫完时空结果不等于没有。 */
    private boolean lastScanComplete = true;

    public ClientYieldScans(BlockScanService scans, Supplier<PlayerContext> context, GeneratedTerrain generated,
            BlockVisibilityTable blockSight) {
        this.scans = Objects.requireNonNull(scans, "scans");
        this.context = Objects.requireNonNull(context, "context");
        this.generated = Objects.requireNonNull(generated, "generated");
        this.blockSight = Objects.requireNonNull(blockSight, "blockSight");
        this.registered = new ScanTargets(scans);
    }

    @Override
    public List<MinableSpot> minable(WantedItem wanted, DropsFrom dropsFrom, WorldPosition center, int radiusBlocks) {
        if (notInWorld()) {
            return List.of();
        }
        List<String> productIds = expand(wanted);
        Set<Block> targets = new LinkedHashSet<>();
        for (String productId : productIds) {
            for (String blockTypeId : VanillaBlockDrops.blocksDropping(productId)) {
                blockOf(blockTypeId).ifPresent(targets::add);
            }
            // 有机会掉它的方块也去找：要燧石找砾石，要种子找草，要树苗找树叶。
            for (VanillaBlockDrops.ChanceDrop chance : VanillaBlockDrops.chanceSources(productId)) {
                blockOf(chance.blockType()).ifPresent(targets::add);
            }
        }
        // 掉落线索点名的方块（模组矿这类，原版对照里没有）一并登记去找。
        Set<Block> told = toldBlocks(dropsFrom);
        targets.addAll(told);
        List<BlockPos> hits = scan(targets, center, radiusBlocks, MINABLE_WANT, true);
        List<MinableSpot> spots = new ArrayList<>();
        PlayerContext current = context();
        // 同一根树干在一次扫描里只看一次树冠：键是树干顶。
        Map<BlockPos, Boolean> trunksChecked = new HashMap<>();
        // 同一种方块挖的时候拿的是同一件工具：时运一次扫描里每种方块只读一次。
        Map<Block, Integer> fortunes = new HashMap<>();
        for (BlockPos hit : hits) {
            // 埋在石头里、六面都被实心方块挡着的已在索引侧筛掉；露出来的再读方块看得见结论表
            // 从眼睛核对一遍；看不见的不算候选，要先下矿洞、挖开或走近。
            if (!blockSight.visible(current.player(), hit)) {
                continue;
            }
            // 只挖地图上自然长出来的：天然地形、矿石、长在树上的原木。机器零件、机壳、房子、平台、刷石机的圆石
            // 这些搭出来的不管谁搭的都不拆，缺料先从 AE、箱子拿。砍树只砍长着的树，木屋、栅栏柱、横梁的原木不算。
            // 客户端世界的 hasChunkAt 永远答“加载着”，没加载的格读出来是空气、地表落在世界最底层；按区块真加载没加载判。
            if (!NaturalBlocks.grown(current.gameLevel().getBlockState(hit), hit, current.gameLevel(), current.gameLevel()::isLoaded,
                    trunksChecked, generated)) {
                continue;
            }
            // 箱子、熔炉、机器这类带方块实体的是摆着用的设施，不当矿挖：实机要箱子去建进料口，
            // 把机器的进料箱挖了，掉的箱子还没捡回来。
            if (current.gameLevel().getBlockState(hit).hasBlockEntity()) continue;
            String blockTypeId = blockTypeIdOf(current, hit);
            BlockState state = current.gameLevel().getBlockState(hit);
            boolean sideExposed = hasOpenSide(current.gameLevel(), hit);
            int fortune = fortunes.computeIfAbsent(state.getBlock(), block -> fortuneFor(current, state));
            // 线索点名的方块按 LLM 说的算会掉要的东西：挖了掉的是什么，挖完以进包的为准；
            // 对照里知道它是概率掉落的（点名砾石要燧石）按对照的机会，不知道的说不准、按每块一件估。
            if (told.contains(state.getBlock())) {
                spots.add(new MinableSpot(hit, blockTypeId, wanted.specifier(),
                        toldOdds(blockTypeId, productIds, fortune), sideExposed));
                continue;
            }
            String dropped = VanillaBlockDrops.droppedBy(blockTypeId);
            // 同名通例带出的方块未必真的掉想要的东西：掉落对不上这次要的就不报。
            if (productIds.contains(dropped)) {
                spots.add(new MinableSpot(hit, blockTypeId, dropped, sideExposed));
                continue;
            }
            // 概率掉落：挖一块不一定出，带上这一块的机会，取物按期望放大挖的块数。
            chanceFor(blockTypeId, productIds).ifPresent(chance ->
                    spots.add(new MinableSpot(hit, blockTypeId, chance.itemId(), chance.odds(fortune), sideExposed)));
        }
        return spots;
    }

    // 四个水平邻格里至少有一格在已加载区块中开放且不含流体，说明这是山坡侧面、小土包、坑壁或洞壁上的露头方块。
    private static boolean hasOpenSide(Level level, BlockPos hit) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = hit.relative(side);
            if (!level.isLoaded(neighbor)) continue;
            BlockState around = level.getBlockState(neighbor);
            if (around.getFluidState().isEmpty() && around.getCollisionShape(level, neighbor).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // 线索点名的方块掉要的东西的机会：对照里是必掉的按必掉，是概率掉落的按它的机会，都没有就说不准。
    private static DropOdds toldOdds(String blockTypeId, List<String> productIds, int fortune) {
        if (productIds.contains(VanillaBlockDrops.droppedBy(blockTypeId))) return DropOdds.CERTAIN;
        return chanceFor(blockTypeId, productIds).map(chance -> chance.odds(fortune)).orElse(DropOdds.GUESSED);
    }

    // 这种方块有机会掉这次要的哪一样（树叶要树苗：橡木树叶对上橡木树苗）；对不上为空。
    private static Optional<VanillaBlockDrops.ChanceDrop> chanceFor(String blockTypeId, List<String> productIds) {
        return VanillaBlockDrops.chanceDropsOf(blockTypeId).stream()
                .filter(chance -> productIds.contains(chance.itemId())).findFirst();
    }

    // 挖这种方块时手上会拿的那件工具的时运：和挖的时候同一套挑法（不拿剪刀和精准采集，时运高的优先）。
    private static int fortuneFor(PlayerContext current, BlockState state) {
        return ToolSelect.fortuneLevel(ToolSelect.toolForChanceDrops(current.player(), state));
    }

    @Override
    public boolean anyBlockDrops(WantedItem wanted, DropsFrom dropsFrom) {
        // 线索点名了本实例注册了的方块：有方块掉它，去看看附近有没有。
        if (!toldBlocks(dropsFrom).isEmpty()) return true;
        for (String productId : expand(wanted)) {
            for (String blockTypeId : VanillaBlockDrops.blocksDropping(productId)) {
                if (blockOf(blockTypeId).isPresent()) {
                    return true;
                }
            }
            // 概率掉落也算有方块掉它：燧石问砾石、种子问草，不再说成"它是做出来的"。
            for (VanillaBlockDrops.ChanceDrop chance : VanillaBlockDrops.chanceSources(productId)) {
                if (blockOf(chance.blockType()).isPresent()) return true;
            }
        }
        return false;
    }

    @Override
    public boolean scanComplete() {
        // 索引报扫完、或连续多刻没有新方块入账，都算这一片看稳了：刚清空或刚登记新目标时
        // 查询很快能"走完"已建的部分，但补账还没停，这时空的答案是"还没看清"，不是"没有"。
        // 安静按游戏刻算：问价的等扫描窗只有五秒、隔一两百毫秒才轮询一次，刻到了就算停了，
        // 不要求轮询者把二十次间隔全喂满——扫描早停了就该落报价。
        if (lastScanComplete) return true;
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) return false;
        return quietness.quiet(current.gameLevel().getGameTime());
    }

    @Override
    public boolean buriedUnderfoot(WantedItem wanted) {
        return expand(wanted).stream().anyMatch(VanillaBlockDrops::buriedUnderfoot);
    }

    @Override
    public boolean dropsWanted(WantedItem wanted, DropsFrom dropsFrom, String blockTypeId) {
        // 往下挖楼梯、长程挖矿的通道正好穿过线索点名的方块，也算挖到了要的东西。
        if (blockOf(blockTypeId).filter(toldBlocks(dropsFrom)::contains).isPresent()) return true;
        return expand(wanted).contains(VanillaBlockDrops.droppedBy(blockTypeId));
    }

    @Override
    public Optional<String> minableAt(WantedItem wanted, DropsFrom dropsFrom, BlockPos pos) {
        if (notInWorld()) return Optional.empty();
        PlayerContext current = context();
        // 客户端世界的 hasChunkAt 永远答“加载着”，没加载的格读出来是空气；按区块真加载没加载判。
        if (!current.gameLevel().isLoaded(pos)) return Optional.empty();
        BlockState state = current.gameLevel().getBlockState(pos);
        // 和找候选同一套：只挖地图上自然长的、不拆设施；挖了掉的正是要的东西才算。
        if (state.isAir() || state.hasBlockEntity()) return Optional.empty();
        if (!NaturalBlocks.grown(state, pos, current.gameLevel(), current.gameLevel()::isLoaded, new HashMap<>(), generated)) {
            return Optional.empty();
        }
        String blockTypeId = blockTypeIdOf(current, pos);
        // 连锁挖逐格核：线索点名的方块、原版对照里掉要的东西的方块、有机会掉它的方块都算。
        List<String> productIds = expand(wanted);
        boolean yields = toldBlocks(dropsFrom).contains(state.getBlock())
                || productIds.contains(VanillaBlockDrops.droppedBy(blockTypeId))
                || chanceFor(blockTypeId, productIds).isPresent();
        return yields ? Optional.of(blockTypeId) : Optional.empty();
    }

    @Override
    public OptionalInt surfaceY(WorldPosition feet) {
        if (notInWorld()) return OptionalInt.empty();
        Level level = context().gameLevel();
        // 头顶是基岩顶的维度（下界）没有露天的地表；不在这个维度的位置读不到。
        if (level.dimensionType().hasCeiling()) return OptionalInt.empty();
        if (feet.dimension() != null && !feet.dimension().equals(level.dimension().location().toString())) {
            return OptionalInt.empty();
        }
        BlockPos at = new BlockPos(feet.x(), feet.y(), feet.z());
        // 客户端世界的 hasChunkAt 永远答“加载着”，没加载的列读出来地表在世界最底层；按区块真加载没加载判。
        if (!level.isLoaded(at)) return OptionalInt.empty();
        return OptionalInt.of(ClientSurfaceHeight.motionBlockingNoLeaves(level, at.getX(), at.getZ()));
    }

    @Override
    public Optional<String> depositOre(WantedItem wanted) {
        for (String productId : expand(wanted)) {
            for (String blockTypeId : VanillaBlockDrops.blocksDropping(productId)) {
                if (OreHeights.of(blockTypeId).isPresent()) return Optional.of(blockTypeId);
            }
        }
        return Optional.empty();
    }

    @Override
    public List<PlaceAndDig> placeAndDig(WantedItem wanted) {
        if (notInWorld()) return List.of();
        PlayerContext current = context();
        List<PlaceAndDig> found = new ArrayList<>();
        for (String productId : expand(wanted)) {
            for (VanillaBlockDrops.ChanceDrop chance : VanillaBlockDrops.chanceSources(productId)) {
                // 只有没出时掉方块自己的（砾石）放下再挖还能接着碰运气；树叶、草挖了不掉自己，放不回去。
                if (!chance.elseDropsItself()) continue;
                blockOf(chance.blockType()).ifPresent(block -> found.add(new PlaceAndDig(chance.blockType(),
                        chance.itemId(), chance.odds(fortuneFor(current, block.defaultBlockState())))));
            }
        }
        return found;
    }

    @Override
    public List<CropSpot> mature(WantedItem wanted, DropsFrom dropsFrom, WorldPosition center, int radiusBlocks) {
        if (notInWorld()) {
            return List.of();
        }
        Set<Block> targets = new LinkedHashSet<>();
        for (String productId : expand(wanted)) {
            for (String blockTypeId : VanillaCropProducts.cropsProducing(productId)) {
                blockOf(blockTypeId).ifPresent(targets::add);
            }
        }
        // 线索点名的方块里是作物的（模组作物这类）也去找，熟了才收；不是作物的归采掘。
        for (Block told : toldBlocks(dropsFrom)) {
            if (told instanceof CropBlock) targets.add(told);
        }
        List<BlockPos> hits = scan(targets, center, radiusBlocks, WANT, false);
        List<CropSpot> spots = new ArrayList<>();
        for (BlockPos hit : hits) {
            BlockState state = context().gameLevel().getBlockState(hit);
            // 只有熟了的才算收成：没熟的被踩掉就白长了，等它长熟再来。
            if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
                spots.add(new CropSpot(hit, blockTypeIdOf(context(), hit)));
            }
        }
        return spots;
    }

    // 登记目标并查索引：只留半径内的命中，由近及远；目标认不出或角色不在世界里时给空。
    // exposedOnly 时埋着六面不露的候选不进配额：它们更多也更近，不先筛会把露出来的挤出窗口。
    private List<BlockPos> scan(Set<Block> targets, WorldPosition center, int radiusBlocks, int want,
            boolean exposedOnly) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        if (level == null || targets.isEmpty()) {
            return List.of();
        }
        registered.ensure(level, targets);
        // 视野账还在补新方块（刚清空、刚登记新目标、刚走到的冷索引）时，这一刻的空结果说不准有没有：
        // 记下入账进度，安静之前来源对"附近有没有"只回答"再问"。
        quietness.observe(scans.sectionsBuilt(level), level.getGameTime());
        BlockPos at = new BlockPos(center.x(), center.y(), center.z());
        var result = exposedOnly
                ? scans.query(level, at, targets, want,
                        Math.max(1, Math.min(MAX_CHUNK_RADIUS, radiusBlocks / 16 + 1)), BUILD_BUDGET,
                        Set.of(), false, true)
                : scans.query(level, at, targets, want,
                        Math.max(1, Math.min(MAX_CHUNK_RADIUS, radiusBlocks / 16 + 1)), BUILD_BUDGET);
        // 没扫完时只拿到一部分：来源据此回答"再问"，不把没扫完当成没有。
        lastScanComplete = result.complete();
        List<BlockPos> hits = new ArrayList<>(result.hits());
        // 索引给的是这一片的命中：超出这次愿意找的半径的不算数。
        hits.removeIf(hit -> Math.sqrt(hit.distSqr(at)) > radiusBlocks);
        hits.sort(Comparator.comparingDouble(hit -> hit.distSqr(at)));
        return hits;
    }

    // 要的东西展开成具体的物品 ID：标签按注册表里挂这个标签的物品展开，写法不合法给空。
    private static List<String> expand(WantedItem wanted) {
        if (!wanted.isTag()) {
            return List.of(wanted.itemId());
        }
        // 能吃的口粮按食物组件认，不在注册表的标签里：直接给全部口粮，反查哪些作物、方块掉它们。
        if (EverydayFood.TAG.equals(wanted.tagId())) {
            return EverydayFood.all();
        }
        ResourceLocation tagId = ResourceLocation.tryParse(wanted.tagId().toLowerCase(Locale.ROOT));
        if (tagId == null) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (var holder : BuiltInRegistries.ITEM.getTagOrEmpty(TagKey.create(Registries.ITEM, tagId))) {
            ids.add(BuiltInRegistries.ITEM.getKey(holder.value()).toString());
        }
        return List.copyOf(ids);
    }

    private PlayerContext context() {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            throw new IllegalStateException("不在世界里却来读方块产出");
        }
        return current;
    }

    // 角色不在世界或世界还没就绪时，扫描答"没有"，不把没读到的世界当成空场。
    private boolean notInWorld() {
        PlayerContext current = context.get();
        return current == null || current.gameLevel() == null;
    }

    private static String blockTypeIdOf(PlayerContext current, BlockPos at) {
        return BuiltInRegistries.BLOCK.getKey(current.gameLevel().getBlockState(at).getBlock()).toString();
    }

    // 掉落线索点名的方块：写的方块 ID 与方块标签下的全部方块，本实例没注册的认不出就不算。
    private static Set<Block> toldBlocks(DropsFrom dropsFrom) {
        Set<Block> blocks = new LinkedHashSet<>();
        for (String blockTypeId : dropsFrom.blocks()) {
            blockOf(blockTypeId).ifPresent(blocks::add);
        }
        for (String tag : dropsFrom.blockTags()) {
            ResourceLocation tagId = ResourceLocation.tryParse(tag.toLowerCase(Locale.ROOT));
            if (tagId == null) continue;
            for (var holder : BuiltInRegistries.BLOCK.getTagOrEmpty(TagKey.create(Registries.BLOCK, tagId))) {
                blocks.add(holder.value());
            }
        }
        return blocks;
    }

    private static Optional<Block> blockOf(String blockTypeId) {
        ResourceLocation id = ResourceLocation.tryParse(blockTypeId.toLowerCase(Locale.ROOT));
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return Optional.empty();
        }
        return Optional.of(BuiltInRegistries.BLOCK.get(id));
    }
}
