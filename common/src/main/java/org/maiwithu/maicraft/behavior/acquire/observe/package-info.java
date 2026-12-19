// SPDX-License-Identifier: GPL-3.0-only
/**
 * 拿东西决策的旁路观测：最外层一次拿东西决策记一条 JSONL（证据与候选、选中来源、预测区间、起止刻、
 * 划掉或走空的来源连位置与种类、途中消耗、中断段、问价开销、实际进包与收场），
 * 默认关闭，只有显式给出调试目录的实例才按存档与角色分开落盘；离线回放按来源与需求量统计。
 * 只观测真实选中的路线，不改拿东西的动作，也不记聊天、凭证或整份背包。
 */
package org.maiwithu.maicraft.behavior.acquire.observe;
