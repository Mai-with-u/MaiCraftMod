// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.List;
import java.util.Optional;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 装炉就走留下的那几台：obtain 一炉要烧很久时装好就走，记在这里；回来再要同一样东西时先回记着的那台、
 * 原料按炉子里还在烧的少备；回到那台点开核对过就划掉（人已经回来了，接下来按炉子里实际有什么做）。
 * 挂计时、记账、换旧摘计时与"最近一笔怎么说"是各留下的记录共用的骨架（{@link AbstractCookingLeftBehind}），
 * 这里认的是"同一台炉子"：格子一样，维度有一边没写（就是角色当前的维度）或一样。
 * 每个世界一份，换世界不带过去。只在客户端线程用。
 */
public final class FurnacesLeftCooking extends AbstractCookingLeftBehind<LeftCooking> {

    /** 挂计时、摘计时的口子：计时表在能力层，启动时接上。熔炉与箱式加工站共用。 */
    public interface SetsTimers {

        /** 不挂计时：测试和没接上计时表时用，留下的那一炉照样记，只是没有计时编号。 */
        SetsTimers NONE = new SetsTimers() {
            @Override public Optional<Integer> set(int afterSeconds, String note, long gameTick) {
                return Optional.empty();
            }

            @Override public void cancel(int timerId) {}
        };

        /** 挂一个过 afterSeconds 秒（游戏时间）叫的计时，带备注；挂满了为空。 */
        Optional<Integer> set(int afterSeconds, String note, long gameTick);

        /** 摘掉一个计时；已经到点叫过、早就不在了就算了。 */
        void cancel(int timerId);
    }

    public FurnacesLeftCooking(SetsTimers timers) {
        super(timers,
                // 同一台炉子：格子一样，维度有一边没写（就是角色当前的维度）或一样。
                (a, b) -> sameFurnace(a.furnace(), b.furnace()),
                "装好炉先走了：", "没有留下过一炉，不该问怎么说");
    }

    /** 挂上计时以后的同一炉。 */
    @Override protected LeftCooking withTimer(LeftCooking batch, Integer timerId) {
        return batch.withTimer(timerId);
    }

    /** 这台炉子记着留下的那一炉；没有为空。 */
    public Optional<LeftCooking> at(WorldPosition furnace) {
        return firstMatching(cooking -> sameFurnace(cooking.furnace(), furnace));
    }

    /**
     * 在烧这样东西、按这条配方之一的那几台，只算 dimension 这个维度里的（null 不分维度）：回来再要它时先回这几台。
     */
    public List<LeftCooking> cooking(String resultItemId, String dimension) {
        return matching(cooking -> cooking.resultItemId().equals(resultItemId)
                && sameDimension(cooking.furnace().dimension(), dimension));
    }

    /** 回到这台点开核对过：划掉它，还挂着的计时摘掉。 */
    public void collected(WorldPosition furnace) {
        removeMatching(cooking -> sameFurnace(cooking.furnace(), furnace));
    }

    // 同一台炉子：格子一样，维度有一边没写（就是角色当前的维度）或一样。
    private static boolean sameFurnace(WorldPosition a, WorldPosition b) {
        return a.x() == b.x() && a.y() == b.y() && a.z() == b.z() && sameDimension(a.dimension(), b.dimension());
    }
}
