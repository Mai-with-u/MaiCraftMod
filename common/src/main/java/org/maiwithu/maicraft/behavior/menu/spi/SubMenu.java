// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.spi;

import java.util.Optional;

/**
 * 机器界面的子界面（优先级、输出方向这类）的往返控制：打开子界面、读它的当前值、
 * 在里面发修改、返回主界面。各步的发包与读法由联动模组按自家协议实现，
 * 往返的公共流程（等读数、已是目标值就直接返回、发一次修改并等读数变化）在 SubMenuRoundTripAction 一份里。
 *
 * @param <T> 子界面展示的值：优先级子界面是整数，输出方向子界面是允许输出的相对面集合
 */
public interface SubMenu<T> {

    /** 发打开子界面的包；发不出去给假。 */
    boolean open();

    /** 子界面正在显示时读它的当前值；切页还没完成、子界面不在显示时给空。 */
    Optional<T> showing();

    /** 子界面的当前值是不是已经是目标值；判断所需的固定参数（切换哪个面等）由实现自己记住。 */
    boolean reached(T current, T wanted);

    /** 在子界面里发一次修改，把当前值改向目标值；发不出去给假。 */
    boolean sendChange(T wanted);

    /** 发返回主界面的包。 */
    void returnToParent();
}
