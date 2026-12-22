// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.UnreachablePlaces;
import org.maiwithu.maicraft.kernel.result.Problem;

/** 这次拿东西失败后该换哪条路、向外层转述什么。换任务就清空，不能凭旧经历排除可行来源。 */
final class AcquisitionFailures {
    /** 这次办砸过或白跑过、不再回头的来源；报价再好也不选，免得在同一个地方撞两次。 */
    final Set<String> excluded = new HashSet<>();
    /** 来源连着几次只坏在现场几处、一件没拿到；拿到过东西就清零。 */
    final Map<String, Integer> spotFailures = new HashMap<>();
    final List<String> deadEnds = new ArrayList<>();
    /** 备料时里层没拿到的经过：里层只给一句结论，经过收在这里，到这一场讲给人听时摊平讲一次。 */
    final List<Shortage> causes = new ArrayList<>();
    /** 只在最外层用：这一次拿东西里问遍各来源都没拿到的东西，按物品写法记，连同当时的经过。 */
    final Map<String, Shortage> unobtainable = new HashMap<>();
    Shortage shortage;

    /** 备料前先核对这一场是不是已经问遍、转了圈或超过深度；返回非空时这一场当场按拿不到收场。 */
    Problem chainRefusal(ItemRequest request, List<String> active, Shortage known, int depth, int maxDepth) {
        String key = request.wanted().specifier();
        if (known != null) {
            shortage = known;
            return Problem.of(Problem.Kind.NEED_ITEM, "还要" + request.count() + "个" + request.wanted().describe()
                    + "（" + request.purpose() + "），这一次前面已经问遍各来源，没拿到");
        }
        if (active.contains(key)) {
            return Problem.of(Problem.Kind.NEED_ITEM, "备料转了圈：" + request.purpose() + "需要"
                    + request.wanted().describe() + "，而它又要回到自己头上，不再往下试");
        }
        if (depth >= maxDepth) {
            return Problem.of(Problem.Kind.NEED_ITEM, "备料已经递归了 " + depth + " 层，还要为"
                    + request.purpose() + "再去弄" + request.wanted().describe() + "，层数太深不再往下试");
        }
        return null;
    }

    /** 确认没货就只划掉这一处，连续多处都没拿到才换来源。 */
    void failedAt(SourceQuote.Offer offer, boolean onlySpots, int first) {
        if (onlySpots && first == 0) excluded.add(QuoteRound.offerKey(offer));
        if (!onlySpots || spotFailures.merge(offer.source(), 1, Integer::sum) >= ItemAcquisition.MAX_SPOT_FAILURES) {
            excluded.add(offer.source());
        }
    }

    // 路都走完了：按卡住的原因挑问题种类——全是许可挡路就交许可问题，否则如实说缺什么。
    Problem noWayProblem(List<SourceQuote> refusals, ItemRequest request, ItemAcquisition.Scope scope,
            int missing, AcquisitionFailures outer, UnreachablePlaces unreachable) {
        List<String> approvalMessages = refusals.stream()
                .filter(SourceQuote.NeedsApproval.class::isInstance)
                .map(quote -> ((SourceQuote.NeedsApproval) quote).problem().message())
                .toList();
        if (!approvalMessages.isEmpty()) {
            return Problem.of(Problem.Kind.NEED_APPROVAL, approvalMessages.getFirst(),
                    "放宽对应的许可，或指一个可以用的来源");
        }
        // 这一次里问遍了都没拿到，记在最外层：换一种做法又要到它时不再问一遍。
        String key = request.wanted().specifier();
        shortage = new Shortage(key, request.wanted().describe(), missing, request.purpose(),
                Shortage.reasons(refusals, deadEnds), causes);
        outer.unobtainable.put(key, shortage);
        // 走不到跟前的地方只由最外层说一次，备料的里层不重复。
        String message = shortage.message(outer == this ? unreachable.lines() : List.of());
        // 指定了途径（例如只从 ME 网络取）时如实说只走了这几条：没有现货不等于做不出来，
        // 实机用 via=ae2 试探"有没有铁粒"得到"没有"，其实网络里的铁块合成下去就有。
        String suggestion = scope.vias().isEmpty() || outer != this ? null
                : "这次只走了 " + String.join("、", scope.vias()) + "；不指定 via 再下达一次，会试合成、烧炼等别的途径（例如用网络里的整块拆出来）";
        return Problem.of(Problem.Kind.NEED_ITEM, message, suggestion);
    }
}
