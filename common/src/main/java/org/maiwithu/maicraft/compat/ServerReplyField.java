// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

/**
 * 服务端设备回答里的一个字段：键名与取值类型在同一条登记上。服务端往读数表里写、
 * 客户端从回答里读都引用同一条，键名或类型变了两端一起过编译，不会再出现
 * 一端改名另一端还认旧名、键被静默丢掉的情况。缺失时怎么办（交空还是交默认值）
 * 由读取处决定，不写在字段上。
 *
 * @param name 键名：与服务端回答 JSON 里的键一致
 * @param kind 取值类型：读取与写出都按它核对
 */
public record ServerReplyField(String name, Kind kind) {

    /** 服务端回答里一个字段能是哪种值。 */
    public enum Kind {
        /** 布尔。 */
        BOOLEAN,
        /** 整数（读取时按 long 交）。 */
        INTEGER,
        /** 小数（读取时按 double 交）。 */
        DECIMAL,
        /** 字符串。 */
        STRING,
        /** 字符串数组（非字符串项跳过）。 */
        STRING_LIST,
        /** 不限形状：对象、对象数组这类由读取处自己翻的值。 */
        ANY
    }

    /** 布尔字段。 */
    public static ServerReplyField flag(String name) {
        return new ServerReplyField(name, Kind.BOOLEAN);
    }

    /** 整数字段。 */
    public static ServerReplyField integer(String name) {
        return new ServerReplyField(name, Kind.INTEGER);
    }

    /** 小数字段。 */
    public static ServerReplyField decimal(String name) {
        return new ServerReplyField(name, Kind.DECIMAL);
    }

    /** 字符串字段。 */
    public static ServerReplyField text(String name) {
        return new ServerReplyField(name, Kind.STRING);
    }

    /** 字符串数组字段。 */
    public static ServerReplyField textList(String name) {
        return new ServerReplyField(name, Kind.STRING_LIST);
    }

    /** 不限形状的字段：对象、对象数组这类由读取处自己翻的值。 */
    public static ServerReplyField any(String name) {
        return new ServerReplyField(name, Kind.ANY);
    }

    @Override public String toString() {
        return name;
    }
}
