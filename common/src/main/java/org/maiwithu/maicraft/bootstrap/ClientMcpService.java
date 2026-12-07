// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.io.IOException;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.mcp.skill.SkillLibrary;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.transport.EmbeddedMcpService;
import org.maiwithu.maicraft.mcp.transport.McpConfig;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客户端内嵌 MCP 服务的生命周期：按合成配置启动、运行期搬移监听端口（失败回退原端口）、停服关闭。
 * 工具分发器与技能库由总装建好传入，启动与搬移共用同一份，搬移只变监听端口、不断语义任务；
 * 启动与搬移都在客户端主线程执行，面板经 {@code current()} 与 {@code startFailure()} 读到的就是此刻现场。
 */
final class ClientMcpService {
    private static final Logger LOG = LoggerFactory.getLogger(ClientMcpService.class);

    private McpConfig config;
    private ToolDispatcher tools;
    private SkillLibrary skills;
    private EmbeddedMcpService service;
    /** 启动或搬移失败的结论句；正常监听时为 null，调试面板照实显示。 */
    private String startFailure;

    /** 记下启动参数与配置文件合成的端口配置，供启动使用。 */
    void configure(McpConfig config) {
        this.config = config;
    }

    /** 开放服务：端口被占自动让行；起不来只记原因不挡客户端启动，面板如实显示"没在监听"。 */
    void start(ToolDispatcher tools, SkillLibrary skills) {
        this.tools = tools;
        this.skills = skills;
        try {
            service = EmbeddedMcpService.startWithFallback(config, 2, tools, skills);
            LOG.info("{} MCP 服务已启动（端口 {}；五个工具与 {} 项技能都已接上）",
                    ModIdentity.NAME, service.port(), skills.catalog().size());
        } catch (IOException exception) {
            LOG.error("{} MCP 服务启动失败", ModIdentity.NAME, exception);
            startFailure = exception.getMessage() == null
                    ? exception.getClass().getSimpleName() : exception.getMessage();
        }
    }

    /**
     * 把监听端口搬到新值：停旧（断开全部宿主会话与在途请求）→ 按请求端口起新（沿用启动时的被占让行）
     * → 失败用原端口重启回场。指定端口非法时在动现服务之前就拒绝。
     */
    ListeningSocketSwitchResult switchTo(int socketNumber) {
        int previous = service != null && service.isRunning() ? service.port() : -1;
        if (socketNumber < 0 || socketNumber > 65_535) {
            return ListeningSocketSwitchResult.rejected(socketNumber, previous, "端口要在 0 到 65535 之间");
        }
        if (socketNumber == previous) {
            return ListeningSocketSwitchResult.unchanged(socketNumber, previous);
        }
        stopListening();
        service = null;
        try {
            service = EmbeddedMcpService.startWithFallback(McpConfig.local(socketNumber), 2, tools, skills);
            startFailure = null;
            LOG.info("{} MCP 服务已搬到端口 {}（原端口 {}）", ModIdentity.NAME, service.port(), previous);
            return ListeningSocketSwitchResult.moved(socketNumber, previous, service.port());
        } catch (IOException | RuntimeException failure) {
            String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            LOG.error("{} MCP 服务搬到端口 {} 失败（原端口 {}）", ModIdentity.NAME, socketNumber, previous, failure);
            return restorePrevious(socketNumber, previous, reason);
        }
    }

    // 搬移失败后的回退：原来有监听就试着恢复它；恢复也失败就如实交出无监听的现场。
    private ListeningSocketSwitchResult restorePrevious(int requested, int previous, String reason) {
        if (previous < 0) {
            return ListeningSocketSwitchResult.failed(requested, previous, -1, reason);
        }
        try {
            service = EmbeddedMcpService.startWithFallback(McpConfig.local(previous), 2, tools, skills);
            startFailure = null;
            LOG.info("{} MCP 服务已恢复监听原端口 {}", ModIdentity.NAME, previous);
            return ListeningSocketSwitchResult.failed(requested, previous, previous, reason);
        } catch (IOException | RuntimeException restoreFailure) {
            String restoreReason = restoreFailure.getMessage() == null
                    ? restoreFailure.getClass().getSimpleName() : restoreFailure.getMessage();
            LOG.error("{} MCP 服务恢复原端口 {} 也失败，当前无监听", ModIdentity.NAME, previous, restoreFailure);
            startFailure = "端口 " + previous + " 恢复也失败：" + restoreReason;
            return ListeningSocketSwitchResult.failed(requested, previous, -1,
                    reason + "；恢复原端口也失败（" + restoreReason + "）");
        }
    }

    /** 客户端退出时关闭监听。 */
    void stop() {
        stopListening();
    }

    // stop(0) 不等在途请求就断连接，先于起新调用正好把旧端口让出来。
    private void stopListening() {
        if (service != null) service.stop();
    }

    /** 当前监听中的服务；没在监听时为 null。调试面板每刻现取，搬移后下一刻就显示新端口。 */
    @Nullable EmbeddedMcpService current() {
        return service;
    }

    /** 启动或搬移失败的结论句；正常监听时为 null。 */
    @Nullable String startFailure() {
        return startFailure;
    }
}
