// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** 恢复规划：完整枚举、有界阈值递推、信息一致性、死亡终结、预算回退与随机交叉验证。 */
class RecoveryPlannerTest {
    private static RecoveryPlanner.Outcome done(double p, double ticks) {
        return new RecoveryPlanner.Outcome(p, CostAmount.time(ticks), AttemptEnd.DONE);
    }

    private static RecoveryPlanner.Outcome blocked(double p, double ticks) {
        return new RecoveryPlanner.Outcome(p, CostAmount.time(ticks), AttemptEnd.BLOCKED);
    }

    private static RecoveryPlanner.Move end(String name, double ticks) {
        return new RecoveryPlanner.Move(name, List.of(done(1, ticks)), Map.of());
    }

    private static RecoveryPlanner.Goal goal(double deadline, double latePrice, double risk) {
        return new RecoveryPlanner.Goal(new ResourcePrices(30, 10, 1, Map.of("minecraft:oak_log", 5.0)), 600, 3000,
                deadline, latePrice, .9, risk);
    }

    private static RecoveryPlanner.Outcome atom(RecoveryPlanner.Outcome outcome) {
        return outcome.end() == AttemptEnd.DONE ? done(1, outcome.cost().ticks()) : blocked(1, outcome.cost().ticks());
    }

    private static Map<String, List<RecoveryPlanner.Move>> graph() {
        var near = new RecoveryPlanner.Move("近侧",
                List.of(done(.9, 30), blocked(.1, 80)), Map.of(AttemptEnd.BLOCKED.name(), "近侧受阻"));
        var again = new RecoveryPlanner.Move("换面",
                List.of(done(.8, 65), blocked(.2, 70)), Map.of());
        return Map.of("放置", List.of(near, end("远侧", 60)),
                "近侧受阻", List.of(end("换站位", 90), again));
    }

    @Test
    void 近侧受阻后换位或换面的完整路径均值_尾部与风险排序() {
        var normal = RecoveryPlanner.exact(graph(), "放置", goal(900, 0, 0), 1000);
        assertEquals(3, normal.size());
        assertEquals(44, normal.getFirst().mean(), 1e-9);
        assertEquals(170, normal.getFirst().tail(), 1e-9);
        assertEquals(1, normal.getFirst().success(), 1e-12);
        assertEquals(.98, normal.get(1).success(), 1e-12);
        assertEquals(53.6, normal.get(1).mean(), 1e-9);
        assertEquals(266, normal.get(1).tail(), 1e-9);
        assertEquals(60, RecoveryPlanner.best(graph(), "放置", goal(900, 0, .3), 1000).score(), 1e-9);
        assertEquals(60, RecoveryPlanner.best(graph(), "放置", goal(75, 3, 0), 1000).score(), 1e-9);
        var pick = RecoveryPlanner.bounded(graph(), "放置", goal(900, 0, .3), 1000);
        assertEquals("远侧", pick.first());
        assertEquals(60, pick.score(), 1e-9);
    }

    @Test
    void 同样可见的失败有不同损耗时仍只能选同一个补救动作() {
        var same = new RecoveryPlanner.Move("试",
                List.of(blocked(.5, 10), blocked(.5, 90)), Map.of(AttemptEnd.BLOCKED.name(), "补救"));
        var choices = Map.of("开始", List.of(same),
                "补救", List.of(end("甲", 1), end("乙", 2)));
        var possible = RecoveryPlanner.exact(choices, "开始", goal(900, 0, 0), 1000);
        assertEquals(2, possible.size());
        assertEquals(51, possible.getFirst().mean(), 1e-9);
        assertEquals(2, possible.getFirst().paths().size());
        assertThrows(IllegalArgumentException.class,
                () -> RecoveryPlanner.exact(Map.of("补救", List.of(same)), "补救", goal(900, 0, 0), 1000));
        assertThrows(IllegalArgumentException.class,
                () -> RecoveryPlanner.exact(Map.of("开始", List.of(same)), "开始", goal(900, 0, 0), 1000));
        assertThrows(RecoveryPlanner.BudgetExhausted.class,
                () -> RecoveryPlanner.exact(graph(), "放置", goal(900, 0, 0), 1));
        assertThrows(RecoveryPlanner.BudgetExhausted.class,
                () -> RecoveryPlanner.bounded(graph(), "放置", goal(900, 0, 0), 1));
    }

    @Test
    void 死亡是终态不能自动续做_缺失状态重复候选与环直接报错() {
        var death = new RecoveryPlanner.Outcome(1, CostAmount.time(5), AttemptEnd.DIED);
        assertThrows(IllegalArgumentException.class, () -> new RecoveryPlanner.Move("死",
                List.of(death), Map.of(AttemptEnd.DIED.name(), "复活")));
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryPlanner.Move("", List.of(done(1, 1)), Map.of()));
        var missing = new RecoveryPlanner.Move("试", List.of(blocked(1, 10)),
                Map.of(AttemptEnd.BLOCKED.name(), "没有"));
        assertThrows(IllegalArgumentException.class,
                () -> RecoveryPlanner.exact(Map.of("开始", List.of(missing)),
                        "开始", goal(900, 0, 0), 1000));
        var loop = new RecoveryPlanner.Move("试", List.of(blocked(1, 10)),
                Map.of(AttemptEnd.BLOCKED.name(), "开始"));
        assertThrows(IllegalArgumentException.class,
                () -> RecoveryPlanner.exact(Map.of("开始", List.of(loop)), "开始", goal(900, 0, 0), 1000));
        assertThrows(IllegalArgumentException.class, () -> RecoveryPlanner.exact(
                Map.of("开始", List.of(end("甲", 1), end("甲", 2))), "开始", goal(900, 0, 0), 1000));
    }

    @Test
    void 尾部按路径概率积分_死亡与未完成残余分别计入() {
        var loss = new CostAmount(20, 2, 1, 3, Map.of("minecraft:oak_log", 1.0));
        var died = new RecoveryPlanner.Path(.05, loss, AttemptEnd.DIED);
        var success = new RecoveryPlanner.Path(.95, CostAmount.time(20), AttemptEnd.DONE);
        var plan = RecoveryPlanner.assess(Map.of(), List.of(success, died), goal(900, 0, 0));
        assertEquals(.05, plan.died(), 1e-12);
        assertEquals(3098, goal(900, 0, 0).loss(died), 1e-9);
        assertEquals(1559, plan.tail(), 1e-9);
        assertThrows(IllegalArgumentException.class,
                () -> RecoveryPlanner.assess(Map.of(), List.of(died), goal(900, 0, 0)));
    }

    @Test
    void 同一受阻现场不能偷看已付损失来定补救办法() {
        // 先试再补救时，两种固定策略都要 105。若能偷看分支，轻损时冒险、重损时保守只需 100。
        var first = new RecoveryPlanner.Move("先试", List.of(blocked(.5, 0), blocked(.5, 100)),
                Map.of(AttemptEnd.BLOCKED.name(), "同一现场"));
        var gamble = new RecoveryPlanner.Move("冒险", List.of(done(.9, 0), done(.1, 100)), Map.of());
        var graph = Map.of("起点", List.of(first, end("直达", 102)),
                "同一现场", List.of(gamble, end("稳妥", 30)));
        var goal = goal(900, 0, .5);
        var exact = RecoveryPlanner.best(graph, "起点", goal, 1000);
        var bounded = RecoveryPlanner.bounded(graph, "起点", goal, 1000);
        assertEquals("直达", bounded.first());
        assertEquals(102, bounded.threshold(), 1e-9);
        assertEquals(exact.score(), bounded.score(), 1e-9);
    }

    @Test
    void 随机两层恢复图的阈值递推与完整枚举最优分数一致() {
        var rng = new Random(7321);
        for (int i = 0; i < 1000; i++) {
            double p = .01 + .98 * rng.nextDouble();
            double q = .01 + .98 * rng.nextDouble();
            var tryOnce = new RecoveryPlanner.Move("尝试", List.of(
                    done(p, 1 + rng.nextInt(150)), blocked(1 - p, rng.nextInt(180))),
                    Map.of(AttemptEnd.BLOCKED.name(), "补救"));
            var rescue = new RecoveryPlanner.Move("补救甲", List.of(
                    done(q, 1 + rng.nextInt(80)), blocked(1 - q, rng.nextInt(300))), Map.of());
            var graph = Map.of("开始", List.of(tryOnce, end("直接", 1 + rng.nextInt(400))),
                    "补救", List.of(rescue, end("补救乙", 1 + rng.nextInt(200))));
            var goal = new RecoveryPlanner.Goal(ResourcePrices.timeOnly(), rng.nextInt(800), 1800,
                    rng.nextInt(300), 3 * rng.nextDouble(), .99 * rng.nextDouble(), rng.nextDouble());
            var exact = RecoveryPlanner.best(graph, "开始", goal, 1000);
            var bounded = RecoveryPlanner.bounded(graph, "开始", goal, 1000);
            assertTrue(Double.isFinite(bounded.score()));
            assertEquals(exact.score(), bounded.score(), 1e-7);
        }
    }

    @Test
    void 非法分支概率与权重被拒绝() {
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryPlanner.Outcome(0, CostAmount.time(1), AttemptEnd.DONE));
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryPlanner.Outcome(.5, CostAmount.time(1), AttemptEnd.UNKNOWN));
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryPlanner.Move("试", List.of(done(.8, 1)), Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryPlanner.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, 1, 0));
    }

    @Test
    void 完整枚举的策略只按可见节点决定_同一失败节点不因隐藏已付分叉() {
        var attempt = new RecoveryPlanner.Move("试", List.of(blocked(.5, 10), blocked(.5, 90)),
                Map.of(AttemptEnd.BLOCKED.name(), "补救"));
        var choices = Map.of("开始", List.of(attempt),
                "补救", List.of(end("快", 5), end("稳", 9)));
        var plans = RecoveryPlanner.exact(choices, "开始", goal(900, 0, 0), 1000);
        assertTrue(plans.size() >= 2);
        for (var plan : plans) {
            assertEquals(Set.of("开始", "补救"), plan.policy().keySet(), "策略的键只有可见现场，没有隐藏已付状态");
            assertEquals("试", plan.policy().get("开始"));
        }
    }
}
