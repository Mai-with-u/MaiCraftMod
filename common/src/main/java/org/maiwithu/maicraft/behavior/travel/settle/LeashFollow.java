// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashedCreature;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing;

/**
 * 一次出行里的拴绳牵行现场：起步认出随行实体、逐刻追拴绳连接、记每只的收场账。
 * 判断在 {@link LeashCompanionPacing}，这里只管取数与记账：每刻把每只随行实体的现状和
 * "按角色下一步位置试算还有没有可走的跟随路径"读出来喂给它，把退场的照现场读数记下
 * （解绳分得清——背包里多出拴绳就是解绳，没有多出按断绳报），结论交出行任务动手。
 * 手里没牵着动物时这层整个不启用。
 */
public final class LeashFollow {

    /** 每刻一轮的结论：同行判断的结论、这一刻该记的进展句、还在牵吗、栏结提醒。 */
    public record Step(LeashCompanionPacing.Conclusion conclusion, List<String> notes,
            boolean active, String knotNote) {}

    private final ReadsCreatureSituation facts;
    /** 起步认出的随行实体：退出随行的逐个摘除，剩下的就是手里还牵着的。 */
    private final List<LeashCompanion> companions = new ArrayList<>();
    /** 每只的收场账：退场时记，结算时补上还在牵的。 */
    private final Map<UUID, LeashCompanion.Report> fates = new LinkedHashMap<>();
    /** 同行判断：每刻问它走还是等、疾跑开不开、谁退出随行。 */
    private LeashCompanionPacing pacing;
    /** 起步时身边拴在栏结上的动物：不随行，走远会把绳拉断；报事实不拦行程。 */
    private String knotNote;
    /** 起步认出了至少一只随行实体：本趟按拴绳牵行走。 */
    private boolean active;

    /** @param facts 生物处境读取：拴绳连接、离角色多远都从它读，双端同一份读法；为 null 时这层不启用 */
    public LeashFollow(ReadsCreatureSituation facts) {
        this.facts = facts;
    }

    /** 出发前认一次"我牵着谁"：判据是拴绳连接（拴绳者是本人），不看主手物品长什么样。只扫一次。 */
    public void begin() {
        if (facts == null || pacing != null) return;
        LeashCompanion.Selection selection = LeashCompanion.scan(facts.leashedAround());
        companions.addAll(selection.led());
        if (!selection.onKnot().isEmpty()) {
            // 栏结上的动物不会跟着走：走远会把那根绳拉断、动物丢在原地；报事实，不拦行程。
            knotNote = "身边有拴在栏结上的动物（"
                    + String.join("、", selection.onKnot().stream().map(LeashedCreature::type).toList())
                    + "），走远会把那根绳拉断，动物丢在原地";
        }
        if (companions.isEmpty()) return;
        active = true;
        pacing = new LeashCompanionPacing(companions);
    }

    /** 起步时认出的随行实体的类型，一句话用。 */
    public String describeCompanions() {
        return String.join("、", companions.stream().map(LeashCompanion::type).distinct().toList());
    }

    public boolean active() {
        return active;
    }

    public String knotNote() {
        return knotNote;
    }

    /** 手里还牵着的随行实体（取最新读数：位置与距离每刻更新）。 */
    public List<LeashCompanion> tracked() {
        return pacing == null ? List.copyOf(companions) : pacing.tracked();
    }

    /** 换绕行落脚点时问一遍：手里每一只随行实体都能自己寻路跟到那个位置吗。 */
    public boolean canAllFollowTo(double x, double y, double z) {
        if (facts == null || !active || companions.isEmpty()) return true;
        List<UUID> ids = companions.stream().map(LeashCompanion::entityId).toList();
        Map<UUID, Boolean> reachable = facts.canFollowTo(ids, x, y, z);
        for (UUID id : ids) {
            if (!Boolean.TRUE.equals(reachable.get(id))) return false;
        }
        return true;
    }

    /** 正在停步等随行实体吗：出行任务据此写阶段说明。 */
    public boolean waiting() {
        return pacing != null && pacing.waiting();
    }

    /**
     * 每刻问一轮：把每只随行实体的现状读出来喂给同行判断，退场的照现场记下收场账。
     *
     * @param leadGainedNow 这一刻背包里比上一刻多没多出拴绳（手动解绳时解下的拴绳回到角色身上）
     * @param nextX         角色下一步完成后的脚位 X
     * @param nextY         角色下一步完成后的脚位 Y
     * @param nextZ         角色下一步完成后的脚位 Z
     */
    public Step pace(boolean leadGainedNow, double nextX, double nextY, double nextZ) {
        List<String> notes = new ArrayList<>();
        List<UUID> entityIds = companions.stream().map(LeashCompanion::entityId).toList();
        // 一次扫描读全：手里每只的现状与下一步位置的可跟随路径都从这一遍实体表里读，不逐只、不重复扫。
        ReadsCreatureSituation.LeashReadings readings = facts.leashReadings(entityIds, nextX, nextY, nextZ);
        LeashCompanionPacing.Conclusion conclusion = pacing.evaluate(
                readings.sightings(), readings.reachable(), nextX, nextY, nextZ);
        for (LeashCompanionPacing.Exit exit : conclusion.exits()) {
            noteExit(exit, leadGainedNow, notes);
        }
        if (!conclusion.stillFollowing()) {
            // 随行实体一个不剩（都解了绳或没了）：回到普通赶路，不再控速。
            active = false;
            notes.add("随行实体都解了绳，回到普通赶路");
        }
        return new Step(conclusion, notes, active, knotNote);
    }

    /** 这次出行的随行收场账：退场的各按现场，还在牵的按给的结束原因补一行。 */
    public List<LeashCompanion.Report> reportsFor(LeashCompanion.Ending trackedEnding) {
        List<LeashCompanion.Report> reports = new ArrayList<>(fates.values());
        if (active && pacing != null) {
            for (LeashCompanion companion : pacing.tracked()) {
                if (!fates.containsKey(companion.entityId())) {
                    reports.add(new LeashCompanion.Report(companion.entityId(), companion.type(),
                            companion.at(), trackedEnding, "拴绳还拴在它身上"));
                }
            }
        }
        return reports;
    }

    /** 到达结算的随行账：已经在身边的写跟随到达，还在后头没能收拢的写走不下去，退场过的照旧。 */
    public List<LeashCompanion.Report> arrivalReports() {
        List<LeashCompanion.Report> reports = new ArrayList<>(fates.values());
        if (!active || pacing == null) return reports;
        List<UUID> beside = pacing.beside().stream().map(LeashCompanion::entityId).toList();
        for (LeashCompanion companion : pacing.tracked()) {
            if (fates.containsKey(companion.entityId())) continue;
            reports.add(new LeashCompanion.Report(companion.entityId(), companion.type(), companion.at(),
                    beside.contains(companion.entityId())
                            ? LeashCompanion.Ending.ARRIVED : LeashCompanion.Ending.LEFT_BEHIND,
                    "拴绳还拴在它身上"));
        }
        return reports;
    }

    /** 一只随行实体退出随行：连接怎么没的按现场读数报，不猜。角色自己解绳时拴绳回到背包，
     *  背包里多出拴绳就是解绳；没有多出按断绳报，拴绳应掉在它最后所在的位置。 */
    private void noteExit(LeashCompanionPacing.Exit exit, boolean leadGainedNow, List<String> notes) {
        LeashCompanion companion = exit.companion();
        companions.removeIf(tracked -> tracked.entityId().equals(companion.entityId()));
        String leadWhere;
        LeashCompanion.Ending ending;
        if (exit.kind() == LeashCompanionPacing.LeaveKind.GONE_FROM_AREA) {
            // 不在加载区里了：死亡、跨维度、走出加载区都有可能，读到哪个报哪个。
            ending = LeashCompanion.Ending.LINK_GONE;
            leadWhere = null;
            notes.add(companion.type() + " 不见踪影，退出随行");
        } else if (leadGainedNow) {
            ending = LeashCompanion.Ending.LINK_GONE;
            leadWhere = "解下的拴绳回到了背包";
            notes.add(companion.type() + " 被解了绳，退出随行，拴绳回到了背包");
        } else {
            ending = LeashCompanion.Ending.SNAPPED;
            leadWhere = "拴绳应掉在它最后所在的位置";
            notes.add(companion.type() + " 的绳断了，退出随行");
        }
        fates.put(companion.entityId(), new LeashCompanion.Report(
                companion.entityId(), companion.type(), companion.at(), ending, leadWhere));
    }
}
