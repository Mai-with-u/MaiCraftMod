// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.List;

/**
 * 预留缺口清单：现在哪几样预留还差着、各差几件。引擎为主需求启动一步采掘时，
 * 把它加进缺口清单交给顺路采集的取舍判断；写明件数、身上还没留够的才算。
 */
public interface ReadsReserveShortages {

    /** 不看预留：没有预留或没接上时用。 */
    ReadsReserveShortages NONE = List::of;

    /** 现在还差着的预留，先写的排前面；都留够了为空。 */
    List<ReserveShortage> shortNow();
}
