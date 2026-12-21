// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import java.util.List;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

/**
 * 问询来源时告诉它的一次现场：角色现在在哪、这次任务有哪些许可、愿意走多远。
 * 来源按位置估距离、按许可决定哪些来源根本不参与；愿意走的距离只有要"出去找"的来源用
 * （附近没有时走多远再找一片），报价太远的路仍然由引擎按它挡下。
 *
 * <p>可选字段按真实出现过的组合用静态工厂表达：问价用不带记账口的两个工厂，
 * 要往任务结果里记东西、要顺路拿别样时才带全参。新加可选字段时只改全参构造与
 * 用到它的工厂，其余调用点不动。
 *
 * @param characterAt  角色此刻所在的位置
 * @param permissions  这次任务的许可
 * @param radiusBlocks 这次任务允许搜索的范围（格）；null 表示用来源自己的默认半径。
 *                     半径给了就不越界，这是"给了就冻结在范围内"的规矩
 * @param maxDistanceBlocks 愿意为此走多远（格）；null 表示不限。只有要走出半径再找一片的来源用它
 * @param records      发起任务的记账口：来源动作在世界上确认做过的事（自己做出了什么）直接记进那次任务的
 *                     结果。null 表示这次问价或不接记账口的执行，做了什么都不记。交给来源前已滤掉
 *                     最外层要的东西进背包的那一笔——那一件由任务自己结算，来源再记就重了
 * @param alsoWanted   这一趟还要的另外几样（同一次要货里还缺的）：开一次箱能一起拿的来源用它，
 *                     每样都写着这一刻还缺几件；已经拿够的、别样任务要的不在这里面
 * @param digTool      目标里点名的挖方块工具：挖的时候只用那一件，身上没有就直接失败；null 按每格代价自动挑
 * @param unreachable  这一次拿东西里走不到跟前的地方：去过走不到的不再问，走不到时记进来；null 表示不记
 * @param leavesLongCooking 一炉要烧很久时能不能装好炉就走、到点回来取：只有 obtain 这一场（连同它备料的每一层）能，
 *                     别的能力途中缺料去烧照旧在炉边等
 * @param projection  估算推演里前面步骤的现场（位置范围、物品账、留在世界的设施）；动手问价时为空的推演
 * @param alongTheWay 顺路采集的预算账：只有引擎为主需求启动一步采掘时带上；问价与别的来源为 null，
 *                    null 时来源不做顺路采集
 * @param orderGapCount 缺口清单开头来自同一张要货单的项数，末尾另补的预留不参与同箱取货
 */
public record SourceContext(WorldPosition characterAt, Permissions permissions, Integer radiusBlocks,
        Double maxDistanceBlocks, TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool,
        UnreachablePlaces unreachable, boolean leavesLongCooking, EstimationState projection,
        AlongTheWaySpending alongTheWay, int orderGapCount) {

    public SourceContext {
        if (characterAt == null) throw new IllegalArgumentException("问询来源必须带着角色的位置");
        if (permissions == null) throw new IllegalArgumentException("问询来源必须带着这次的许可");
        alsoWanted = alsoWanted == null ? List.of() : List.copyOf(alsoWanted);
        projection = projection == null ? EstimationState.empty() : projection;
    }

    /** 只带要货单，不另加预留的问询。 */
    public SourceContext(WorldPosition characterAt, Permissions permissions, Integer radiusBlocks,
            Double maxDistanceBlocks, TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool,
            UnreachablePlaces unreachable, boolean leavesLongCooking, EstimationState projection,
            AlongTheWaySpending alongTheWay) {
        this(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool, unreachable,
                leavesLongCooking, projection, alongTheWay, alsoWanted == null ? 0 : alsoWanted.size());
    }

    /** 不带顺路采集预算账的一次现场。 */
    public SourceContext(WorldPosition characterAt, Permissions permissions, Integer radiusBlocks,
            Double maxDistanceBlocks, TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool,
            UnreachablePlaces unreachable, boolean leavesLongCooking, EstimationState projection) {
        this(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool, unreachable,
                leavesLongCooking, projection, null);
    }

    /** 不接估算推演的一次现场。 */
    public SourceContext(WorldPosition characterAt, Permissions permissions, Integer radiusBlocks,
            Double maxDistanceBlocks, TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool,
            UnreachablePlaces unreachable, boolean leavesLongCooking) {
        this(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool, unreachable,
                leavesLongCooking, EstimationState.empty());
    }

    /** 不装炉就走的一次现场：一炉再久也在炉边等。 */
    public SourceContext(WorldPosition characterAt, Permissions permissions, Integer radiusBlocks,
            Double maxDistanceBlocks, TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool,
            UnreachablePlaces unreachable) {
        this(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool, unreachable, false);
    }

    /** 没有点名工具的一次现场：按每格代价自动挑。 */
    public SourceContext(WorldPosition characterAt, Permissions permissions, Integer radiusBlocks,
            Double maxDistanceBlocks, TaskRecords records, List<ItemRequest> alsoWanted) {
        this(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, null, null, false);
    }

    /** 不限搜索半径与距离的问询：来源按自己的默认半径找。 */
    public static SourceContext unscoped(WorldPosition characterAt, Permissions permissions) {
        return new SourceContext(characterAt, permissions, null, null, null, List.of());
    }

    /** 限定了这次允许搜的范围和愿意走的距离的问询，还不接记账口。 */
    public static SourceContext scoped(WorldPosition characterAt, Permissions permissions,
            Integer radiusBlocks, Double maxDistanceBlocks) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, null, List.of());
    }

    /** 带记账口的问询：来源动作确认做过的事直接记进那次任务的结果。 */
    public static SourceContext booked(WorldPosition characterAt, Permissions permissions, TaskRecords records) {
        return new SourceContext(characterAt, permissions, null, null, records, List.of());
    }

    /** 顺路还要拿几样的问询：开一次箱能一起拿的来源会把这些一起带出来。 */
    public static SourceContext alsoWanting(WorldPosition characterAt, Permissions permissions,
            List<ItemRequest> alsoWanted) {
        return new SourceContext(characterAt, permissions, null, null, null, alsoWanted);
    }

    /** 同一处现场再带上这次点名的挖方块工具。 */
    public SourceContext withDigTool(DigTool tool) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, tool,
                unreachable, leavesLongCooking, projection, alongTheWay, orderGapCount);
    }

    /** 同一处现场再带上这一次拿东西里走不到跟前的地方。 */
    public SourceContext withUnreachable(UnreachablePlaces places) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool,
                places, leavesLongCooking, projection, alongTheWay, orderGapCount);
    }

    /** 同一处现场带上估算推演里前面步骤留下的变化；只在估算问价时带，动手问价不带。 */
    public SourceContext withProjection(EstimationState projection) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool,
                unreachable, leavesLongCooking, projection, alongTheWay, orderGapCount);
    }

    /** 同一处现场再带上顺路采集的预算账：只有引擎为主需求启动一步采掘时带。 */
    public SourceContext withAlongTheWay(AlongTheWaySpending spending) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool,
                unreachable, leavesLongCooking, projection, spending, orderGapCount);
    }

    /** 采掘时才把预留追加到要货单之后，仍能分清哪些会从同一只箱子一起取。 */
    public SourceContext withAlongTheWay(AlongTheWaySpending spending, List<ItemRequest> gaps) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, gaps, digTool,
                unreachable, leavesLongCooking, projection, spending, alsoWanted.size());
    }

    /** 同一处现场改成一炉烧得久时可以先装炉再走（估价按外层的拿东西写法带上）。 */
    public SourceContext withLeavesLongCooking(boolean leavesLongCooking) {
        return new SourceContext(characterAt, permissions, radiusBlocks, maxDistanceBlocks, records, alsoWanted, digTool,
                unreachable, leavesLongCooking, projection, alongTheWay, orderGapCount);
    }
}
