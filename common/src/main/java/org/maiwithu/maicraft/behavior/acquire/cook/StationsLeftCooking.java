// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.List;
import java.util.Optional;

/**
 * 进程内会话级箱式加工站在跑记录：角色投完料先去干别的事的加工站批次记在这里；
 * 回来取够、确认堵料或清掉记录时摘掉还挂着的计时，避免人回来处理完了还被旧计时重复叫醒。
 * 挂计时、记账、换旧摘计时与"最近一笔怎么说"是各留下的记录共用的骨架（{@link AbstractCookingLeftBehind}），
 * 这里认的是"同一座站的同一样产物"：站名与产物都一样才算同一批。
 * 每个世界一份，换世界不带过去，只在客户端线程使用。
 */
public final class StationsLeftCooking extends AbstractCookingLeftBehind<LeftStationBatch> {

    public StationsLeftCooking(FurnacesLeftCooking.SetsTimers timers) {
        super(timers,
                // 同一座站同一样产物：站名与产物 ID 都一样，旧的那批换下来。
                (a, b) -> a.stationName().equals(b.stationName()) && a.resultItemId().equals(b.resultItemId()),
                "已投料进加工站先去干别的：", "没有留下过箱式加工站批次，不该问怎么说");
    }

    /** 挂上计时以后的同一批。 */
    @Override protected LeftStationBatch withTimer(LeftStationBatch batch, Integer timerId) {
        return batch.withTimer(timerId);
    }

    /** 查找当前维度里正在加工指定产物的在跑批次（先登记的在前）；dimension 为 null 时不分维度。 */
    public List<LeftStationBatch> runningFor(String resultItemId, String dimension) {
        return matching(batch -> batch.resultItemId().equals(resultItemId)
                && sameDimension(batch.output().dimension(), dimension));
    }

    /** 查找指定加工站上指定产物的在跑记录。 */
    public Optional<LeftStationBatch> atStation(String stationName, String resultItemId) {
        return firstMatching(batch -> batch.stationName().equals(stationName)
                && batch.resultItemId().equals(resultItemId));
    }

    /** 划掉指定加工站上指定产物的在跑记录，并摘掉还挂着的计时。 */
    public void clear(String stationName, String resultItemId) {
        removeMatching(batch -> batch.stationName().equals(stationName)
                && batch.resultItemId().equals(resultItemId));
    }
}
