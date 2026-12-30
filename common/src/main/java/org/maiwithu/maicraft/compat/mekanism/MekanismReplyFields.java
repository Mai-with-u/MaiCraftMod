// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.util.List;

import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * mekanism.machine 服务端回答里的字段登记：机器运行读数客户端按名读取的每个键一条，
 * 键名与取值类型写在一处。客户端折读数与服务端写读数（neoforge 的机器读写实现）引用这里的同一条登记，
 * 键名改了两端一起过编译。格内容的键按"slot_ + 格角色"拼成，对应关系也登记在这里，两端共用同一份拼法。
 */
public final class MekanismReplyFields {

    /** 在不在干活。 */
    public static final ServerReplyField WORKING = ServerReplyField.flag("working");
    /** 加工进度（0 到 1），只加工机类有，发电机没有这一项。 */
    public static final ServerReplyField PROGRESS = ServerReplyField.decimal("progress");
    /** 电量存量（按 FE）。 */
    public static final ServerReplyField ENERGY_STORED = ServerReplyField.integer("energy_stored");
    /** 电量上限（按 FE）。 */
    public static final ServerReplyField ENERGY_MAX = ServerReplyField.integer("energy_max");

    /** 机内储罐与管网各自计量，同为零也要能分清。 */
    public record TankFields(ServerReplyField id, ServerReplyField stored, ServerReplyField max) {
        private TankFields(String name) {
            this(ServerReplyField.text(name), ServerReplyField.integer(name + "_stored"),
                    ServerReplyField.integer(name + "_max"));
        }
    }

    public static final TankFields FLUID = new TankFields("tank_fluid");
    public static final TankFields LEFT = new TankFields("chemical_left");
    public static final TankFields RIGHT = new TankFields("chemical_right");
    public static final ServerReplyField EJECT = ServerReplyField.flag("eject_chemical");

    /** 输入格内容："物品 ID ×件数"连成的字符串，组空着为空串。 */
    public static final ServerReplyField SLOT_INPUT = ServerReplyField.text("slot_input");
    /** 输出格内容，写法同输入格。 */
    public static final ServerReplyField SLOT_OUTPUT = ServerReplyField.text("slot_output");
    /** 供电格（电池）内容，写法同输入格。 */
    public static final ServerReplyField SLOT_POWER = ServerReplyField.text("slot_power");
    /** 附加格内容（发电机的附加格就是燃料格），写法同输入格。 */
    public static final ServerReplyField SLOT_EXTRA = ServerReplyField.text("slot_extra");

    private MekanismReplyFields() {
    }

    /**
     * 一个格角色的回答字段：格角色（input / output / power / extra）对应到它在回答里的键登记。
     * 服务端写哪组格、客户端读哪组格都经这一份对应，不会出现一边拼错角色名另一端还认旧键。
     */
    public static ServerReplyField slotField(String kind) {
        return switch (kind) {
            case "input" -> SLOT_INPUT;
            case "output" -> SLOT_OUTPUT;
            case "power" -> SLOT_POWER;
            case "extra" -> SLOT_EXTRA;
            default -> throw new IllegalArgumentException("没有登记这个格角色的回答键：" + kind);
        };
    }

    /** 全部登记条目：对照测试逐条核对服务端写出的键，新增键先在这里登记才写进回答。 */
    public static List<ServerReplyField> all() {
        return List.of(WORKING, PROGRESS, ENERGY_STORED, ENERGY_MAX,
                SLOT_INPUT, SLOT_OUTPUT, SLOT_POWER, SLOT_EXTRA, EJECT,
                FLUID.id(), FLUID.stored(), FLUID.max(), LEFT.id(), LEFT.stored(), LEFT.max(),
                RIGHT.id(), RIGHT.stored(), RIGHT.max());
    }
}
