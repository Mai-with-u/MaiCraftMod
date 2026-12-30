// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.serverlink.DirectServerReads;
import org.maiwithu.maicraft.server.ServerOperationRegistry;

/**
 * 纯服务端安全联动清单与进程内直通只读入口的离线核对单测：
 * 验证 {@code ServerBotCompatCatalog} 登记了全部 12 项服务端安全模组且绝不含任何纯客户端模组，
 * 并验证 {@link ServerBotAbilities#directServerReads} 在离线、无操作表与修改型操作场景下的安全约束。
 */
class ServerBotCompatAndDirectReadsTest {

    private static final Path CATALOG_FILE = Path.of(
            "..", "neoforge", "src", "main", "java", "org", "maiwithu", "maicraft",
            "neoforge", "compat", "ServerBotCompatCatalog.java").toAbsolutePath().normalize();

    private static final Set<String> EXPECTED_SAFE_COMPATS = Set.of(
            "ImmersivePortalsCompat",
            "BackpackCompat",
            "Ae2Compat",
            "CreateCompat",
            "MekanismCompat",
            "TouhouLittleMaidCompat",
            "FarmersDelightCompat",
            "AppMekCompat",
            "AdvancedAeCompat",
            "EnderIOCompat",
            "ExtendedAeCompat",
            "FtbQuestsCompat");

    private static final List<String> FORBIDDEN_CLIENT_TOKENS = List.of(
            "EmiCompat",
            "JeiCompat",
            "PonderCompat",
            "UltimineCompat",
            "CreateJetpackCompat",
            "SableCompat",
            "SimulatedCompat",
            "FlightControlCompat",
            "FtbQuestsClientReads",
            "FtbQuestsClientSends",
            "neoforge.compat.emi.",
            "neoforge.compat.jei.",
            "neoforge.compat.ponder.",
            "neoforge.compat.ultimine.",
            "neoforge.compat.createjetpack.",
            "neoforge.compat.sable.",
            "neoforge.compat.flightcontrol.");

    @Test
    void 服务端安全联动清单包含全部十二项安全模组且严格排除纯客户端模组() throws IOException {
        assertTrue(Files.isRegularFile(CATALOG_FILE), "应存在 ServerBotCompatCatalog.java：" + CATALOG_FILE);
        String source = Files.readString(CATALOG_FILE, StandardCharsets.UTF_8);

        Pattern registeredPattern = Pattern.compile("new SupportedMod<>\\(([A-Za-z0-9_]+)\\.MOD_ID,");
        Matcher matcher = registeredPattern.matcher(source);
        Set<String> registered = new LinkedHashSet<>();
        while (matcher.find()) {
            registered.add(matcher.group(1));
        }
        assertEquals(EXPECTED_SAFE_COMPATS, registered, "服务端安全联动清单登记项必须与 12 项安全模组逐项一致");

        for (String forbidden : FORBIDDEN_CLIENT_TOKENS) {
            assertFalse(source.contains(forbidden),
                    "ServerBotCompatCatalog 严禁引入或登记纯客户端模组：" + forbidden);
        }
        assertTrue(source.contains("new FtbQuestsServerReads(onlineBot)::read"),
                "FTB 任务读取实现必须使用零客户端依赖的 FtbQuestsServerReads");
        assertTrue(source.contains("new FtbQuestsServerSends(onlineBot)"),
                "FTB 任务写端必须使用零客户端依赖的 FtbQuestsServerSends");
        assertTrue(source.contains("new MekanismClientReads(() -> onlineBot.get())"),
                "通用机械读取实现必须通过在线服务端角色供给者构造");
        assertTrue(source.contains("TouhouLittleMaidReads.forServer()"),
                "车万女仆读取实现必须使用纯服务端构造，避免独立服加载客户端模型表与对话框");
        assertTrue(source.contains("new TouhouLittleMaidActions(() -> onlineBot.get())"),
                "车万女仆写端必须传入在线服务端角色供给者");
        assertFalse(source.contains("new TouhouLittleMaidReads()"),
                "纯服务端联动清单不得调用客户端默认的车万女仆无参读取实现构造");
        assertFalse(source.contains("new TouhouLittleMaidActions()"),
                "纯服务端联动清单不得调用客户端默认的车万女仆无参写端构造");
    }

    @Test
    void 服务端从所在世界读取传送门而不依赖客户端画面() throws IOException {
        // 纯服务端没有渲染世界。两类读取都要以在线角色为准，不能借客户端单例找门。
        for (String reader : List.of("NetherPortalEntities", "PortalEntities")) {
            var file = CATALOG_FILE.resolveSibling("immersiveportals").resolve(reader + ".java");
            String source = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(source.contains("player.level()"), reader);
            assertFalse(source.contains("net.minecraft.client."), reader);
            assertFalse(source.contains("qouteall.imm_ptl.core.render."), reader);
        }
    }

    @Test
    void 进程内直通读取实现在离线或无操作表时拒绝查询且只读校验屏蔽修改型操作() {
        DirectServerReads withoutRegistry = ServerBotAbilities.directServerReads(() -> null, null, () -> 10L);
        assertFalse(withoutRegistry.available("ae2.network"));
        assertTrue(withoutRegistry.ask("ae2.network", new JsonObject()).isEmpty());

        ServerOperationRegistry operations = new ServerOperationRegistry();
        operations.register("ae2.network", 1, false, (player, body) -> new JsonObject());
        operations.register("world_state.push", 1, true, (player, body) -> new JsonObject());

        // 角色离线时：只读与修改型操作均不可用，也不应触发执行。
        DirectServerReads offlineReads = ServerBotAbilities.directServerReads(() -> null, operations, () -> 20L);
        assertFalse(offlineReads.available("ae2.network"));
        assertFalse(offlineReads.available("world_state.push"));
        assertTrue(offlineReads.ask("ae2.network", new JsonObject()).isEmpty());
        assertTrue(offlineReads.ask("world_state.push", new JsonObject()).isEmpty());

        // 注册表只读核验对空玩家与空操作名安全返回假。
        assertFalse(operations.readOnlyAllowed(null, "ae2.network"));
        assertFalse(operations.readOnlyAllowed(null, "world_state.push"));
        assertFalse(operations.readOnlyAllowed(null, ""));
    }
}
