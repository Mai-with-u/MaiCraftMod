// SPDX-License-Identifier: GPL-3.0-only
/**
 * 交互这一块给别人实现的接口：挖掘加速（BreakAccelerator）、拆卸工具（DismantleTool）、
 * 子世界方块交互（SubWorldBlockAccess）。
 *
 * <p>连锁挖、用模组自己的工具整块拆下方块、在挂载的物理结构子世界里查找与右键方块这些由联动模组实现，
 * 玩家行为与能力只认这些接口，不认具体是哪个模组；没有模组接上时照原来的主世界逻辑工作。
 */
package org.maiwithu.maicraft.behavior.interaction.spi;
