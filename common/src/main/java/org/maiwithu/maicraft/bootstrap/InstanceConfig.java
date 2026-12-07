// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.maiwithu.maicraft.game.ModIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 实例配置：启动游戏的所有者放在配置文件里的开关，整个进程只有这一份，启动时读一次。
 *
 * <p>文件是客户端运行目录下 config/maicraft.json，java.nio 直接读写，不经过加载器的配置库。
 * 文件不存在就生成默认内容；读不出来（不是 JSON、缺键、键值类型不对）按默认值收场并记警告，
 * 不让一份坏配置挡住启动。LLM 的任何工具都触不到这里的开关：它不经参数面，只经这个文件。
 *
 * <p>现在有六项：
 * <ul>
 * <li>「聊天逐字打字」（chatTypewriter，默认 true）：开着时说话像真人一样逐字打进聊天框、
 *     打完停顿再提交；关掉时整句瞬间提交，调试时省时间。</li>
 * <li>「放开管理员命令」（allowGameCommands，默认 false）：关着时 chat 能力只发普通玩家命令（/msg、/home 这类），
 *     /tp、/give 这类管理员命令拒绝；开着时管理员命令也作为游戏命令以角色自己的权限交给服务器执行。</li>
 * <li>「自家人」（trustedPlayers，默认空）：所有者信任的玩家，写玩家名或 UUID。他们放的箱子、AE 网络这类存储，
 *     角色可以取用、存放；拆、改照旧当别人的。</li>
 * <li>「每台机器的方块上限」（machineBlockLimits，默认链条输送机 create:chain_conveyor 最多 1 个）：方块 ID 到个数，
 *     按蓝图建机器、接网络时整台机器里这种方块不超过这个数；全都铺链条太丑，近处用传动杆接得上的就别用链条。</li>
 * <li>「闲时看」（idleLooking，默认 true）：开着时角色闲着不干站着，LLM 读了什么就转头看过去、打开背包或手边的箱子、
 *     翻开配方页，LLM 在想的时候看看身边的人、生物和声音来处，找东西扫描时原地环顾；关掉时闲着就站着不动，调试时画面不晃。</li>
 * <li>「监听端口」（port，默认 {@value #DEFAULT_SOCKET_NUMBER}）：内嵌 MCP 在本机回环地址监听的端口；
 *     启动参数 -Dmaicraft.mcp.port 比这一项优先，游戏里 /maicraft port 带 save 时写回这一项。</li>
 * </ul>
 */
public final class InstanceConfig {

    private static final Logger LOG = LoggerFactory.getLogger(InstanceConfig.class);

    /** 配置文件名，放在加载器给的配置目录（config）下。 */
    private static final String FILE_NAME = "maicraft.json";

    /** 每台机器的方块上限的默认值：链条输送机一台机器最多一个（免得到处都是链条）。 */
    private static final Map<String, Integer> DEFAULT_BLOCK_LIMITS = Map.of("create:chain_conveyor", 1);
    /** 默认监听端口号：内嵌 MCP 在本机回环地址监听；与纯服务端角色的默认 8767 错开。 */
    public static final int DEFAULT_SOCKET_NUMBER = 8766;

    private final boolean allowGameCommands;
    /** 聊天逐字打字开关：开着像真人一样逐字打进聊天框，关掉整句瞬间提交；默认开，保持直播效果。 */
    private final boolean chatTypewriter;
    private final List<String> trustedPlayers;
    private final Map<String, Integer> machineBlockLimits;
    /** 闲时看开关：开着时闲着会转头看东西、开界面看几秒；默认开，保持直播效果。 */
    private final boolean idleLooking;
    /** 内嵌 MCP 的监听端口；启动参数 -Dmaicraft.mcp.port 比这一项优先。 */
    private final int socketNumber;

    // 包私有是给总装测试的接口：测试从这里拼一份摆好开关的配置，生产路径只走 read 与 defaults。
    InstanceConfig(boolean allowGameCommands, boolean chatTypewriter, List<String> trustedPlayers,
            Map<String, Integer> machineBlockLimits) {
        this(allowGameCommands, chatTypewriter, trustedPlayers, machineBlockLimits, true, DEFAULT_SOCKET_NUMBER);
    }

    InstanceConfig(boolean allowGameCommands, boolean chatTypewriter, List<String> trustedPlayers,
            Map<String, Integer> machineBlockLimits, boolean idleLooking, int socketNumber) {
        this.allowGameCommands = allowGameCommands;
        this.chatTypewriter = chatTypewriter;
        this.trustedPlayers = List.copyOf(trustedPlayers);
        this.machineBlockLimits = Map.copyOf(machineBlockLimits);
        this.idleLooking = idleLooking;
        this.socketNumber = socketNumber;
    }

    /** 默认一份：管理员命令不放、逐字打字开着、没有自家人，链条输送机每台机器最多一个，闲时看开着。 */
    public static InstanceConfig defaults() {
        return new InstanceConfig(false, true, List.of(), DEFAULT_BLOCK_LIMITS, true, DEFAULT_SOCKET_NUMBER);
    }

    /** 闲时看开着没有：开着时闲着会转头看东西、开界面看几秒，关掉时闲着就站着。 */
    public boolean idleLooking() {
        return idleLooking;
    }

    /** 每台机器里某种方块最多几个：方块 ID → 上限；没列的不限。 */
    public Map<String, Integer> machineBlockLimits() {
        return machineBlockLimits;
    }

    /** 自家人名单：玩家名或 UUID；没配置时为空。 */
    public List<String> trustedPlayers() {
        return trustedPlayers;
    }

    /** 是否允许角色执行游戏命令（以 / 开头的消息按命令发送）。 */
    public boolean allowGameCommands() {
        return allowGameCommands;
    }

    /** 聊天逐字打字开着没有：开着逐字打进聊天框，关掉整句瞬间提交。 */
    public boolean chatTypewriter() {
        return chatTypewriter;
    }

    /** 内嵌 MCP 的监听端口：启动参数没指定时用它。 */
    public int socketNumber() {
        return socketNumber;
    }

    /** 返回更换监听端口后的新配置副本。 */
    public InstanceConfig withSocketNumber(int nextSocketNumber) {
        return new InstanceConfig(allowGameCommands, chatTypewriter, trustedPlayers, machineBlockLimits,
                idleLooking, nextSocketNumber);
    }

    /**
     * 把监听端口写回配置目录的 {@code maicraft.json}，保留文件里其他已有顶层字段；
     * 写不回返回 false，由调用方如实提示，不挡已经生效的切换。
     */
    public boolean save(Path configDirectory) {
        Path file = configDirectory.resolve(FILE_NAME);
        try {
            JsonObject root = readExistingRoot(file);
            root.addProperty("port", socketNumber);
            Files.createDirectories(file.getParent());
            Files.writeString(file, root.toString() + "\n", StandardCharsets.UTF_8);
            return true;
        } catch (IOException | RuntimeException exception) {
            LOG.warn("{} 配置文件写不回去：{}", ModIdentity.NAME, file, exception);
            return false;
        }
    }

    // 写回前读回已有顶层对象，避免冲掉服主保留的其他字段；读不出来就重建，只留写回的键。
    private static JsonObject readExistingRoot(Path file) {
        if (!Files.exists(file)) return new JsonObject();
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (parsed.isJsonObject()) return parsed.getAsJsonObject();
            LOG.warn("配置顶层不是 JSON 对象，写回端口时将重新生成：{}", file);
        } catch (IOException | RuntimeException exception) {
            LOG.warn("配置已有内容读不出来，写回端口时将重新生成：{}", file, exception);
        }
        return new JsonObject();
    }

    /** 读配置文件所在目录（config），返回这一份实例配置；目录指向的文件不在就生成默认内容。 */
    public static InstanceConfig read(Path configDirectory) {
        Path file = configDirectory.resolve(FILE_NAME);
        if (!Files.exists(file)) {
            writeDefault(file);
            return defaults();
        }
        try {
            JsonObject json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            boolean allow = json.has("allowGameCommands") && json.get("allowGameCommands").getAsBoolean();
            // 这一项缺了按开着收场：默认行为是逐字打字，关掉是所有者主动要的效果。
            boolean typewriter = !json.has("chatTypewriter") || json.get("chatTypewriter").getAsBoolean();
            // 闲时看缺了也按开着：它是给直播用的默认效果，关掉是所有者主动要的。
            boolean idleLooking = !json.has("idleLooking") || json.get("idleLooking").getAsBoolean();
            // 端口缺了用默认值；写了就查范围，越界与类型不对一样按坏配置收场（本方法的兜底会整份回默认）。
            int socketNumber = DEFAULT_SOCKET_NUMBER;
            if (json.has("port")) {
                socketNumber = json.get("port").getAsInt();
                if (socketNumber < 0 || socketNumber > 65_535) {
                    throw new IllegalArgumentException("port 必须在 0 到 65535 之间：" + socketNumber);
                }
            }
            // 自家人名单缺了就是没有；写成别的类型或里面混了非字符串，按坏配置收场。
            List<String> trusted = new ArrayList<>();
            if (json.has("trustedPlayers")) {
                for (JsonElement entry : json.getAsJsonArray("trustedPlayers")) {
                    // 数字、布尔不当名字收：Gson 会把它们悄悄转成字符串，这里先认清是不是字符串。
                    if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) {
                        throw new IllegalArgumentException("自家人名单里只能写玩家名或 UUID 字符串：" + entry);
                    }
                    String name = entry.getAsString().trim();
                    if (!name.isEmpty()) trusted.add(name);
                }
            }
            return new InstanceConfig(allow, typewriter, trusted, blockLimits(json), idleLooking, socketNumber);
        } catch (Exception exception) {
            // 坏配置不挡启动：按全关的默认值跑，并把原因记下来让所有者能发现。
            LOG.warn("{} 配置文件读不出来，按默认值运行：{}", ModIdentity.NAME, file, exception);
            return defaults();
        }
    }

    // 方块上限缺了就用默认值；写了就整份按写的来（写成空对象就是都不限），数不是正整数按坏配置收场。
    private static Map<String, Integer> blockLimits(JsonObject json) {
        if (!json.has("machineBlockLimits")) return DEFAULT_BLOCK_LIMITS;
        Map<String, Integer> limits = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("machineBlockLimits").entrySet()) {
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || value.getAsInt() < 1) {
                throw new IllegalArgumentException("每台机器的方块上限要写正整数：" + entry.getKey() + " = " + value);
            }
            limits.put(entry.getKey().trim(), value.getAsInt());
        }
        return limits;
    }

    /** 生成默认配置文件：全部关闭，让所有者有一份可以照着改的样子。 */
    private static void writeDefault(Path file) {
        JsonObject json = new JsonObject();
        json.addProperty("allowGameCommands", false);
        json.addProperty("chatTypewriter", true);
        json.addProperty("idleLooking", true);
        json.addProperty("port", DEFAULT_SOCKET_NUMBER);
        json.add("trustedPlayers", new JsonArray());
        JsonObject limits = new JsonObject();
        DEFAULT_BLOCK_LIMITS.forEach(limits::addProperty);
        json.add("machineBlockLimits", limits);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.toString() + "\n", StandardCharsets.UTF_8);
            LOG.info("{} 配置文件不存在，已生成默认配置：{}", ModIdentity.NAME, file);
        } catch (IOException exception) {
            // 写不出默认文件只影响所有者以后改配置，不影响这次启动，记警告继续。
            LOG.warn("{} 默认配置文件写不出来：{}", ModIdentity.NAME, file, exception);
        }
    }
}
