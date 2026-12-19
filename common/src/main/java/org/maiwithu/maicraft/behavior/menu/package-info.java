// SPDX-License-Identifier: GPL-3.0-only
/**
 * 容器界面的使用规矩：谁打开谁关闭，任务结束必定关掉自己打开的界面，玩家自己开的界面不碰。
 * 界面会话的认领与关闭（含关不上时的补试）、打开方式、点击与读数、开着的界面与读屏事实、
 * 服务端换页的认法，这些被各子包共用，留在包根。
 * 子包：取货与搬运（take）、界面动作骨架（action）、界面布局判断（layout）、
 * 客户端界面通路（client）；给别人实现的接口在 spi。
 */
package org.maiwithu.maicraft.behavior.menu;
