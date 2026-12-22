// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotWorldStoreSequence.EventJournalLifecycle;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotWorldStoreSequence.StoreLifecycle;

/**
 * 服务端世界落盘顺序锁定测试：把交接落盘、重进刷入、作用域释放与停服收尾的每一步顺序钉住，
 * 谁挪动一步、漏掉一步，测试就红。每步用只记名字的替身，替身不做任何实际落盘。
 */
class ServerBotCloseOrderTest {

    private static final UUID BOT_UUID = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID OTHER_UUID = UUID.fromString("11111111-2222-4333-8444-555555555555");

    /** 把每一步的名字按调用先后记下来，断言时与钉住的顺序逐字比对。 */
    private static final class CallLog {
        final List<String> calls = new ArrayList<>();

        Runnable step(String name) {
            return () -> calls.add(name);
        }

        LongConsumer stepAt(long ignoredMillis, String name) {
            return ignored -> calls.add(name);
        }

        StoreLifecycle store(String name) {
            return new StoreLifecycle() {
                @Override public void reload() { calls.add(name + ".刷入"); }
                @Override public void flush() { calls.add(name + ".落盘"); }
                @Override public void close() { calls.add(name + ".释放"); }
            };
        }

        EventJournalLifecycle journal(String name) {
            return new EventJournalLifecycle() {
                @Override public void flush() { calls.add(name + ".落盘"); }
                @Override public void wakeReaders() { calls.add(name + ".叫醒读者"); }
                @Override public void close() { calls.add(name + ".释放"); }
            };
        }

        String joined() {
            return String.join(" → ", calls);
        }
    }

    private static ServerBotWorldStoreSequence sequence(CallLog log) {
        return new ServerBotWorldStoreSequence(
                log.store("世界记忆"), log.store("目标运行"), log.store("决策经验"), log.step("预留.刷入"),
                log.step("吃亏方块.重读"), log.step("区域快照.刷新"),
                log.stepAt(0, "家快照.刷新"), log.stepAt(0, "保护快照.刷新"),
                log.step("核对权威版本号"), log.step("事件镜像.同步"),
                log.step("任务事件.叫醒读者"), log.step("聊天事件.叫醒读者"),
                log.journal("角色事件日志"), log.journal("聊天事件日志"),
                log.step("寻路算路池.释放"), log.step("方块扫描.清空"),
                log.step("设计库.释放"), log.step("状态库.释放"));
    }

    @Test
    void 交接离场按先刷库再核对权威最后叫醒读者的顺序落盘() {
        CallLog log = new CallLog();
        sequence(log).flushForHandover();
        assertEquals("""
                世界记忆.落盘 → 目标运行.落盘 → 决策经验.落盘 → 核对权威版本号 → 事件镜像.同步 → 角色事件日志.落盘 → \
                聊天事件日志.落盘 → 任务事件.叫醒读者 → 聊天事件.叫醒读者 → 角色事件日志.叫醒读者 → 聊天事件日志.叫醒读者""",
                log.joined());
    }

    @Test
    void 重进世界按序刷回世界记忆目标运行预留吃亏方块与保护快照() {
        CallLog log = new CallLog();
        sequence(log).reloadFromAuthority();
        assertEquals("""
                世界记忆.刷入 → 目标运行.刷入 → 决策经验.刷入 → 预留.刷入 → 吃亏方块.重读 → 区域快照.刷新 → \
                家快照.刷新 → 保护快照.刷新""", log.joined());
    }

    @Test
    void 运行现场关闭按序释放世界记忆目标运行聊天日志寻路池与文档库() {
        CallLog log = new CallLog();
        sequence(log).closeAll();
        assertEquals("""
                世界记忆.释放 → 目标运行.释放 → 决策经验.释放 → 聊天事件日志.释放 → 寻路算路池.释放 → 方块扫描.清空 → \
                设计库.释放 → 状态库.释放""", log.joined());
    }

    @Test
    void 角色从未进过世界时离线每刻只同步事件镜像不落盘世界状态() {
        CallLog log = new CallLog();
        sequence(log).syncJournals();
        assertEquals("事件镜像.同步", log.joined());
    }

    @Test
    void 停服收尾按会话关作用域下线角色摘钩子关服务关日志关库的顺序走且只走选中的下线分支() {
        CallLog log = new CallLog();
        ServerBotRuntime.runShutdownSteps(true, new ServerBotRuntime.ShutdownSteps(
                log.step("会话收尾"), log.step("关世界作用域"),
                log.step("全量下线并注销"), log.step("仅本现场休眠"),
                log.step("摘宿主钩子"), log.step("关HTTP"), log.step("关事件日志"), log.step("关自建库")));
        assertEquals("""
                会话收尾 → 关世界作用域 → 全量下线并注销 → 摘宿主钩子 → 关HTTP → 关事件日志 → 关自建库""",
                log.joined());
    }

    @Test
    void 停服局部释放时只休眠本现场配置的角色不拆共享登记() {
        CallLog log = new CallLog();
        ServerBotRuntime.runShutdownSteps(false, new ServerBotRuntime.ShutdownSteps(
                log.step("会话收尾"), log.step("关世界作用域"),
                log.step("全量下线并注销"), log.step("仅本现场休眠"),
                log.step("摘宿主钩子"), log.step("关HTTP"), log.step("关事件日志"), log.step("关自建库")));
        assertTrue(log.calls.contains("仅本现场休眠"), "局部释放应只休眠本现场角色");
        assertTrue(!log.calls.contains("全量下线并注销"), "局部释放不应全量下线");
    }

    /** 建一个全替身的会话进出类：离场收尾的每一步按调用先后记名，落盘顺序记进同一个日志。 */
    private static ServerBotWorldSession session(CallLog log, Optional<UUID> configured) {
        ServerBotWorldStoreSequence storeSequence = sequence(log);
        return new ServerBotWorldSession(
                () -> configured, new ServerBotPlayerInput(() -> null, () -> 0L),
                new ServerBotInteractionSender(new ServerBotMenuActions()), new ServerBotMenuActions(),
                log.step("待通知.冲掉"), log.step("目标.退出世界"), log.step("目标.进入世界"),
                storeSequence::reloadFromAuthority, storeSequence::flushForHandover, storeSequence::syncJournals,
                log.step("战斗记忆.清空"), log.step("陪练.结束"), log.step("感知.忘掉"), log.step("计时器.清空"),
                log.step("输入.全部松开"),
                reason -> log.calls.add("交互边界.收回"), reason -> log.calls.add("菜单边界.收回"));
    }

    @Test
    void 交接离场先收会话再按序落盘() {
        CallLog log = new CallLog();
        // 这里是还没进过世界的会话，所以没有「目标.退出世界」一步；进过世界的离场会在待通知之后多这一步（会话类 detach 里逐字保留）。
        session(log, Optional.of(BOT_UUID)).detach("交接测试");
        assertEquals("""
                待通知.冲掉 → 战斗记忆.清空 → 陪练.结束 → 感知.忘掉 → 计时器.清空 → 输入.全部松开 → \
                交互边界.收回 → 菜单边界.收回 → 世界记忆.落盘 → 目标运行.落盘 → 决策经验.落盘 → 核对权威版本号 → 事件镜像.同步 → \
                角色事件日志.落盘 → 聊天事件日志.落盘 → 任务事件.叫醒读者 → 聊天事件.叫醒读者 → \
                角色事件日志.叫醒读者 → 聊天事件日志.叫醒读者""", log.joined());
    }

    @Test
    void 交接钩子只对本服配置的那个角色生效() {
        CallLog log = new CallLog();
        session(log, Optional.of(BOT_UUID)).onBotDetaching(OTHER_UUID, "交接测试");
        assertTrue(log.calls.isEmpty(), "别人的角色上下线不该触发本现场的离场收尾");
    }

    @Test
    void 离线每刻进过世界走完整离场没进过世界只同步镜像() {
        CallLog log = new CallLog();
        session(log, Optional.of(BOT_UUID)).detachIfEntered("离线测试");
        assertEquals("事件镜像.同步", log.joined());
    }
}
