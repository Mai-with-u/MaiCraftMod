// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/**
 * 按服务器实例登记与查询 {@link ServerBotRoster} 的独立登记点。
 *
 * <p>服务端登录交接 Mixin 没有构造注入路径，只能通过当前 {@link MinecraftServer} 查找本服的在线态协调器；
 * 每个服务器实例互相独立，停服卸载后不跨存档残留。
 */
public final class ServerBotServices {
    private static final Map<MinecraftServer, ServerBotRoster> ATTACHED =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private ServerBotServices() {}

    /** 尚未登记时按给定工厂创建并登记协调器；同一服务器重复调用保持既有实例。 */
    public static ServerBotRoster attachIfAbsent(MinecraftServer server, Supplier<ServerBotRoster> factory) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(factory, "factory");
        return ATTACHED.computeIfAbsent(server, ignored -> Objects.requireNonNull(factory.get(), "roster"));
    }

    /** 直接登记或替换指定服务器的协调器（供启动组装与游戏内测试使用）。 */
    public static void attach(MinecraftServer server, ServerBotRoster roster) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(roster, "roster");
        ATTACHED.put(server, roster);
    }

    /** 停服或测试结束时注销该服务器的登记项。 */
    public static @Nullable ServerBotRoster detach(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        return ATTACHED.remove(server);
    }

    /** 查询该服务器当前登记的服务端角色协调器；尚未登记时返回 null。 */
    public static @Nullable ServerBotRoster roster(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        return ATTACHED.get(server);
    }
}
