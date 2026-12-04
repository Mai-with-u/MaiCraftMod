// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.Optional;
import java.util.function.Function;

/**
 * 停用答案：联动模组停用或接口对不上时，一个二级接口方法交给调用方的那个值。
 * 每个二级接口方法在自己的转发处声明停用后答什么，不再各自写 catch 决定。
 * 四种固定写法：
 * 空（{@link #empty}，可空读回答说没有）、未知（{@link #unknown}，读不出时给占位说法，不冒充真实值）、
 * 原值（{@link #constant}，给一个与模组开不开无关的固定默认值）、
 * 不支持（{@link #unsupported}，把原因包成调用方要的回答，动作类接口答"第一刻按不支持收场"）。
 * 模组装错版本不是程序错误，不能让调用方的任务以内部错误收场。
 */
final class UnavailableAnswer<T> {

    /** 按原因给出答案：停用时原因是停用原因的标准说法，对不上时是对不上环节自己的说明。 */
    private final Function<String, ? extends T> answer;

    private UnavailableAnswer(Function<String, ? extends T> answer) {
        this.answer = answer;
    }

    /** 空：可空读回答说没有。 */
    static <E> UnavailableAnswer<Optional<E>> empty() {
        return constant(Optional.empty());
    }

    /** 未知：给一句占位说法，写明是读不出来。 */
    static UnavailableAnswer<String> unknown(String placeholder) {
        return constant(placeholder);
    }

    /** 原值：给一个固定的默认值（上限、false、空集合一类）。 */
    static <T> UnavailableAnswer<T> constant(T value) {
        return new UnavailableAnswer<>(why -> value);
    }

    /** 不支持：把原因（停用原因，或接口对不上的说明）包成调用方要的回答。 */
    static <T> UnavailableAnswer<T> unsupported(Function<String, ? extends T> asUnsupported) {
        return new UnavailableAnswer<>(asUnsupported);
    }

    /** 停用时的答案，原因取停用原因的标准说法。 */
    T whenDisabled(CompatModule module) {
        return answer.apply(DegradedAnswer.reason(module));
    }

    /** 接口对不上时的答案，原因取对不上环节自己的说明。 */
    T whenMismatched(ModApiMismatch broken) {
        return answer.apply(broken.getMessage());
    }
}
