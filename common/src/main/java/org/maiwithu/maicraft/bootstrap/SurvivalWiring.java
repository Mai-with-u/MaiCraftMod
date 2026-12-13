// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.survival.night.AutoSleep;
import org.maiwithu.maicraft.behavior.survival.night.LiveMeleeWeapons;
import org.maiwithu.maicraft.behavior.survival.night.NightfallNeed;
import org.maiwithu.maicraft.behavior.survival.night.ReadsMeleeWeapons;
import org.maiwithu.maicraft.behavior.survival.night.WeaponBeforeBed;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 生存需求与进世界才建好的能力之间的晚接：睡觉能力、拿东西的引擎在进世界时才按清单建，而夜晚、饥饿这些生存需求
 * 在客户端启动时就登记进控制循环。这里先接住接口，能力建好之后接上真实现；
 * 没接上时（还没进世界）按"弄不到床""弄不了吃的"对待，夜里照旧按处境接着干活。
 */
public final class SurvivalWiring implements NightfallNeed.ReadsBedAvailability, NightfallNeed.NightRestMoves,
        NightfallNeed.PreparesNightBed, NightfallNeed.PreparesNightWeapon {

    private NightfallNeed.ReadsBedAvailability beds;
    private NightfallNeed.NightRestMoves nightRest;
    private NightfallNeed.PreparesNightBed bedPreparer;
    private ItemNeeds food;
    /** 备今晚的床此刻多费事：睡觉能力接上后才有，夜里先备武器拿它比。 */
    private Supplier<GoalEstimate> tonightsBed;
    /** 身上有没有近战武器、有哪些剑斧：读客户端。 */
    private final ReadsMeleeWeapons melee = new LiveMeleeWeapons();
    /** 夜里自动去睡的开关：夜晚需求读它，睡觉能力改它，两边拿的是同一份。 */
    private final AutoSleep autoSleep = new AutoSleep();

    public AutoSleep autoSleep() {
        return autoSleep;
    }

    /** 每刻核对临时关掉的夜里自动去睡到点没有：到点自动恢复为开并发一条提醒告诉宿主。 */
    public void tick(long gameTick, TaskEventSink events) {
        if (autoSleep.tick(gameTick)) {
            events.publish(TaskEvent.Kind.REMINDER,
                    "夜里自动去睡的临时关闭已到期，已自动恢复为开（天黑了有床会在干活间隙自己去睡）");
        }
    }

    /** 拿东西的引擎建好后接上：饿了身上没吃的时经它去弄口粮。 */
    void attachFood(ItemNeeds sources) {
        this.food = Objects.requireNonNull(sources, "sources");
    }

    /** 弄口粮用的拿东西引擎；还没进世界为空。 */
    public Optional<ItemNeeds> food() {
        return Optional.ofNullable(food);
    }

    /** 睡觉能力登记好后接上：找床读取接口、夜间休息与备床的落地都来自它。 */
    public void attach(NightfallNeed.ReadsBedAvailability beds, NightfallNeed.NightRestMoves nightRest,
            NightfallNeed.PreparesNightBed bedPreparer, Supplier<GoalEstimate> tonightsBed) {
        this.beds = Objects.requireNonNull(beds, "beds");
        this.nightRest = Objects.requireNonNull(nightRest, "nightRest");
        this.bedPreparer = Objects.requireNonNull(bedPreparer, "bedPreparer");
        this.tonightsBed = Objects.requireNonNull(tonightsBed, "tonightsBed");
    }

    @Override
    public boolean bedReady(TickContext context) {
        return beds != null && beds.bedReady(context);
    }

    @Override
    public Task nightRest(TickContext context) {
        return nightRest == null ? null : nightRest.nightRest(context);
    }

    @Override
    public Task prepareBed(TickContext context) {
        return bedPreparer == null ? null : bedPreparer.prepareBed(context);
    }

    // 夜里先备武器：拿东西的引擎（弄口粮的同一台）与床的估算都接上了才比；没进世界不备，直接按备床走。
    // 许可和备床一样用默认的。
    @Override
    public Task prepareWeapon(TickContext context) {
        if (food == null || tonightsBed == null) return null;
        return new WeaponBeforeBed(food, tonightsBed, melee, Permissions.DEFAULT).prepareWeapon(context);
    }
}
