// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

/**
 * 拿东西的代价：实际要走多远，加上要做几个动作，再加上动手前还得先去弄的原料折成的格数、动手以后还得站着等多久，
 * 以及路线未知或地形风险折算的格数。距离只算到地点本身的距离，风险另记一笔，只参与排序，
 * 不冒充距离去卡"愿意走多远"；以后路线算得更准再单列路线耗时。
 *
 * @param distanceBlocks  从角色当前位置到来源的实际距离，单位格；"愿意走多远"与远近分档只比它
 * @param actionCount     做成这件事大概要点多少下、开几次界面、挖几格
 * @param shortfallBlocks 现做的东西身上还缺原料时，先去弄原料的麻烦折成几格（缺一件算一段路）；不缺为 0
 * @param waitTicks       动手以后东西不是立刻到手、还得站着等多久（刻）：AE2 下单等网络做好、熔炉烧、
 *                        库存请求器的包裹在路上；立等可取为 0。只是用来比快慢的估计，实际等多久以现场为准
 * @param riskBlocks      路线不明、深坑难下这类风险的折算，只参与排序；没算进距离，也不能拿来判断超出愿意走多远
 */
public record AcquisitionCost(double distanceBlocks, int actionCount, double shortfallBlocks, long waitTicks,
        double riskBlocks, double adjustmentTicks, double fallbackTicks) implements Comparable<AcquisitionCost> {

    /** 来源给出未经修正的原价，汇总报价时才加入实测耗时。 */
    public AcquisitionCost(double distanceBlocks, int actionCount, double shortfallBlocks, long waitTicks,
            double riskBlocks) {
        this(distanceBlocks, actionCount, shortfallBlocks, waitTicks, riskBlocks, 0, 0);
    }

    /** 一个动作折算成多少格距离：点几下界面的麻烦大约等于走近十来格。 */
    private static final double DISTANCE_PER_ACTION = 10.0;
    /**
     * 站着等一刻折算成多少格距离：和走路用同一把尺子，走路每秒约 4.3 格，站着等一秒就和走四格多一样耗时间。
     * 等的时候主任务干不了别的（最多趁空吃一口），所以不打折——AE2 慢慢做 44 块铁板要等二三十秒，
     * 就该和走一百来格去箱子里拿比，而不是当成和开一次终端一样快。
     */
    static final double BLOCKS_PER_WAITED_TICK = 4.3 / 20;

    public AcquisitionCost {
        if (distanceBlocks < 0) throw new IllegalArgumentException("距离不能为负：" + distanceBlocks);
        if (actionCount < 0) throw new IllegalArgumentException("动作数不能为负：" + actionCount);
        if (shortfallBlocks < 0) throw new IllegalArgumentException("缺料折算不能为负：" + shortfallBlocks);
        if (waitTicks < 0) throw new IllegalArgumentException("等待时长不能为负：" + waitTicks);
        if (riskBlocks < 0) throw new IllegalArgumentException("风险折算不能为负：" + riskBlocks);
    }

    /** 立等可取的代价：走多远、做几个动作、缺料折几格，不算风险。 */
    public AcquisitionCost(double distanceBlocks, int actionCount, double shortfallBlocks, long waitTicks) {
        this(distanceBlocks, actionCount, shortfallBlocks, waitTicks, 0);
    }

    /** 立等可取的代价：走多远、做几个动作、缺料折几格。 */
    public AcquisitionCost(double distanceBlocks, int actionCount, double shortfallBlocks) {
        this(distanceBlocks, actionCount, shortfallBlocks, 0, 0);
    }

    /** 不缺原料、立等可取的代价：走多远加做几个动作。 */
    public AcquisitionCost(double distanceBlocks, int actionCount) {
        this(distanceBlocks, actionCount, 0, 0, 0);
    }

    /** 不用走路、也不用动手：东西已经在身上。 */
    public static AcquisitionCost free() {
        return new AcquisitionCost(0, 0);
    }

    /** 同样走这么远、做这么多动作，动手以后还得等 ticks 刻东西才到手。 */
    public AcquisitionCost withWait(long ticks) {
        return new AcquisitionCost(distanceBlocks, actionCount, shortfallBlocks, ticks, riskBlocks, adjustmentTicks, fallbackTicks);
    }

    /** 同样走这么远、做这么多动作，另记一笔风险折算（只参与排序，不改实际距离）。 */
    public AcquisitionCost withRisk(double risk) {
        return new AcquisitionCost(distanceBlocks, actionCount, shortfallBlocks, waitTicks, risk, adjustmentTicks, fallbackTicks);
    }

    /** 按走路速度折算的行动时间。风险和备料粗估只供挑路，备料用各样原料自己的时间。 */
    public double workBlocks() {
        return Math.max(distanceBlocks + waitTicks * BLOCKS_PER_WAITED_TICK,
                rawWork() + adjustmentTicks * BLOCKS_PER_WAITED_TICK);
    }

    private double rawWork() {
        return distanceBlocks + actionCount * DISTANCE_PER_ACTION + waitTicks * BLOCKS_PER_WAITED_TICK;
    }

    /** 保留未修正的预计刻数。实际距离和配方要求的等待不能因一次走得快就消失。 */
    public int expectedTicks() {
        return (int) Math.min(Integer.MAX_VALUE, Math.round(rawWork() * ticksPerBlock()));
    }

    public AcquisitionCost measured(double work, double fallback) {
        return new AcquisitionCost(distanceBlocks, actionCount, shortfallBlocks, waitTicks, riskBlocks,
                work - expectedTicks(), fallback);
    }

    /** 一格路程折多少刻：等待折算的倒数。顺路采集的出行折算、挖一格折多少刻都从它推，不另写数字。 */
    public static double ticksPerBlock() {
        return 1 / BLOCKS_PER_WAITED_TICK;
    }

    /** 做一个动作（点几下、挖一格）折多少刻：动作折格再按走路折回刻。 */
    public static double ticksPerAction() {
        return DISTANCE_PER_ACTION / BLOCKS_PER_WAITED_TICK;
    }

    /** 折算成同一把尺子的总代价，来源之间比的就是它。 */
    public double total() {
        return workBlocks() + shortfallBlocks + riskBlocks + fallbackTicks * BLOCKS_PER_WAITED_TICK;
    }

    @Override public int compareTo(AcquisitionCost other) {
        return Double.compare(total(), other.total());
    }
}
