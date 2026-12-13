// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.mcp.tool.ErrorCode;
import org.maiwithu.maicraft.mcp.tool.McpTool;
import org.maiwithu.maicraft.mcp.tool.ToolCatalog;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.tool.ToolReply;

/**
 * 服务端 MCP 工具动态转发接口：允许在已启动的内嵌 HTTP 服务运行期间按需挂接或替换底层
 * {@link ToolDispatcher}，并在每次工具调用进入时统一回调活动计时口以刷新空闲自动休眠倒计时。
 */
public final class ServerBotToolRelay {
    private final AtomicReference<@Nullable ToolDispatcher> delegate = new AtomicReference<>();
    private final Runnable onActivity;
    private final ToolDispatcher dispatcher;

    /** 构造动态转发器；每次工具调用前触发 {@code onActivity}。 */
    public ServerBotToolRelay(Runnable onActivity) {
        this.onActivity = Objects.requireNonNull(onActivity, "onActivity");
        List<McpTool> proxies = new ArrayList<>(ToolCatalog.NAMES.size());
        for (String name : ToolCatalog.NAMES) {
            proxies.add(new RelayTool(name));
        }
        this.dispatcher = new ToolDispatcher(proxies);
    }

    /** 挂接或替换实际执行工具的分发器；传入 null 表示解绑回尚未就绪状态。 */
    public void attach(@Nullable ToolDispatcher next) {
        delegate.set(next);
    }

    /** 当前是否已挂接底层工具分发器。 */
    public boolean isAttached() {
        return delegate.get() != null;
    }

    /** 供内嵌 MCP 服务持有的稳定分发器实例。 */
    public ToolDispatcher dispatcher() {
        return dispatcher;
    }

    private final class RelayTool implements McpTool {
        private final String toolName;

        private RelayTool(String toolName) {
            this.toolName = toolName;
        }

        @Override public String name() {
            return toolName;
        }

        @Override public JsonObject call(JsonObject arguments) {
            return answer(arguments).reply();
        }

        @Override public ToolReply.WithImages answer(JsonObject arguments) {
            // 每次工具调用进入即刷新服务端角色的最近活动时间，防止正常干活期间误触发空闲自动休眠。
            onActivity.run();
            ToolDispatcher current = delegate.get();
            if (current == null || !current.has(toolName)) {
                return ToolReply.WithImages.of(ToolReply.error(
                        ErrorCode.UNAVAILABLE, "服务端 MCP 工具 " + toolName + " 尚未接入"));
            }
            return current.answer(toolName, arguments == null ? new JsonObject() : arguments);
        }
    }
}
