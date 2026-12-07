// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 实例配置：文件不在生成默认，开关读得出来，坏文件按默认值收场不崩。 */
class InstanceConfigTest {

    @TempDir
    Path configDir;

    @Test
    void missingFileGetsDefaultContentAndClosedSwitch() throws IOException {
        Path file = configDir.resolve("maicraft.json");
        InstanceConfig config = InstanceConfig.read(configDir);
        assertFalse(config.allowGameCommands(), "默认不允许执行游戏命令");
        assertTrue(config.chatTypewriter(), "默认开着聊天逐字打字，直播效果不变");
        // 默认文件要真的写出来，所有者照着改才有样子。
        assertTrue(Files.exists(file), "文件不存在时应生成默认配置文件");
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("allowGameCommands"));
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("chatTypewriter"));
    }

    @Test
    void switchReadFromFile() throws IOException {
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"allowGameCommands\": true}", StandardCharsets.UTF_8);
        assertTrue(InstanceConfig.read(configDir).allowGameCommands());

        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"allowGameCommands\": false}", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).allowGameCommands());
    }

    @Test
    void brokenFileFallsBackToDefaults() throws IOException {
        // 不是 JSON：按默认值收场，不抛出去挡启动。
        Files.writeString(configDir.resolve("maicraft.json"), "这不是 JSON", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).allowGameCommands());

        // 键值类型不对：同样按默认值。
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"allowGameCommands\": \"开\"}", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).allowGameCommands());
    }

    @Test
    void missingKeyMeansClosed() throws IOException {
        Files.writeString(configDir.resolve("maicraft.json"), "{}", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).allowGameCommands(), "缺键按关闭，不算坏文件");
        assertEquals(List.of(), InstanceConfig.read(configDir).trustedPlayers(), "缺键就是没有自家人");
    }

    @Test
    void typewriterSwitchReadFromFile() throws IOException {
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"chatTypewriter\": false}", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).chatTypewriter(), "关掉后整句瞬间提交");

        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"chatTypewriter\": true}", StandardCharsets.UTF_8);
        assertTrue(InstanceConfig.read(configDir).chatTypewriter());

        // 缺键按开着收场：默认行为是逐字打字，不算坏文件。
        Files.writeString(configDir.resolve("maicraft.json"), "{}", StandardCharsets.UTF_8);
        assertTrue(InstanceConfig.read(configDir).chatTypewriter(), "缺键按开着，不算坏文件");

        // 键值不是布尔：按写的字面收，不是 true 一律按关（与 allowGameCommands 同款，不算坏文件）。
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"chatTypewriter\": \"关\"}", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).chatTypewriter());
    }

    @Test
    void idleLookingSwitchReadFromFile() throws IOException {
        // 没有文件时开着，默认文件里写出这一项，所有者照着改。
        assertTrue(InstanceConfig.read(configDir).idleLooking(), "默认开着闲时看，直播里闲着不干站着");
        assertTrue(Files.readString(configDir.resolve("maicraft.json"), StandardCharsets.UTF_8).contains("idleLooking"));

        Files.writeString(configDir.resolve("maicraft.json"), "{\"idleLooking\": false}", StandardCharsets.UTF_8);
        assertFalse(InstanceConfig.read(configDir).idleLooking(), "关掉后闲着就站着");

        // 缺键按开着收场，不算坏文件。
        Files.writeString(configDir.resolve("maicraft.json"), "{}", StandardCharsets.UTF_8);
        assertTrue(InstanceConfig.read(configDir).idleLooking(), "缺键按开着");
    }

    @Test
    void trustedPlayersReadFromFile() throws IOException {
        // 名字两头的空白去掉、空条目跳过；名字和编号都收，交给保护判断去对人。
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"trustedPlayers\": [\" 一起玩的朋友 \", \"\", \"0000002a-0000-0000-0000-000000000000\"]}",
                StandardCharsets.UTF_8);
        assertEquals(List.of("一起玩的朋友", "0000002a-0000-0000-0000-000000000000"),
                InstanceConfig.read(configDir).trustedPlayers());

        // 名单里混了不是字符串的：整份按坏文件收场，不放半份名单进去。
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"allowGameCommands\": true, \"trustedPlayers\": [\"甲\", 3]}", StandardCharsets.UTF_8);
        InstanceConfig broken = InstanceConfig.read(configDir);
        assertEquals(List.of(), broken.trustedPlayers());
        assertFalse(broken.allowGameCommands());
    }

    @Test
    void machineBlockLimitsDefaultToOneChainConveyorAndReadFromFile() throws IOException {
        // 没写这一项：按默认值，链条输送机每台机器最多一个。
        Files.writeString(configDir.resolve("maicraft.json"), "{}", StandardCharsets.UTF_8);
        assertEquals(Map.of("create:chain_conveyor", 1), InstanceConfig.read(configDir).machineBlockLimits());

        // 写了就整份按写的来：可以放宽、可以加别的方块，写成空对象就都不限。
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"machineBlockLimits\": {\"create:chain_conveyor\": 3, \"create:encased_chain_drive\": 2}}",
                StandardCharsets.UTF_8);
        assertEquals(Map.of("create:chain_conveyor", 3, "create:encased_chain_drive", 2),
                InstanceConfig.read(configDir).machineBlockLimits());
        Files.writeString(configDir.resolve("maicraft.json"), "{\"machineBlockLimits\": {}}", StandardCharsets.UTF_8);
        assertEquals(Map.of(), InstanceConfig.read(configDir).machineBlockLimits());

        // 上限不是正整数：整份按坏文件收场，用默认值。
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"machineBlockLimits\": {\"create:chain_conveyor\": 0}}", StandardCharsets.UTF_8);
        assertEquals(Map.of("create:chain_conveyor", 1), InstanceConfig.read(configDir).machineBlockLimits());
    }

    @Test
    void socketNumberReadFromFile() throws IOException {
        // 没写这一项：按默认 8766；默认文件里写出这一项，所有者照着改。
        assertEquals(InstanceConfig.DEFAULT_SOCKET_NUMBER, InstanceConfig.read(configDir).socketNumber());
        assertTrue(Files.readString(configDir.resolve("maicraft.json"), StandardCharsets.UTF_8).contains("port"));

        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"port\": 8790, \"allowGameCommands\": true}", StandardCharsets.UTF_8);
        assertEquals(8790, InstanceConfig.read(configDir).socketNumber());
        assertTrue(InstanceConfig.read(configDir).allowGameCommands());

        // 越界端口：整份按坏文件收场，用默认值。
        Files.writeString(configDir.resolve("maicraft.json"), "{\"port\": 70000}", StandardCharsets.UTF_8);
        assertEquals(InstanceConfig.DEFAULT_SOCKET_NUMBER, InstanceConfig.read(configDir).socketNumber());
    }

    @Test
    void saveWritesPortBackAndKeepsExistingKeys() throws IOException {
        Files.writeString(configDir.resolve("maicraft.json"),
                "{\"allowGameCommands\": true, \"idleLooking\": false}", StandardCharsets.UTF_8);
        InstanceConfig config = InstanceConfig.read(configDir).withSocketNumber(8790);

        assertTrue(config.save(configDir), "正常目录要写回去");

        InstanceConfig reloaded = InstanceConfig.read(configDir);
        assertEquals(8790, reloaded.socketNumber());
        assertTrue(reloaded.allowGameCommands(), "写回端口不能冲掉已有开关");
        assertFalse(reloaded.idleLooking(), "写回端口不能冲掉已有开关");
    }
}
