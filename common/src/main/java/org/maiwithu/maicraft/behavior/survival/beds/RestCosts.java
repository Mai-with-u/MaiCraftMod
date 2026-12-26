// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.beds;

import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.behavior.experience.LongTermValue;

/** 以回到同一工地接着干为终点。两边相同的躺下和等天亮抵消，备料与带回来的路只付一次。 */
public record RestCosts(double roundTripTicks, boolean observed, double carriedTicks) {
    /** 没有同一工地的随身床放收经历时，用放两次加收一次作原价。 */
    public RestCosts(double roundTripTicks, boolean observed) {
        this(roundTripTicks, observed, CARRIED_TICKS);
    }

    // 就地放床按失手重放一次，加醒后收回，床能带走才可以摊到下一晚。
    public static final int CARRIED_TICKS = 3 * GoalEstimate.SECONDS_STEP * 20;

    public static RestCosts direct(BedCandidate bed) {
        return new RestCosts(2 * bed.distance() / GoalEstimate.BLOCKS_PER_SECOND * 20, false);
    }

    public boolean carriedFaster() {
        return carriedTicks < roundTripTicks;
    }

    /** 节省恰好抵消准备耗时的那晚仍然打平，多一晚才值得换。 */
    long firstSavingNight(double setupTicks) {
        if (!carriedFaster()) throw new IllegalStateException("每晚放收床都不省时");
        return (long) (Math.floor(setupTicks / (roundTripTicks - carriedTicks)) + 1);
    }

    /** 备床的终点可能在原料点，走回来这段按预计范围的远端估。 */
    public String preparation(GoalEstimate made, WorldPosition site, double spread) {
        if (!made.effort().timed() || made.stillLooking() || made.uncertainQuantity()) {
            return "；备床还说不准是否划算（" + made.how() + "）";
        }
        var end = made.ending();
        if (site == null || end.at() == null || (site.dimension() != null && end.at().dimension() != null
                && !site.dimension().equals(end.at().dimension()))) {
            return "；取床后怎么回到这里还说不准，不能估要几晚才省时";
        }
        double prepare = end.ticks();
        if (prepare == 0 && made.roughSeconds() != null) prepare = made.roughSeconds() * 20.0;
        if (prepare <= 0) return "；还不知道备床要多久";
        double back = (end.distanceTo(site) + spread) / GoalEstimate.BLOCKS_PER_SECOND * 20;
        double setup = prepare + back;
        long nights = firstSavingNight(setup);
        // 复用账按第一晚的真实净省起步；没有后续仍在当地干活的证据，不往后多算几晚。
        double firstNight = LongTermValue.nights(setup, roundTripTicks, carriedTicks, new double[0], 1);
        // 第二晚只作可回收且继续在场的条件比较，既不假定玩家一定留下，也不据此自行备床。
        double secondNight = LongTermValue.nights(setup, roundTripTicks, carriedTicks, new double[] {1}, 1);
        String reuse = secondNight > 0 ? "两晚共省约 " + Math.round(secondNight / 20) + " 秒"
                : "两晚合计仍未省时";
        String first = firstNight > 0 ? "首晚就省约 " + Math.round(firstNight / 20) + " 秒"
                : "首晚净多花约 " + Math.round(-firstNight / 20) + " 秒";
        return "；备床约 " + Math.round(prepare / 20) + " 秒，带回工地约 " + Math.round(back / 20)
                + " 秒，每晚放收约 " + Math.round(carriedTicks / 20) + " 秒，首晚共约 "
                + Math.round((setup + carriedTicks) / 20) + " 秒。若都能收回且仍在此干活，"
                + (nights == 1 ? "一晚就省时" : "至少 " + nights + " 晚才省时") + "（" + first + "，" + reuse + "）";
    }
}
