// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.GameRules;

/**
 * 死亡不掉落（keepInventory）这条游戏规则读出来是什么。
 *
 * <p>原版不把这条规则同步给客户端：本机跑着集成服务端（单人世界、开局域网的主机）时自己读，
 * 读要在服务端线程上做：这一刻交出去，回来之前答"正在读"，读到后记几秒再重读，规则很少改，不必每刻都问。
 * 连别人的服务器时由服务端 MaiCraft 报：握手时报一次，服主中途改了再推；纯服务端模式直接读服务端规则。
 */
public final class KeepInventoryRule {

    /** 读到的样子。 */
    public enum Reading {
        /** 开着：死了身上的东西不掉。 */
        ON,
        /** 关着：死了东西掉在原地。 */
        OFF,
        /** 已经交给服务端线程去读，还没回来。 */
        READING,
        /** 连的是别人的服务器，服务端没报（旧版服务端、还没握好手），客户端读不到这条规则。 */
        UNREADABLE
    }

    /** 读到的值记多久再重读（毫秒）：有人改了规则，几秒后就能看到。 */
    private static final long REFRESH_MILLIS = 5_000;

    /** 纯服务端模式直接读取服务端游戏规则，不触碰任何仅客户端类型。 */
    private final boolean serverDirect;
    /** 客户端单人世界惰性读取端；纯服务端模式恒为 null。 */
    private final ClientIntegratedReader clientReader;
    /** 服务端报告或直接读取的死亡不掉落值；读不到时返回 null。 */
    private final Supplier<Boolean> reportedByServer;

    /** 只读本机集成服务端：连别人的服务器一律读不到。 */
    public KeepInventoryRule() {
        this(() -> null);
    }

    /** @param reportedByServer 服务端 MaiCraft 报的死亡不掉落（握手时报、改了再推）；没报为 null */
    public KeepInventoryRule(Supplier<Boolean> reportedByServer) {
        this(false, reportedByServer);
    }

    /** 纯服务端模式专用构造：直接读取服务端权威规则，绝不加载客户端类。 */
    public static KeepInventoryRule forServer(Supplier<Boolean> ruleReader) {
        return new KeepInventoryRule(true, ruleReader);
    }

    private KeepInventoryRule(boolean serverDirect, Supplier<Boolean> reportedByServer) {
        this.serverDirect = serverDirect;
        this.reportedByServer = Objects.requireNonNull(reportedByServer, "reportedByServer");
        this.clientReader = serverDirect ? null : new ClientIntegratedReader();
    }

    /** 此刻读到的样子；客户端在客户端线程调用，纯服务端在服务端线程直接读规则。 */
    public Reading read() {
        if (serverDirect) {
            return fromServer(reportedByServer.get());
        }
        return clientReader.read(reportedByServer);
    }

    /** 连别人的服务器或纯服务端模式按值答：开着、关着照答，没读到返回 UNREADABLE。 */
    static Reading fromServer(Boolean reported) {
        if (reported == null) return Reading.UNREADABLE;
        return reported ? Reading.ON : Reading.OFF;
    }

    /** 惰性隔离客户端单人集成服务端读取，防止专用服加载 {@code net.minecraft.client.*} 类。 */
    private static final class ClientIntegratedReader {
        private IntegratedServer readFrom;
        private CompletableFuture<Boolean> pending;
        private Boolean known;
        private long readAtMillis;

        private Reading read(Supplier<Boolean> reportedByServer) {
            IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server == null) {
                forget(null);
                return fromServer(reportedByServer.get());
            }
            if (server != readFrom) forget(server);
            long now = System.currentTimeMillis();
            settle(now);
            // 还没读过或读到的太旧：交给服务端线程读一次，回来之前照旧答上次读到的（第一次答"正在读"）。
            if (pending == null && (known == null || now - readAtMillis >= REFRESH_MILLIS)) {
                pending = server.submit(() -> server.getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY));
            }
            if (known == null) return Reading.READING;
            return known ? Reading.ON : Reading.OFF;
        }

        // 服务端线程读回来了就记下；读的时候出错（服务端正在关）当没读到，下次再读。
        private void settle(long now) {
            if (pending == null || !pending.isDone()) return;
            try {
                known = pending.join();
                readAtMillis = now;
            } catch (RuntimeException failed) {
                known = null;
            }
            pending = null;
        }

        // 换了世界或连到别人的服务器：上一个世界读到的值不能拿来用。
        private void forget(IntegratedServer server) {
            readFrom = server;
            pending = null;
            known = null;
            readAtMillis = 0;
        }
    }
}
