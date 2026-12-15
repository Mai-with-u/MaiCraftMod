// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.find;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.explore.endereye.FollowsEnderEyes;
import org.maiwithu.maicraft.behavior.perception.EntitySight;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;

import org.maiwithu.maicraft.behavior.perception.RemembersSightings;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 寻找能力：在附近找某种方块、生物或结构，找到的每一样发一个观察编号。
 *
 * <p>薄皮：做决定时把参数整成一次寻找（block/blocks、entity、structure 三选一，
 * 写岔的 ID 一次报全），再把找什么、要几个、在多大范围里找交给寻找任务；
 * 扫描、视线闸、计数与结算都是任务与读取接口的事。里程碑一只扫已加载区：
 * 要搜更远由 LLM 组合出行与寻找；群系给不了，以"暂不支持"如实说明（群系发现归勘察）。
 * 要塞是例外：附近没有线索时扔末影之眼指路，一路走过去，那一趟在玩家行为层。
 */
public final class FindModule implements AbilityModule {

    /** radius 没给时的缺省：方块 48 格、实体 64 格（实体看得远些）。 */
    static final int DEFAULT_BLOCK_RADIUS = 48;
    static final int DEFAULT_ENTITY_RADIUS = 64;

    private final ReadsWorldTypes worldTypes;
    private final FindsAround finder;
    private final Scene scene;
    private final RemembersSightings memory;
    private final FollowsEnderEyes eyes;
    /** 扫描时的环顾：闲时看关着时给 null，站着扫。 */
    private final Supplier<Action> lookWhileScanning;

    /**
     * @param worldTypes 游戏类型目录：开局校验写岔的方块与实体 ID
     * @param finder     附近寻找的读取接口：每刻给一轮扫描的收成
     * @param scene      感知场景：命中从这里领观察编号，方位说法按角色朝向整理
     * @param memory     世界记忆：视线验证过的方块命中写进来，来源标"亲眼看到"
     * @param eyes       扔末影之眼找要塞的现场：附近没有要塞线索时扔眼指路
     */
    /** 生产用：读取接口在这里接上真实客户端，能力包内可见的实现类不出包。实体的类型、可见与特征读感知的同一份实体观察。 */
    public static FindModule live(Supplier<PlayerContext> context, BlockScanService scans,
            EntitySight entities, ReadsCreatureSituation creatures, WorldMemory memory, Scene scene,
            FollowsEnderEyes eyes, Supplier<Action> lookWhileScanning, BlockVisibilityTable blockSight) {
        return new FindModule(new LiveWorldTypes(),
                new LiveFinder(scans, context, entities, creatures, memory, blockSight),
                scene, memory, eyes, lookWhileScanning);
    }

    FindModule(ReadsWorldTypes worldTypes, FindsAround finder, Scene scene,
            RemembersSightings memory, FollowsEnderEyes eyes) {
        this(worldTypes, finder, scene, memory, eyes, () -> null);
    }

    FindModule(ReadsWorldTypes worldTypes, FindsAround finder, Scene scene,
            RemembersSightings memory, FollowsEnderEyes eyes, Supplier<Action> lookWhileScanning) {
        this.worldTypes = worldTypes;
        this.finder = finder;
        this.scene = scene;
        this.memory = memory;
        this.eyes = eyes;
        this.lookWhileScanning = lookWhileScanning;
    }

    private final AbilitySpec spec = new AbilitySpec(
            "maicraft:find",
            "在附近找某种方块、生物或结构，找到的每一样给一个观察编号，可以直接拿它下达别的指令",
            AbilityDoc.forAbility("find"),
            ParamSpecs.of(
                    ParamSpec.of("block", ParamType.BLOCK_OR_TAG)
                            .doc("找哪种方块（ID 或 # 标签）；与 blocks、entity、structure 三选一").build(),
                    ParamSpec.of("blocks", ParamType.BLOCK_LIST)
                            .doc("找哪几种方块（ID 或 # 标签）；与 block、entity、structure 三选一").build(),
                    ParamSpec.of("entity", ParamType.ENTITY_TYPE_LIST)
                            .doc("找哪种实体（类型 ID，可给几种）；与 block、blocks、structure 三选一").build(),
                    ParamSpec.of("structure", ParamType.TEXT)
                            .doc("找哪种结构（命名空间 ID）；按记过的产地线索找，没记过就看眼前这一片凑不凑得齐它的地表特征，"
                                    + "到附近还要亲眼确认；要塞附近没有线索时扔末影之眼指路、一路走过去；"
                                    + "与 block、blocks、entity 三选一").build(),
                    ParamSpec.of("count", ParamType.INTEGER)
                            .range(1, 32).defaultValue(1L)
                            .doc("最多找几个：找满即收工；这一片看完不够也算找完，结果里报找到几个").build(),
                    ParamSpec.of("radius", ParamType.INTEGER)
                            .range(4, 128)
                            .doc("扫描半径，单位格；方块默认 48，实体默认 64；只扫已加载区").build()),
            Set.of(),
            ExecutionMode.CONTROLS_PLAYER,
            Set.of(),
            List.of(),
            Listing.LISTED);

    @Override public AbilitySpec spec() { return spec; }

    @Override
    public StepDecision decide(StepContext step) {
        Goal goal = step.goal();
        // block 与 blocks 是同一种找法的两种写法：两个都给时说不清要找哪份，按参数错误报，不悄悄只用一份。
        if (goal.params().has("block") && goal.params().has("blocks")) {
            return new StepDecision.Finish(failInvalid("block 和 blocks 只给一个：一种用 block，几种用 blocks"));
        }
        List<String> blocks = goal.params().has("block") ? List.of(goal.params().text("block"))
                : goal.params().has("blocks") ? goal.params().list("blocks") : null;
        List<String> entities = goal.params().has("entity") ? goal.params().list("entity") : null;
        List<String> structures = goal.params().has("structure")
                ? List.of(goal.params().text("structure")) : null;
        int given = (blocks != null ? 1 : 0) + (entities != null ? 1 : 0) + (structures != null ? 1 : 0);
        if (given != 1) {
            return new StepDecision.Finish(failInvalid("block/blocks、entity、structure 要三选一，"
                    + "这次给了 " + given + " 种"));
        }
        // 写岔的 ID 一次报全：不是"附近还没扫完"，是这句话本来就找不到东西；每个都带上本实例里相近的名字。
        List<String> unknown = unknownOf(blocks, entities);
        if (!unknown.isEmpty()) {
            return new StepDecision.Finish(failInvalid(String.join("；", unknown)));
        }
        FindInput.FindKind kind = blocks != null ? FindInput.FindKind.BLOCK
                : entities != null ? FindInput.FindKind.ENTITY : FindInput.FindKind.STRUCTURE;
        List<String> selectors = blocks != null ? blocks : entities != null ? entities : structures;
        int count = (int) goal.params().integer("count");
        int radius = goal.params().has("radius") ? (int) goal.params().integer("radius")
                : kind == FindInput.FindKind.ENTITY ? DEFAULT_ENTITY_RADIUS : DEFAULT_BLOCK_RADIUS;
        return new StepDecision.Run(new FindInput(kind, selectors, count, radius, goal.permissions()));
    }

    /** 方块与实体 ID 在游戏里查一遍：不存在的逐个说成"…不存在；你是不是要 …"，一起报。 */
    private List<String> unknownOf(List<String> blocks, List<String> entities) {
        List<String> unknown = new ArrayList<>();
        if (blocks != null) {
            for (String selector : blocks) {
                if (!worldTypes.blockTypeExists(selector)) unknown.add(worldTypes.missing(IdKind.BLOCK, selector));
            }
        }
        if (entities != null) {
            for (String selector : entities) {
                if (!worldTypes.entityTypeExists(selector)) {
                    unknown.add(worldTypes.missing(IdKind.ENTITY_TYPE, selector));
                }
            }
        }
        return unknown;
    }

    private TaskResult failInvalid(String message) {
        return TaskResult.failed("寻找：参数说得不对",
                Problem.of(Problem.Kind.INVALID_PARAMETER, message,
                        "block/blocks 找方块，entity 找生物，structure 找结构，三选一"));
    }

    @Override
    public void registerTasks(TaskFactories factories) {
        factories.register(FindInput.class, input -> new FindTask(input, scene, finder, memory, eyes, lookWhileScanning));
    }
}
