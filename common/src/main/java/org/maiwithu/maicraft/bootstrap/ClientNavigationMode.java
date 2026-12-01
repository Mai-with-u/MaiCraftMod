// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客户端寻路实现的选择开关：通过启动参数 {@code -Dmaicraft.nav=native|baritone} 在自研纯世界寻路与内嵌 Baritone 之间切换。
 *
 * <p>实机对比验证达标前默认保持 {@link #BARITONE}，未设置或传入无法识别的值时均安全回退为 {@link #BARITONE}。
 */
public enum ClientNavigationMode {
    /** 内嵌 Baritone 寻路引擎（当前默认）。 */
    BARITONE("baritone"),
    /** 自研双端通用纯世界寻路内核。 */
    NATIVE("native");

    /** 控制系统属性名：客户端启动时传入 {@code -Dmaicraft.nav=native|baritone}。 */
    public static final String PROPERTY = "maicraft.nav";

    private static final Logger LOG = LoggerFactory.getLogger(ClientNavigationMode.class);

    private final String optionName;

    ClientNavigationMode(String optionName) {
        this.optionName = optionName;
    }

    /** 对应的启动参数小写取值。 */
    public String optionName() {
        return optionName;
    }

    /** 读取当前进程系统属性 {@value #PROPERTY} 并解析对应的客户端寻路模式。 */
    public static ClientNavigationMode current() {
        return parse(System.getProperty(PROPERTY));
    }

    /**
     * 解析寻路模式开关值：空值或空白回退默认 {@link #BARITONE}，忽略首尾空白与大小写；
     * 传入未知值时记录一条警告日志并安全回退为 {@link #BARITONE}，避免错误参数阻断客户端启动。
     */
    public static ClientNavigationMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return BARITONE;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (NATIVE.optionName.equals(normalized)) {
            return NATIVE;
        }
        if (BARITONE.optionName.equals(normalized)) {
            return BARITONE;
        }
        LOG.warn("客户端寻路参数 -D{}={} 无法识别，仅支持 native 或 baritone，已安全回退为 baritone",
                PROPERTY, raw.trim());
        return BARITONE;
    }
}
