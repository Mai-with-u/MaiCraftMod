// SPDX-License-Identifier: GPL-3.0-only
/**
 * 界面这一块给别人实现的接口：模组界面的布局证明（MenuLayoutProof）、
 * 界面配置项的读法与发包（MenuConfigSetting）、语义槽位查询（MenuSemanticSlots）、
 * 子界面往返控制（SubMenu）。
 *
 * <p>联动模组按自家协议实现这些接口，打开界面、读两侧内容与通用界面动作的代码只认接口，不认具体是哪个模组的界面。
 */
package org.maiwithu.maicraft.behavior.menu.spi;
