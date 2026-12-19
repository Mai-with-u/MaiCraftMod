// SPDX-License-Identifier: GPL-3.0-only
/**
 * 界面动作的公共骨架：可选准备、点开、按子类步骤做、关窗收场；同步上限、没打开与被拒的收场都在这一份。
 * 配置项循环切换、语义槽位换物、子界面往返这些通用流程只写一份，联动模组的子类只写步骤与做成标准。
 */
package org.maiwithu.maicraft.behavior.menu.action;
