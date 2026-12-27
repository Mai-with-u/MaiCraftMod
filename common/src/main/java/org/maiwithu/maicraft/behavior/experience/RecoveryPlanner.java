// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 失败后的恢复策略搜索：小图完整枚举每套策略作为离线真值，大图按可达终态损失枚举阈值做有界递推。
 * 节点只放当时可观察的事实，同一可见现场用同一做法；分支保留时间、损耗与结局的联合关系，
 * 整条路径统一计算均值与最差尾部，预算耗尽时抛出信号让调用方保留原顺序。
 */
public final class RecoveryPlanner {

    /** 一个分支：发生概率、已付联合代价、可观察结局与用于区分后继的可见结果键。 */
    public record Outcome(double probability, CostAmount cost, AttemptEnd end, String visible) {
        public Outcome(double probability, CostAmount cost, AttemptEnd end) {
            this(probability, cost, end, end == null ? "" : end.name());
        }

        public Outcome {
            if (!Double.isFinite(probability) || probability <= 0) {
                throw new IllegalArgumentException("分支必须有正概率");
            }
            if (cost == null) throw new IllegalArgumentException("分支缺少代价");
            if (end == null || !end.resolved()) throw new IllegalArgumentException("分支必须有确定结局");
            visible = visible == null || visible.isBlank() ? end.name() : visible.strip();
        }
    }

    /** 一个现场状态里合法动作的清单；next 只按当时能看到的结局键指定后继，死亡不得自动续做。 */
    public record Move(String name, List<Outcome> outcomes, Map<String, String> next) {
        public Move {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("缺少做法名");
            outcomes = List.copyOf(outcomes);
            if (outcomes.isEmpty()) throw new IllegalArgumentException("动作至少要有一个分支");
            double mass = 0;
            for (Outcome outcome : outcomes) {
                if (outcome == null) throw new IllegalArgumentException("分支不能为空");
                mass += outcome.probability();
                if (outcome.end() == AttemptEnd.DIED && next != null && next.containsKey(outcome.visible())) {
                    throw new IllegalArgumentException("死亡独立结算，不能自动尝试后续动作");
                }
            }
            if (Math.abs(mass - 1) > 1e-9) throw new IllegalArgumentException("动作分支概率和应为一");
            next = next == null ? Map.of() : Map.copyOf(next);
        }
    }

    /** 一条完整互斥路径，已累计全部已付代价与终态。 */
    public record Path(double probability, CostAmount cost, AttemptEnd end) {
        public Path {
            if (!Double.isFinite(probability) || probability <= 0) {
                throw new IllegalArgumentException("路径概率必须为正");
            }
            if (cost == null || end == null) throw new IllegalArgumentException("路径缺少代价或结局");
        }
    }

    /** 评价口径：各资源补回价格、未完成或死亡残余损失、明确期限与迟到价格、尾部置信水平和风险权重。 */
    public record Goal(ResourcePrices prices, double unfinished, double death, double deadline,
                       double latePrice, double alpha, double risk) {
        public Goal {
            if (prices == null) throw new IllegalArgumentException("缺少资源价格");
            for (double value : new double[] {unfinished, death, deadline, latePrice, alpha, risk}) {
                if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("权重或期限非法");
            }
            if (alpha >= 1 || risk > 1) throw new IllegalArgumentException("风险参数非法");
        }

        public double loss(Path path) {
            double residual = switch (path.end()) {
                case DIED -> death;
                case DONE -> 0;
                default -> unfinished;
            };
            return path.cost().value(prices) + residual
                    + latePrice * Math.max(0, path.cost().ticks() - deadline);
        }
    }

    /** 一套策略的完整评价：同时报告成功机会、死亡和迟到风险、均值、尾部与综合评分。 */
    public record Plan(Map<String, String> policy, double mean, double tail, double score,
                       double success, double died, double late, List<Path> paths) {}

    /** 有界阈值递推只交出第一步及其阈值与全局评分；继续执行需保留同一阈值和累计代价。 */
    public record Pick(String first, double score, double threshold) {}

    /** 预算不足时整次退回现行排序，不能拿只枚举了队首几个方案的最小值冒充最优。 */
    public static final class BudgetExhausted extends RuntimeException {
        private static final long serialVersionUID = 1L;

        BudgetExhausted() {
            super("预算耗尽，保留原排序");
        }
    }

    private static final int MAX_DEPTH = 8;

    private RecoveryPlanner() {}

    /** 离线小图：稳定枚举完整策略，按评分升序返回全部方案。 */
    public static List<Plan> exact(Map<String, List<Move>> graph, String start, Goal goal, int budget) {
        if (graph == null || start == null || goal == null) throw new IllegalArgumentException("恢复图参数不全");
        var pending = new ArrayDeque<Map<String, Move>>();
        pending.add(Map.of());
        var plans = new ArrayList<Plan>();
        var work = new Budget(budget);
        while (!pending.isEmpty()) {
            var policy = pending.removeFirst();
            var paths = new ArrayList<Path>();
            String missing = expand(graph, start, policy, new HashSet<>(), 1, CostAmount.zero(), paths, work);
            if (missing != null) {
                List<Move> choices = requireMoves(graph, missing);
                Set<String> names = new HashSet<>();
                for (Move move : choices) {
                    work.spend();
                    if (!names.add(move.name())) throw new IllegalArgumentException("重复候选：" + move.name());
                    var next = new HashMap<>(policy);
                    next.put(missing, move);
                    pending.addLast(next);
                }
                continue;
            }
            Map<String, String> names = new HashMap<>();
            policy.forEach((node, move) -> names.put(node, move.name()));
            plans.add(assess(names, paths, goal));
        }
        plans.sort(Comparator.comparingDouble(Plan::score));
        return List.copyOf(plans);
    }

    /** 离线小图最优方案。 */
    public static Plan best(Map<String, List<Move>> graph, String start, Goal goal, int budget) {
        List<Plan> plans = exact(graph, start, goal, budget);
        if (plans.isEmpty()) throw new IllegalArgumentException("恢复图没有完整策略");
        return plans.getFirst();
    }

    /**
     * 有界递推：同一可见现场的已付损失唯一时，枚举所有可达终态损失作为阈值，
     * 每个阈值从末端向前求最优；超过预算立即停止，不能交出一个只算了一半的答案。
     */
    public static Pick bounded(Map<String, List<Move>> graph, String start, Goal goal, int budget) {
        if (graph == null || start == null || goal == null) throw new IllegalArgumentException("恢复图参数不全");
        var root = new State(start, CostAmount.zero());
        var search = new ThresholdSearch(graph, goal, budget);
        search.collect(root, new HashSet<>());
        // 同一现场能从不同损耗的路径到达时，逐条递推会偷看隐藏损耗，给同一现场挑两种做法。
        // 共用剩余预算枚举整套可见策略，资源不足时照常放弃整次重排。
        if (search.ambiguous) {
            Plan plan = best(graph, start, goal, search.work.left);
            return new Pick(plan.policy().get(start), plan.score(), threshold(plan, goal));
        }
        List<String> order = requireMoves(graph, start).stream().map(Move::name).toList();
        Pick best = null;
        for (double threshold : search.thresholds) {
            search.memo.clear();
            Pick pick = search.best(root, threshold);
            if (best == null || pick.score() < best.score()
                    || pick.score() == best.score()
                    && order.indexOf(pick.first()) < order.indexOf(best.first())) {
                best = pick;
            }
        }
        if (best == null) throw new IllegalArgumentException("恢复图没有可达终态");
        return best;
    }

    /** 最优策略的损失分位点就是尾部公式的一处最优阈值，包含未达成和迟到的代价。 */
    private static double threshold(Plan plan, Goal goal) {
        var ordered = plan.paths().stream().sorted(Comparator.comparingDouble(goal::loss)).toList();
        double mass = 0;
        for (Path path : ordered) {
            mass += path.probability();
            if (mass >= goal.alpha()) return goal.loss(path);
        }
        return goal.loss(ordered.getLast());
    }

    /** 对一组互斥路径求成功、死亡、迟到概率、均值、尾部均值与评分。 */
    public static Plan assess(Map<String, String> policy, List<Path> paths, Goal goal) {
        if (paths == null || paths.isEmpty()) throw new IllegalArgumentException("没有路径");
        double mass = 0;
        double mean = 0;
        double success = 0;
        double died = 0;
        double late = 0;
        for (Path path : paths) {
            if (path == null || !(path.probability() > 0)) throw new IllegalArgumentException("无效路径");
            mass += path.probability();
            mean += path.probability() * goal.loss(path);
            if (path.end() == AttemptEnd.DONE) success += path.probability();
            if (path.end() == AttemptEnd.DIED) died += path.probability();
            if (path.cost().ticks() > goal.deadline()) late += path.probability();
        }
        if (Math.abs(1 - mass) > 1e-9) throw new IllegalArgumentException("路径概率不守恒");
        double tail = CostView.tail(paths, Path::probability, goal::loss, goal.alpha());
        Map<String, String> copy = policy == null ? Map.of() : Map.copyOf(policy);
        return new Plan(copy, mean, tail, mean + goal.risk() * (tail - mean),
                success, died, late, List.copyOf(paths));
    }

    private static String expand(Map<String, List<Move>> graph, String state, Map<String, Move> policy,
                                 Set<String> onPath, double probability, CostAmount paid,
                                 List<Path> paths, Budget work) {
        work.spend();
        if (!onPath.add(state) || onPath.size() > MAX_DEPTH) {
            throw new IllegalArgumentException("有环或超出样例深度");
        }
        Move move = policy.get(state);
        if (move == null) return state;
        for (Outcome outcome : move.outcomes()) {
            work.spend();
            String follow = move.next().get(outcome.visible());
            double mass = probability * outcome.probability();
            CostAmount cost = paid.plus(outcome.cost());
            if (follow == null) {
                paths.add(new Path(mass, cost, outcome.end()));
            } else {
                String gap = expand(graph, follow, policy, onPath, mass, cost, paths, work);
                if (gap != null) return gap;
            }
        }
        onPath.remove(state);
        return null;
    }

    private static List<Move> requireMoves(Map<String, List<Move>> graph, String node) {
        List<Move> moves = graph.get(node);
        if (moves == null || moves.isEmpty()) throw new IllegalArgumentException("缺失状态：" + node);
        return moves;
    }

    private record State(String node, CostAmount paid) {}

    private static final class Budget {
        private int left;

        Budget(int left) {
            if (left < 0) throw new IllegalArgumentException("预算不能为负");
            this.left = left;
        }

        void spend() {
            if (--left < 0) throw new BudgetExhausted();
        }
    }

    private static final class ThresholdSearch {
        private final Map<String, List<Move>> graph;
        private final Goal goal;
        private final Set<Double> thresholds = new TreeSet<>();
        private final Map<String, CostAmount> seen = new HashMap<>();
        private boolean ambiguous;
        private final Map<State, Pick> memo = new HashMap<>();
        private final Budget work;

        ThresholdSearch(Map<String, List<Move>> graph, Goal goal, int budget) {
            this.graph = graph;
            this.goal = goal;
            this.work = new Budget(budget);
        }

        void collect(State state, Set<String> stack) {
            work.spend();
            if (!stack.add(state.node()) || stack.size() > MAX_DEPTH) {
                throw new IllegalArgumentException("有环或深度超限");
            }
            CostAmount prior = seen.putIfAbsent(state.node(), state.paid());
            if (prior != null && !prior.equals(state.paid())) ambiguous = true;
            if (prior == null) {
                for (Move move : requireMoves(graph, state.node())) {
                    for (Outcome outcome : move.outcomes()) {
                        work.spend();
                        CostAmount paid = state.paid().plus(outcome.cost());
                        String next = move.next().get(outcome.visible());
                        if (next == null) {
                            thresholds.add(goal.loss(new Path(1, paid, outcome.end())));
                        } else {
                            collect(new State(next, paid), stack);
                            if (ambiguous) return;
                        }
                    }
                }
            }
            stack.remove(state.node());
        }

        Pick best(State state, double threshold) {
            Pick found = memo.get(state);
            if (found != null) return found;
            Pick best = null;
            for (Move move : requireMoves(graph, state.node())) {
                double value = expectedValue(state, move, threshold);
                if (best == null || value < best.score()) {
                    best = new Pick(move.name(), value, threshold);
                }
            }
            if (best == null) throw new IllegalArgumentException("没有候选：" + state.node());
            memo.put(state, best);
            return best;
        }

        private double expectedValue(State state, Move move, double threshold) {
            double value = 0;
            for (Outcome outcome : move.outcomes()) {
                work.spend();
                CostAmount paid = state.paid().plus(outcome.cost());
                String next = move.next().get(outcome.visible());
                if (next == null) {
                    double loss = goal.loss(new Path(1, paid, outcome.end()));
                    double tail = threshold + Math.max(0, loss - threshold) / (1 - goal.alpha());
                    value += outcome.probability() * ((1 - goal.risk()) * loss + goal.risk() * tail);
                } else {
                    value += outcome.probability() * best(new State(next, paid), threshold).score();
                }
            }
            return value;
        }
    }
}
