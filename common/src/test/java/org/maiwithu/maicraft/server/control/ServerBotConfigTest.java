// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.server.CharacterAccounts;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.TimeWindow;

/** 服务端角色配置读写、默认项、非本机强制口令校验，以及写回时保留同文件其他字段。 */
class ServerBotConfigTest {

    private static final UUID BOT_UUID = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");

    @TempDir
    Path configDir;

    @Test
    void 缺少配置文件或缺少配置块时返回默认关闭配置() throws IOException {
        ServerBotConfig defaults = ServerBotConfig.read(configDir);
        assertFalse(defaults.enabled());
        assertEquals("127.0.0.1", defaults.bindHost());
        assertEquals(8767, defaults.socketNumber());
        assertEquals("", defaults.bearerToken());
        assertEquals(6, defaults.botViewDistance());
        assertEquals(1800, defaults.defaultIdleTimeoutSeconds());
        assertNull(defaults.characterUuid());
    }

    @Test
    void 非本机监听地址缺少口令时强制拒绝_配置口令后放行() {
        assertThrows(IllegalArgumentException.class, () -> new ServerBotConfig(
                true, "0.0.0.0", 8767, "", "Bot", BOT_UUID, 6, 1800, ServerBotGuardrail.defaults()));
        assertThrows(IllegalArgumentException.class, () -> new ServerBotConfig(
                true, "192.168.1.20", 8767, "   ", "Bot", BOT_UUID, 6, 1800, ServerBotGuardrail.defaults()));

        ServerBotConfig remote = new ServerBotConfig(
                true, "0.0.0.0", 8767, "strong-secret-token", "Bot", BOT_UUID, 6, 1800, ServerBotGuardrail.defaults());
        assertEquals("0.0.0.0", remote.bindHost());
        assertEquals("strong-secret-token", remote.bearerToken());
    }

    @Test
    void 写回配置保留角色名单并能完整往返读回() throws IOException {
        Path file = configDir.resolve(ServerBotConfig.FILE_NAME);
        Files.writeString(file, """
                {
                  "characterAccounts": ["PlayerA"],
                  "extraSection": {"note": "keep"}
                }
                """, StandardCharsets.UTF_8);

        ServerBotGuardrail guardrail = new ServerBotGuardrail(
                "Asia/Shanghai",
                List.of(TimeWindow.weekly(Set.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
                        LocalTime.of(9, 0), LocalTime.of(18, 0))),
                3600, 900, 16.5, true);
        ServerBotConfig config = new ServerBotConfig(
                true, "127.0.0.1", 8768, "secret", "ServerBot", BOT_UUID, 8, 900, guardrail);
        config.save(configDir);

        JsonObject raw = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(raw.has("characterAccounts"), "写回 serverBot 时必须保留 characterAccounts");
        assertEquals("keep", raw.getAsJsonObject("extraSection").get("note").getAsString());
        assertEquals(8768, raw.getAsJsonObject("serverBot").get("port").getAsInt());

        ServerBotConfig reopened = ServerBotConfig.read(configDir);
        assertEquals(config, reopened);

        // 随后改角色账号名单并写回，也不得把 serverBot 覆盖掉。
        CharacterAccounts accounts = CharacterAccounts.read(configDir);
        assertTrue(accounts.add("PlayerB"));
        assertTrue(accounts.save());
        assertEquals(config, ServerBotConfig.read(configDir));
    }
}
