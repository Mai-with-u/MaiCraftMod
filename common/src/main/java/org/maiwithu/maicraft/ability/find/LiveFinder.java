// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.find;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.acquire.mining.NaturalTrees;
import org.maiwithu.maicraft.behavior.explore.StructureClues;
import org.maiwithu.maicraft.behavior.perception.EntitySight;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.ScanQuietness;
import org.maiwithu.maicraft.game.world.ScanTargets;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 附近寻找的生产读取实现：方块走扫描服务的分刻索引，实体读感知的实体观察（与 observe 同一份），
 * 结构查世界记忆里记过的产地线索。只读，不动身体、不改方块。
 *
 * <p>命中先复核实际方块状态（索引可能过时），再过视线闸——墙后的、埋着的不算找到；
 * 刚放下的方块经"最近方块变化"通道补查，不能刚放下就找不到。实体的类型、可见与特征
 * 全部来自感知读取接口的同一份实体观察：找东西说"没有看得见的"与 observe 列得出同一只，
 * 是同一条事实一个实现，两边永远不会各说各话。有名字、被驯服、拴着绳、圈养着的实体
 * 照常报告，但带保护事实，不冒充"无主的找到了"。
 */
final class LiveFinder implements FindsAround {

    // 与感知读取接口同一套预算：一刻扫不完就分刻扫；半径换算成区块圈数封顶。
    private static final int MAX_CHUNK_RADIUS = 8;
    private static final int BUILD_BUDGET = 4096;
    /**
     * 找方块时每轮至少复核几处候选：只复核要找的那几个时，最近的全是水下、洞里看不见的格子，
     * 一刻只排除一两处，几百刻也排不到看得见的那一处。
     */
    private static final int SIGHT_CHECKS_PER_ROUND = 16;
    /** 看结构地表特征时一次要几处证据：凑一个村庄的组合够用。 */
    private static final int CLUE_WANT = 64;
    /**
     * 要塞的线索在多远以内都算（格）：要塞之间隔着上千格，记得的那条就是最近的那一个；
     * 扔眼找到后走远了再找，不该为一条已经记下的线索再扔眼。
     */
    private static final int STRONGHOLD_LEAD_REACH = 1024;

    private final BlockScanService scans;
    private final Supplier<PlayerContext> context;
    private final EntitySight entities;
    private final ReadsCreatureSituation creatures;
    private final WorldMemory memory;
    /** 方块看得见结论表：命中格的视线闸读它，第一次问一格当刻现算，感知每刻驱动它。 */
    private final BlockVisibilityTable blockSight;
    /** 这次要找的方块按维度补登记进扫描索引：没登记的方块索引里查不到。 */
    private final ScanTargets registered;
    /** 附近索引的视野账安静了没有：补账没停时"没扫到"只是"还没看清"，安静判断喂给任务收束。 */
    private final ScanQuietness quietness = new ScanQuietness();
    /** 被视线闸挡下的候选账本：配额满不冒充扫完，看不见的位置排除后继续外推。 */
    private final BlockedCandidates blocked = new BlockedCandidates();
    /** 近处或已记住区域内被墙体挡住的非自然矿石方块线索账本：跨轮次累积，无可见命中时交代线索。 */
    private final HiddenBlockLeads hiddenBlocks = new HiddenBlockLeads();
    /** 上一轮所在维度：扫描中换世界，这轮作废，不冒充结论。 */
    private String lastDimension;

    LiveFinder(BlockScanService scans, Supplier<PlayerContext> context, EntitySight entities,
            ReadsCreatureSituation creatures, WorldMemory memory, BlockVisibilityTable blockSight) {
        this.scans = Objects.requireNonNull(scans, "scans");
        this.context = Objects.requireNonNull(context, "context");
        this.entities = Objects.requireNonNull(entities, "entities");
        this.creatures = Objects.requireNonNull(creatures, "creatures");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.blockSight = Objects.requireNonNull(blockSight, "blockSight");
        this.registered = new ScanTargets(scans);
    }

    @Override
    public Round scan(FindInput input) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        Player player = current == null ? null : current.player();
        if (level == null || player == null) {
            // 不在世界里：任务按"换世界"作废收场，这一轮没有任何结论。
            return new Round(List.of(), false, true);
        }
        String dimension = level.dimension().location().toString();
        boolean changed = lastDimension != null && !lastDimension.equals(dimension);
        lastDimension = dimension;
        if (changed) {
            // 换了世界旧账本全部作废：那边看不见的位置在这边没有意义。
            blocked.followQuery(null, List.of(), -1, -1);
            hiddenBlocks.followQuery(null, List.of(), -1, -1);
            return new Round(List.of(), false, true);
        }
        BlockPos center = player.blockPosition();
        return switch (input.kind()) {
            case BLOCK -> scanBlocks(input, level, player, center, dimension);
            case ENTITY -> scanEntities(input, center);
            case STRUCTURE -> structureLeads(input, center, dimension);
        };
    }

    /**
     * 找方块：索引分刻给命中，复核实际状态、过视线闸，最近变化通道补查刚放下的。
     * 索引侧先做六面暴露的粗筛再攒配额，埋着的候选不挤占名额；视线闸挡下的位置记进账本、
     * 下一轮作为排除名单喂回索引继续往外扫——配额被看不见的候选占满时，"没找到"不冒充"扫完"。
     */
    private Round scanBlocks(FindInput input, Level level, Player player, BlockPos center, String dimension) {
        Set<Block> targets = LiveWorldTypes.blocksOf(input.selectors());
        if (targets.isEmpty()) {
            // 决定阶段已校验过 ID；到不了这里，真到了也按"这一片扫完了没有"如实交代。
            return new Round(List.of(), true, false);
        }
        registered.ensure(level, targets);
        // 视野账还在补新方块（刚清空、刚登记新目标、刚走到的冷索引）时，这一刻的空结果说不准有没有：
        // 记下入账进度，等它安静了任务才把"没扫到"收成"没有"。
        quietness.observe(scans.sectionsBuilt(level), level.getGameTime());
        // 账本跟着查询走：位置、目标、数量、半径任一变了就清账重来。
        blocked.followQuery(center, input.selectors(), input.count(), input.radius());
        hiddenBlocks.followQuery(center, input.selectors(), input.count(), input.radius());
        // 由近到远一轮复核一批：看不见的整批排除，下一轮接着往外看。
        var result = scans.query(level, center, targets, Math.max(input.count(), SIGHT_CHECKS_PER_ROUND),
                Math.max(1, Math.min(MAX_CHUNK_RADIUS, input.radius() / 16 + 1)), BUILD_BUDGET,
                blocked.excluded(), false, true);
        List<Hit> hits = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // 同一棵树的原木只数一次树冠：键是树干顶。
        Map<BlockPos, Boolean> trunks = new HashMap<>();
        List<BlockPos> rejected = new ArrayList<>();
        for (BlockPos pos : result.hits()) {
            if (!confirmBlock(level, player, pos, targets, center, input.radius(), dimension, hits, seen, trunks)) {
                // 过不了视线闸或不在半径里的候选记下：下一轮从配额竞争里排除，让后面的候选有机会入围。
                rejected.add(pos);
            }
        }
        // 刚放下的方块可能还没进扫描游标：最近同步的变化优先补查一遍，不能刚放下就找不到。
        // 最近变化不在索引窗口里，失败不进账本——它下一刻自然会进索引，不该被旧名单提前排除。
        for (BlockPos pos : scans.recentWrites(level)) {
            confirmBlock(level, player, pos, targets, center, input.radius(), dimension, hits, seen, trunks);
        }
        boolean complete = blocked.settle(result.complete(), hits.size(), input.count(), rejected);
        return new Round(List.copyOf(hits), complete, false, hiddenBlocks.lead(center),
                quietness.quiet(level.getGameTime()), blocked.lastRuledOut());
    }

    /** 复核一格是不是真目标（索引可能过时）、在不在半径里、看不看得见，都过才收；仅被视线挡住时按防透视规则记线索。 */
    private boolean confirmBlock(Level level, Player player, BlockPos pos, Set<Block> targets,
            BlockPos center, int radius, String dimension, List<Hit> hits, Set<String> seen, Map<BlockPos, Boolean> trunks) {
        double dx = pos.getX() - center.getX();
        double dy = pos.getY() - center.getY();
        double dz = pos.getZ() - center.getZ();
        if (dx * dx + dy * dy + dz * dz > (double) radius * radius) {
            return false;
        }
        BlockState blockState = level.getBlockState(pos);
        Block state = blockState.getBlock();
        if (!targets.contains(state)) {
            return false;
        }
        // 视线被挡住的不是找到：等角色走近、看得见了再报；近处或已知建筑区内的非矿石功能块记下遮挡线索。
        if (!blockSight.visible(player, pos)) {
            hiddenBlocks.recordIfEligible(pos, blockState, center, dimension, memory);
            return false;
        }
        hiddenBlocks.markVisible(pos);
        if (seen.add(pos.getX() + "," + pos.getY() + "," + pos.getZ())) {
            String typeId = BuiltInRegistries.BLOCK.getKey(state).toString();
            hits.add(new Hit(FindInput.FindKind.BLOCK, typeId, WorldPosition.here(pos.getX(), pos.getY(), pos.getZ()),
                    -1, false, null, treeTrait(level, pos, trunks)));
        }
        return true;
    }

    // 原木写明长没长在树上：村里木屋的屋顶、地板，玩家搭的木屋、栅栏柱和树上的原木是同一种方块，
    // 不写出来就会当树砍（实机找原木时找到村庄木屋的原木屋顶，挖了三根）。
    private static Map<String, String> treeTrait(Level level, BlockPos pos, Map<BlockPos, Boolean> trunks) {
        if (!NaturalTrees.isLog(level.getBlockState(pos))) return Map.of();
        return Map.of("tree", NaturalTrees.partOfNaturalTree(pos, level, level::isLoaded, trunks)
                ? "长在树上" : "不是树上长的（房子、木屋、栅栏柱这类搭出来的原木）");
    }

    /** 地上掉落物的实体类型。 */
    static final String DROPPED_ITEM = "minecraft:item";

    /** 找实体：读感知的实体观察（与 observe 同一份），按类型与半径筛，多部件折叠已在读取接口做过。 */
    private Round scanEntities(FindInput input, BlockPos center) {
        Set<String> wanted = new HashSet<>();
        for (String selector : input.selectors()) {
            // 参数阶段校验过 ID：这里换成注册表的规范写法，与观察里的类型 ID 对得上。
            LiveWorldTypes.entityTypeOf(selector)
                    .map(type -> EntityType.getKey(type).toString())
                    .ifPresent(wanted::add);
        }
        return entityRound(entities.nearby(), wanted, center, input.radius(),
                uuid -> uuid == null ? Optional.empty() : creatures.situationOf(UUID.fromString(uuid)));
    }

    /**
     * 把一轮实体观察筛成寻找的收成：类型与半径对得上、看得见的算命中，看不见的记进被挡住的线索。
     * 纯计算，离线可测；观察从感知读取接口来，找东西说"没有看得见的"时它看到的清单与 observe 同一份。
     */
    static Round entityRound(List<EntitySight.Observation> nearby, Set<String> wanted, BlockPos center,
            int radius, Function<String, Optional<ReadsCreatureSituation.CreatureSituation>> situations) {
        List<Hit> hits = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        double reach = (double) radius * radius;
        int hidden = 0;
        // 掉落物按物品数：一件掉落物可能是一堆 64 个，按实体数报会少报。
        int hiddenItems = 0;
        BlockPos nearestHidden = null;
        double nearestHiddenDistance = 0;
        for (EntitySight.Observation entity : nearby) {
            if (!wanted.contains(entity.type())) {
                continue;
            }
            BlockPos position = new BlockPos(entity.position().x(), entity.position().y(), entity.position().z());
            if (position.distSqr(center) > reach) {
                continue;
            }
            // 被墙挡住的实体不冒充看见：跑过去或看得见了再算；但记下有几只、最近一只在哪，
            // 找不够时交代出去（真人听得见山那边的羊叫，知道往哪边走），不让结论读成"附近没有"。
            if (!entity.visible()) {
                hidden++;
                hiddenItems += stackCount(entity);
                double distance = Math.sqrt(position.distSqr(center));
                if (nearestHidden == null || distance < nearestHiddenDistance) {
                    nearestHidden = position;
                    nearestHiddenDistance = distance;
                }
                continue;
            }
            if (!seen.add(entity.entityId())) {
                continue;
            }
            boolean creatureProtected = false;
            String reason = null;
            Optional<ReadsCreatureSituation.CreatureSituation> situation = situations.apply(entity.uuid());
            // 角色自己驯服的不报受保护：按类型找时照常算进来（伤它仍归许可管）。
            if (situation.isPresent() && situation.get().someoneElses()) {
                creatureProtected = true;
                reason = protectionWord(situation.get());
            }
            // 看得出的特征一并交出去：羊是什么毛色、是不是幼崽，LLM 才挑得出要打要剪的是哪一只。
            hits.add(new Hit(FindInput.FindKind.ENTITY, entity.type(), entity.position(),
                    entity.entityId(), creatureProtected, reason, entity.traits()));
        }
        // 观察一刻读得完：这轮就是全部，如实报扫完。
        // 找的是地上的掉落物时按物品数报"件"，并说走过去试着捡：走近原版会自己捡，但捡不捡得到要看现场。
        boolean drops = wanted.equals(Set.of(DROPPED_ITEM));
        if (hidden == 0) return new Round(List.copyOf(hits), true, false, null);
        String counted = drops ? hiddenItems + " 件" : hidden + " 只";
        String where = (drops ? "最近的在 (" : "最近一只在 (") + nearestHidden.getX() + ", " + nearestHidden.getY() + ", "
                + nearestHidden.getZ() + ")，约 " + Math.round(nearestHiddenDistance) + " 格，";
        String hiddenLead = "范围内另有 " + counted + "被挡住、看不见，" + where + (drops ? "走过去试着捡" : "走过去看得见了再找");
        return new Round(List.copyOf(hits), true, false, hiddenLead);
    }

    // 一件掉落物是几个：观察特征里的"数量"，读不出按 1 个。
    private static int stackCount(EntitySight.Observation entity) {
        String count = entity.traits() == null ? null : entity.traits().get("数量");
        if (count == null) return 1;
        try {
            return Math.max(1, Integer.parseInt(count));
        } catch (NumberFormatException unreadable) {
            return 1;
        }
    }

    // 有名字、被驯服、拴着绳、圈养着，占哪条就写哪条：照常报告，但能不能动归许可。
    private static String protectionWord(ReadsCreatureSituation.CreatureSituation situation) {
        List<String> reasons = new ArrayList<>();
        if (situation.named()) reasons.add("有名字");
        // 驯服的写清是谁的：自家人的也不是角色的。
        if (situation.tamed()) {
            reasons.add(situation.tamedBy() == ReadsCreatureSituation.TamedBy.TRUSTED ? "被自家人驯服" : "被别人驯服");
        }
        if (situation.leashed()) reasons.add("拴着绳");
        if (situation.inEnclosure()) reasons.add("圈养着");
        if (situation.inVehicle()) reasons.add("放在船或矿车里");
        return String.join("、", reasons);
    }

    /**
     * 找结构：查世界记忆里记过的产地线索；没记过就看看眼前这一片凑不凑得齐它的地表特征。
     * 线索只是"这附近大概有"，到场要亲眼确认。
     */
    private Round structureLeads(FindInput input, BlockPos center, String dimension) {
        WorldPosition here = new WorldPosition(center.getX(), center.getY(), center.getZ(), dimension);
        List<Hit> hits = new ArrayList<>();
        int reach = input.followsEyes() ? Math.max(input.radius(), STRONGHOLD_LEAD_REACH) : input.radius();
        for (MemoryRecord record : memory.recordsNear(here, reach)) {
            if (record.kind() != MemoryKind.SITE) {
                continue;
            }
            // 线索记的是关键词（例如记过"这一片有煤矿"）：与要找的结构 ID 或它的路径对得上才算线索。
            if (!mentions(record.contents(), input.selectors())) {
                continue;
            }
            for (String selector : input.selectors()) {
                hits.add(Hit.place(FindInput.FindKind.STRUCTURE, selector, record.position()));
            }
        }
        // 记忆里没有：像人一样看看眼前这一片。
        boolean complete = hits.isEmpty() ? liveClues(input, center, dimension, hits) : true;
        return new Round(List.copyOf(hits), complete, false);
    }

    // 没记过线索时看眼前这一片：已加载、半径内凑得齐这种结构的地表特征（村庄的土径与钟、床和工作方块），
    // 其中有看得见的，就报一条"这附近大概有"的线索并记进世界记忆。线索只认得出是哪一类（村庄不分变体）。
    // 实机 10-14 人就站在针叶林村庄边上，没有记过线索，找村庄一无所获。返回这一片扫完了没有。
    private boolean liveClues(FindInput input, BlockPos center, String dimension, List<Hit> hits) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        Player player = current == null ? null : current.player();
        if (level == null || player == null) return true;
        boolean complete = true;
        for (String selector : input.selectors()) {
            Optional<StructureClues.Resolved> resolved = StructureClues.resolve(selector);
            if (resolved.isEmpty()) continue;
            registered.ensure(level, resolved.get().unionBlocks());
            var result = scans.query(level, center, resolved.get().unionBlocks(), CLUE_WANT,
                    Math.max(1, Math.min(MAX_CHUNK_RADIUS, input.radius() / 16 + 1)), BUILD_BUDGET);
            complete &= result.complete();
            List<StructureClues.Evidence> evidence = new ArrayList<>();
            boolean seen = false;
            for (BlockPos hit : result.hits()) {
                evidence.add(new StructureClues.Evidence(hit, level.getBlockState(hit).getBlock()));
                seen = seen || blockSight.visible(player, hit);
            }
            if (!seen) continue;
            String structure = resolved.get().profile().structureId();
            StructureClues.anchorOf(resolved.get(), evidence).ifPresent(anchor -> {
                WorldPosition at = new WorldPosition(anchor.getX(), anchor.getY(), anchor.getZ(), dimension);
                memory.siteSeen(at, List.of(structure), Instant.now());
                hits.add(Hit.place(FindInput.FindKind.STRUCTURE, structure, at));
            });
        }
        return complete;
    }

    /** 线索关键词与要找的 ID 对得上吗：整 ID、ID 的路径，或关键词出现在路径里，都算提到过。 */
    private boolean mentions(List<String> keywords, List<String> selectors) {
        if (keywords == null) {
            return false;
        }
        for (String keyword : keywords) {
            String word = keyword.toLowerCase(Locale.ROOT);
            for (String selector : selectors) {
                String id = selector.toLowerCase(Locale.ROOT);
                String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
                if (word.equals(id) || word.equals(path) || path.contains(word) || word.contains(path)) {
                    return true;
                }
            }
        }
        return false;
    }
}
