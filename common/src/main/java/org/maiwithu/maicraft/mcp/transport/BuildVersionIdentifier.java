// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 构建版本标识：发布版本加上构建时的提交短哈希，MCP 握手用它向宿主自报这份代码是哪一份。
 * 运行中的游戏手里只有 jar、没有源码仓库，提交哈希在构建时写进随包资源文件；
 * 标识任何情况下非空：资源缺失或读不出来时回退到 unknown，构建时取不到提交就只报发布版本。
 */
public final class BuildVersionIdentifier {
    private static final Logger LOG = LoggerFactory.getLogger(BuildVersionIdentifier.class);
    private static final String RESOURCE = "/maicraft-build.properties";
    /** 资源文件缺失或损坏时用的占位版本：宁可让宿主看到 unknown，也不报空字符串或旧字面量。 */
    private static final String FALLBACK_VERSION = "unknown";

    private final String version;
    /** 构建时的提交短哈希；空串表示构建时取不到提交。 */
    private final String commit;
    /** 构建时已跟踪文件是否有未提交改动。 */
    private final boolean dirty;

    public BuildVersionIdentifier(String version, String commit, boolean dirty) {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("version must not be blank");
        }
        this.version = version;
        this.commit = commit == null ? "" : commit.strip();
        this.dirty = dirty;
    }

    /** 从随包资源文件读构建信息；文件缺失或读不出来时回退到 unknown，不让握手报空版本。 */
    public static BuildVersionIdentifier fromClasspath() {
        return fromStream(BuildVersionIdentifier.class.getResourceAsStream(RESOURCE));
    }

    static BuildVersionIdentifier fromStream(InputStream input) {
        if (input == null) {
            // 资源文件不在 classpath 上（通常没经 Gradle 资源处理）：握手版本按 unknown 报，不能缺席。
            LOG.warn("构建版本标识资源 {} 缺失：握手版本按 unknown 报", RESOURCE);
            return new BuildVersionIdentifier(FALLBACK_VERSION, "", false);
        }
        try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            Properties properties = new Properties();
            properties.load(reader);
            return fromProperties(properties);
        } catch (IOException | RuntimeException failure) {
            // 资源内容不完整时同样回退：版本字段是握手必报的，不能因读文件失败而缺席。
            LOG.warn("构建版本标识资源 {} 读不出来（{}）：握手版本按 unknown 报", RESOURCE, failure.getMessage(), failure);
            return new BuildVersionIdentifier(FALLBACK_VERSION, "", false);
        }
    }

    static BuildVersionIdentifier fromProperties(Properties properties) {
        String version = properties.getProperty("version", "").strip();
        if (version.isBlank()) {
            return new BuildVersionIdentifier(FALLBACK_VERSION, "", false);
        }
        String commit = properties.getProperty("build_commit", "").strip();
        boolean dirty = Boolean.parseBoolean(properties.getProperty("build_dirty", "false").strip());
        return new BuildVersionIdentifier(version, commit, dirty);
    }

    /** 握手 serverInfo.version 报的标识：取到提交时是 版本+短哈希，脏工作区再追加 .dirty。 */
    public String identifier() {
        if (commit.isBlank()) {
            return version;
        }
        return version + "+" + commit + (dirty ? ".dirty" : "");
    }
}
