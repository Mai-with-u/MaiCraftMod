// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fight;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.combat.Sparring;
import org.maiwithu.maicraft.behavior.combat.WeaponChoice;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 战斗能力：打指定的目标，或清掉附近一片区域的敌对生物。
 *
 * <p>叫打就打：开打前评估看着打不过也照打，差在哪写进结果当提醒。武器自己挑，
 * 血见底会先撤离，撤离了不冒充打赢。击败后就地捡一下掉落物，捡不到也会如实说明。
 * 玩家、别人的宠物、有名字的动物不在清扫范围内；要点名打它们需要放开许可。
 * 本包对外的唯一入口：规格、参数与任务都从这里进入内核。
 */
public final class FightModule implements AbilityModule {

    private final CombatSenses senses;
    private final SeenTargets seenTargets;
    private final FightMoves moves;
    private final PermissionCheck permission;
    private final SuicideWayOut wayOut;
    private final SparView sparView;
    private final SparPartner sparPartner;
    private final AttemptCollector attempts;

    /**
     * 生产用：战斗感观、目标解析、动手实现与许可检查点由启动一侧创建并登记。
     *
     * @param wayOut      撤离后回不了血时提的那句寻死出路
     * @param sparView    切磋看对手
     * @param sparPartner 正在和谁切磋：开打时登记、收场时清掉，挨打那边读同一份
     */
    public FightModule(CombatSenses senses, SeenTargets seenTargets, FightMoves moves, PermissionCheck permission,
                       SuicideWayOut wayOut, SparView sparView, SparPartner sparPartner) {
        this(senses, seenTargets, moves, permission, wayOut, sparView, sparPartner, AttemptCollector.disabled());
    }

    /** 生产入口另接尝试收集：战斗与自卫只旁路留档，武器与撤退规则不变。 */
    public FightModule(CombatSenses senses, SeenTargets seenTargets, FightMoves moves, PermissionCheck permission,
                       SuicideWayOut wayOut, SparView sparView, SparPartner sparPartner, AttemptCollector attempts) {
        this.wayOut = wayOut;
        this.senses = senses;
        this.seenTargets = seenTargets;
        this.moves = moves;
        this.permission = permission;
        this.sparView = sparView;
        this.sparPartner = sparPartner;
        this.attempts = Objects.requireNonNull(attempts, "attempts");
    }

    private final AbilitySpec spec = new AbilitySpec(
            "maicraft:fight",
            "打指定的目标，或清掉附近一片区域的敌对生物；看着打不过也照打并写明差在哪，血见底会先撤",
            AbilityDoc.forAbility("fight"),
            ParamSpecs.of(
                    ParamSpec.of("entity", ParamType.ENTITY_TYPE)
                            .doc("区域清扫时只清这种实体类型；省略即全部敌对生物")
                            .build(),
                    ParamSpec.of("radius", ParamType.INTEGER)
                            .range(1, 64)
                            .defaultValue(FightInput.DEFAULT_RADIUS)
                            .doc("区域清扫的范围，单位格")
                            .build(),
                    ParamSpec.of("count", ParamType.INTEGER)
                            .range(1, 64)
                            .doc("区域清扫时最多处理几只；省略即开打那一刻看得见的这一批")
                            .build(),
                    ParamSpec.of("spar", ParamType.BOOLEAN)
                            .doc("true 是和点名的一位玩家切磋：点名即许可，打到停手线或他停手为止，不撤离，不打出把他打倒的那一刀")
                            .build(),
                    ParamSpec.of("stop_at_health", ParamType.INTEGER)
                            .range(0, 19)
                            .doc("切磋的停手线，单位血量点（一颗心 2 点），默认 6；0 是打到有人倒下")
                            .build()),
            Set.of(TargetKind.SEEN, TargetKind.PLAYER),
            ExecutionMode.CONTROLS_PLAYER,
            Set.of(),
            List.of(),
            Listing.LISTED);

    @Override public AbilitySpec spec() { return spec; }

    @Override
    public StepDecision decide(StepContext step) {
        var params = step.goal().params();
        // 切磋：只点一位玩家（玩家名或观察编号），点名即许可，不走清扫与点名打的那一套。
        if (params.has("spar") && params.bool("spar")) {
            Target opponent = step.goal().target();
            if (!(opponent instanceof Target.Player) && !(opponent instanceof Target.Seen)) {
                return new StepDecision.Finish(TaskResult.failed("切磋要点名一位玩家", Problem.of(
                        Problem.Kind.INVALID_PARAMETER, "切磋要点名一位玩家", "target 给 player（玩家名）或他的观察编号")));
            }
            int stopAt = params.has("stop_at_health") ? (int) params.integer("stop_at_health") : Sparring.DEFAULT_STOP_AT;
            return new StepDecision.Run(new SparInput(opponent, stopAt));
        }
        List<String> named = step.goal().target() instanceof Target.Seen seen
                ? List.of(seen.id()) : List.of();
        int radius = (int) (params.has("radius") ? params.integer("radius") : FightInput.DEFAULT_RADIUS);
        Integer count = params.has("count") ? (int) params.integer("count") : null;
        String entityType = params.has("entity") ? params.text("entity") : null;
        if (named.isEmpty() && step.goal().target() != null) {
            return new StepDecision.Finish(TaskResult.builder(
                            TaskResult.Status.FAILED, "战斗目标给得不对")
                    .problem(Problem.of(
                            Problem.Kind.NOT_FOUND,
                            "战斗只接受观察编号（e#）作目标：先 observe 找到要打的，或省略目标清扫附近的敌对生物",
                            "先 observe 再用观察编号点名"))
                    .build());
        }
        return new StepDecision.Run(new FightInput(named, entityType, radius, count, step.goal().permissions()));
    }

    @Override
    public void registerTasks(TaskFactories factories) {
        // 点名的目标交许可检查点再看一眼有没有主：有主的生物和玩家点了名也要 fight=any 才打。
        NamedTargetConsent consent = (target, permissions) -> permission.namedCreatureAllowed(permissions,
                PermissionCheck.WorldAction.FIGHT, target.uuid(), target.type() + "（实体 " + target.entityId() + "）");
        factories.register(FightInput.class, input -> new FightTask(input, senses, seenTargets, moves, consent, wayOut, attempts));
        factories.register(SparInput.class, input -> new SparTask(input, senses, moves, sparView, sparPartner));
    }
}
