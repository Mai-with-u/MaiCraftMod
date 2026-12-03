// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.result;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.result.Problem;

/** 问题没带建议时按种类给一句通用的下一步；带了建议照用。 */
class ProblemAdviceTest {
    @Test
    void 任务层写了建议就用它() {
        Problem problem = Problem.of(Problem.Kind.NEED_ITEM, "没有床", "带一张床来");
        assertEquals("带一张床来", ProblemAdvice.suggestionFor(problem));
    }

    @Test
    void 没写建议时每种问题都有一句下一步() {
        for (Problem.Kind kind : Problem.Kind.values()) {
            String advice = ProblemAdvice.suggestionFor(Problem.of(kind, "卡在哪"));
            assertFalse(advice.isBlank(), kind.name());
        }
        // 小模型最容易卡的两种：卡住了要换办法，不支持要说清不是 MCP 坏了。
        assertTrue(ProblemAdvice.suggestionFor(Problem.of(Problem.Kind.STUCK, "一分钟没进展")).contains("换"));
        assertTrue(ProblemAdvice.suggestionFor(Problem.of(Problem.Kind.UNSUPPORTED, "没装")).contains("不是 MCP 坏了"));
        // 时机没到指到不占身体的计时，不让角色站着干等。
        assertTrue(ProblemAdvice.suggestionFor(Problem.of(Problem.Kind.WRONG_TIME, "白天睡不了")).contains("timer"));
        // 到不了的建议分两截：先靠近；许可还没放宽才要求放宽，已放宽的不重复要求。
        String unreachable = ProblemAdvice.suggestionFor(Problem.of(Problem.Kind.UNREACHABLE, "没有能靠近目标的站位"));
        assertTrue(unreachable.contains("先 travel"), unreachable);
        assertTrue(unreachable.contains("还没放宽 change_blocks"), unreachable);
    }
}
