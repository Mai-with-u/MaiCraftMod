// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 停用答案的四种形态：模组停用后不碰模组直接交声明的那个答案，读到接口对不上也交同一个答案；
 * 不支持形态带原因，停用时给停用原因的标准说法，对不上时给对不上环节自己的说明。
 */
class UnavailableAnswerTest {

    private static CompatModule module() {
        return new CompatModule("testmod", "测试模组") {
            @Override public void contribute(CompatRegistry registry) {
            }
        };
    }

    private static void disable(CompatModule module) {
        assertThrows(ModApiMismatch.class, () -> module.call("触发停用", () -> {
            throw new NoSuchMethodError("test.missingMethod");
        }));
    }

    private static final String DISABLED_REASON =
            "测试模组的联动已停用：触发停用时模组的类或方法对不上：java.lang.NoSuchMethodError: test.missingMethod";

    @Test
    void 模组还开着就照常读且只读一次() {
        CompatModule module = module();
        AtomicInteger reads = new AtomicInteger();
        String answer = DegradedAnswer.ask(module, () -> {
            reads.incrementAndGet();
            return "读到的东西";
        }, UnavailableAnswer.constant("用不了"));
        assertEquals("读到的东西", answer);
        assertEquals(1, reads.get());
    }

    @Test
    void 空形态停用与对不上都答没有() {
        CompatModule module = module();
        assertEquals(Optional.of("有"), DegradedAnswer.ask(module, () -> Optional.of("有"), UnavailableAnswer.<String>empty()));
        disable(module);
        assertTrue(DegradedAnswer.ask(module, () -> Optional.of("不该给"), UnavailableAnswer.<String>empty()).isEmpty());
    }

    @Test
    void 原值形态停用后不碰模组直接给固定值() {
        CompatModule module = module();
        disable(module);
        AtomicInteger reads = new AtomicInteger();
        int answer = DegradedAnswer.ask(module, () -> {
            reads.incrementAndGet();
            return 1;
        }, UnavailableAnswer.constant(Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, answer);
        assertEquals(0, reads.get(), "停用后不能再碰模组");
    }

    @Test
    void 未知形态停用与对不上都给同一句占位说法() {
        CompatModule module = module();
        assertEquals("真名", DegradedAnswer.ask(module, () -> "真名", UnavailableAnswer.unknown("（读不出名字）")));
        assertEquals("（读不出名字）", DegradedAnswer.ask(module, () -> {
            throw new ModApiMismatch("读名字时对不上");
        }, UnavailableAnswer.unknown("（读不出名字）")));
        disable(module);
        assertEquals("（读不出名字）", DegradedAnswer.ask(module, () -> "不该给", UnavailableAnswer.unknown("（读不出名字）")));
    }

    @Test
    void 不支持形态停用时给停用原因_对不上时给对不上的说明() {
        CompatModule module = module();
        Problem mismatch = DegradedAnswer.ask(module, () -> {
            throw new ModApiMismatch("读名字时模组的类或方法对不上");
        }, UnavailableAnswer.unsupported(why -> Optional.of(Problem.of(Problem.Kind.UNSUPPORTED, why, null))))
                .orElseThrow();
        assertEquals("读名字时模组的类或方法对不上", mismatch.message());

        disable(module);
        Problem disabled = DegradedAnswer.ask(module, () -> Optional.<Problem>empty(),
                UnavailableAnswer.unsupported(why -> Optional.of(Problem.of(Problem.Kind.UNSUPPORTED, why, null))))
                .orElseThrow();
        assertEquals(DISABLED_REASON, disabled.message());
    }

    @Test
    void 不支持形态可以包成一个动作的回答() {
        CompatModule module = module();
        String answer = DegradedAnswer.ask(module, () -> "读到的话", UnavailableAnswer.unsupported(why -> "答不出：" + why));
        assertEquals("读到的话", answer);
        disable(module);
        assertEquals("答不出：" + DISABLED_REASON,
                DegradedAnswer.ask(module, () -> "不该给", UnavailableAnswer.unsupported(why -> "答不出：" + why)));
    }
}
