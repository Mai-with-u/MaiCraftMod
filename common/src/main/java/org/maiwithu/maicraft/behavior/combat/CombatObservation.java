// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.combat;

import java.util.Map;

import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;

/**
 * 战斗与自卫共用的旁路记账：每刻读生命与箭数，只把下降的部分累计成已确认损耗；
 * 中途回血、捡回箭或有人替打都不会抹掉已经发生的损失。安全、撤退、武器与目标规则全由原战斗决定。
 */
public final class CombatObservation {
    private final AttemptRun run;
    private final boolean observing;
    private boolean started;
    private int activeTicks;
    private long lastTick = -1;
    private double lastHealth = -1;
    private double hpLost;
    private int lastArrows = -1;
    private int arrowsUsed;
    private boolean arrowsSeen;

    public CombatObservation(AttemptCollector attempts) {
        this.run = new AttemptRun(attempts);
        this.observing = attempts.mode().observes();
    }

    /** 关闭档不读现场也不开表，原任务不因旁路记录多碰任何角色读数。 */
    public boolean observing() {
        return observing;
    }

    /** 每刻一次现场读数：第一刻开表，之后只累计真实推进刻与下降幅度。 */
    public void tick(long gameTick, String dimension, String task, String method, String equipment,
                     double rawTicks, double health, int arrowsCarried) {
        if (!started) {
            started = true;
            run.begin(new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                    task, method, equipment, ""), Math.max(1, rawTicks), gameTick);
            run.markUnobserved(CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
            lastHealth = health;
            lastArrows = arrowsCarried;
            arrowsSeen = arrowsCarried >= 0;
        }
        run.advance(gameTick);
        if (run.active()) activeTicks++;
        lastTick = gameTick;
        if (health >= 0) {
            if (lastHealth >= 0 && health < lastHealth) hpLost += lastHealth - health;
            lastHealth = health;
        }
        if (arrowsCarried >= 0) {
            arrowsSeen = true;
            if (lastArrows >= 0 && arrowsCarried < lastArrows) arrowsUsed += lastArrows - arrowsCarried;
            lastArrows = arrowsCarried;
        }
    }

    /** 收场一次结清：逃跑、失败、被打断与完成各按原任务确认的结局留档，未观察项保留未知。 */
    public void finish(AttemptEnd end, String why) {
        if (!started || !run.active()) return;
        Map<String, Double> arrows = arrowsSeen && arrowsUsed > 0
                ? Map.of("minecraft:arrow", (double) arrowsUsed) : Map.of();
        run.finish(lastTick, new CostAmount(activeTicks, hpLost, 0, 0, arrows), end, why);
    }
}
