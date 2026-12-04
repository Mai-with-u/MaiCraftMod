// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.obtain;

import org.maiwithu.maicraft.behavior.acquire.cook.FurnacesLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.StationsLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;

/**
 * 拿东西任务开场记账用的几张账本：装炉就走留下的炉、箱式加工站留下的批、挖出的坑、连锁挖掘统计。
 * 开场各记一个游标，收场时只挑这次任务期间留下的；四张是一套，一起传，调用方不再挑哪几张要传。
 */
record ObtainLedgers(FurnacesLeftCooking leftCooking, StationsLeftCooking leftStations,
        DugPits dugPits, ChainMiningLedger chainLedger) {

    /** 什么都不记的一套：测试与没接这几样记账的任务用它开场，收场时各账本都报"没有留下"。 */
    static ObtainLedgers none() {
        return new ObtainLedgers(
                new FurnacesLeftCooking(FurnacesLeftCooking.SetsTimers.NONE),
                new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE),
                new DugPits(), new ChainMiningLedger());
    }
}
