// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import org.maiwithu.maicraft.kernel.task.TickContext;

import java.util.function.Function;

/**
 * 把一段要读写游戏状态的工作交给游戏主线程（客户端主线程或服务端主线程），
 * 在下一个游戏刻里做完，并把结果交回请求线程。
 *
 * <p>目标、控制循环与世界状态只在游戏主线程上读写；MCP 的请求线程不直接碰它们，
 * 否则 LLM 下达目标的那一刻可能正好撞上控制循环推进同一个目标。
 */
public interface GameThread {

    /**
     * 在游戏主线程上执行 {@code work} 并返回它的结果；{@code work} 抛出的异常原样抛回给调用方。
     *
     * @throws NotInWorld 角色不在世界里
     * @throws Busy       游戏主线程迟迟没有轮到这件工作（例如游戏卡住了）
     */
    <T> T call(Function<TickContext, T> work);

    /** 角色不在世界里：在主菜单、正在进入世界、服务端角色离线或已断线。 */
    final class NotInWorld extends RuntimeException {
        /** 默认离线提示文案，客户端无参构造沿用此文案以保持对外输出不变。 */
        public static final String DEFAULT_MESSAGE = "角色不在世界里";

        public NotInWorld() {
            super(DEFAULT_MESSAGE);
        }

        /** 携带明确在线态或原因的离线异常（例如服务端模式说明 offline / client_online / handing_over）。 */
        public NotInWorld(String message) {
            super(message == null || message.isBlank() ? DEFAULT_MESSAGE : message);
        }
    }

    /** 游戏主线程迟迟没有轮到这件工作。 */
    final class Busy extends RuntimeException {
        public Busy(String message) {
            super(message);
        }
    }
}
