// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

/**
 * 装好就走留下的、还在设施里加工的一批：一炉是 {@link LeftCooking}，箱式加工站里的一批是 {@link LeftStationBatch}。
 * 留下的记录问它的就这几句——走的时刻、还要多久、计时备注、挂的计时编号，以及把这一批说给人听的句子与到点怎么做的建议；
 * 各自的措辞留在自己的类型里。
 */
interface LeftBatch {

    /** 走那一刻的游戏时间。 */
    long leftAtGameTick();

    /** 按配方估的还要几秒。 */
    long readyInSeconds();

    /** 计时的备注：到点时原样带回，一句话说清回哪里取什么。 */
    String timerNote();

    /** 挂上的计时编号；计时挂满了没挂上为 null。 */
    Integer timerId();

    /** 这一批怎么说：在哪、加工几件什么、约多久好。 */
    String sentence();

    /** 到点怎么做：给 LLM 的建议。 */
    String suggestion();
}
