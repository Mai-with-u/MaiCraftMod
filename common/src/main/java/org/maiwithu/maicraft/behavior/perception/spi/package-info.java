// SPDX-License-Identifier: GPL-3.0-only
/**
 * 感知给别人实现的接口：模组的东西在观察里的样子（{@code ModSight}）——电梯、车站、列车、物理结构，
 * 场景按种类领观察编号，observe 里分组列近处、远处计数；模组的东西看不看得见（{@code ModVisibility}）
 * 从感知推进的看得见结论表拿结论，挡墙的东西不报进场景。
 */
package org.maiwithu.maicraft.behavior.perception.spi;
