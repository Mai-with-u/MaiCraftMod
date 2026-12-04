// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.spi;

import java.util.Optional;

/**
 * 机器界面里一个循环切换的配置项（AE2 的 ConfigButtonPacket 这类）：
 * 读当前值、发一次切换按钮。读法与发包由联动模组按自家协议实现，
 * 循环切换的公共流程（等同步、已达成就直接完成、超圈与发不出去的收场）在 ConfigCycleAction 一份里。
 */
public interface MenuConfigSetting {

    /** 配置项此刻的值；界面字段还没同步完、读不到时给空，不猜。 */
    Optional<String> currentValue();

    /** 发一次切换按钮，把配置项切到下一个取值；发不出去给假。 */
    boolean sendCycleButton();
}
