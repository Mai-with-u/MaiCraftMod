// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ftbquests;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.loot.RewardTable;
import dev.ftb.mods.ftbquests.quest.reward.ChoiceReward;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.compat.ftbquests.QuestBookActions;

/**
 * FTB 任务书的服务端执行端：在纯服务端模式下绕过客户端网络包，直接按 FTB Quests 原生服务端消息处理逻辑
 * 执行提交/勾选要求、领取普通奖励与领取自选奖励，完整保留队伍锁定、任务前置与已领校验。
 */
public final class FtbQuestsServerSends implements QuestBookActions {

    private final Supplier<ServerPlayer> playerSupplier;

    public FtbQuestsServerSends(Supplier<ServerPlayer> playerSupplier) {
        this.playerSupplier = Objects.requireNonNull(playerSupplier, "playerSupplier");
    }

    @Override public boolean submitTask(long requirementId) {
        ServerPlayer player = playerSupplier.get();
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        if (player == null || file == null || !file.isValid()) return false;
        Optional<TeamData> teamOpt = file.getTeamData(player);
        if (teamOpt.isEmpty() || teamOpt.get().isLocked()) return false;
        TeamData team = teamOpt.get();
        Task task = file.getTask(requirementId);
        if (task == null || !team.canStartTasks(task.getQuest())) return false;
        // 严格按 SubmitTaskMessage 服务端流程压入玩家上下文后再提交要求，保证消耗物品与事件回调正确归属到该角色。
        file.withPlayerContext(player, () -> task.submitTask(team, player));
        return true;
    }

    @Override public boolean claimReward(long rewardId) {
        ServerPlayer player = playerSupplier.get();
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        if (player == null || file == null || !file.isValid()) return false;
        Reward reward = file.getReward(rewardId);
        if (reward == null) return false;
        Optional<TeamData> teamOpt = file.getTeamData(player);
        if (teamOpt.isEmpty() || teamOpt.get().isLocked()) return false;
        TeamData team = teamOpt.get();
        if (!team.isCompleted(reward.getQuest())) return false;
        team.claimReward(player, reward, true);
        return true;
    }

    @Override public boolean claimChoiceReward(long rewardId, int choiceIndex) {
        ServerPlayer player = playerSupplier.get();
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        if (player == null || file == null || !file.isValid()) return false;
        Reward reward = file.getReward(rewardId);
        if (!(reward instanceof ChoiceReward choiceReward)) return false;
        Optional<TeamData> teamOpt = file.getTeamData(player);
        if (teamOpt.isEmpty() || teamOpt.get().isLocked()) return false;
        TeamData team = teamOpt.get();
        RewardTable table = choiceReward.getTable();
        if (table == null || !team.isCompleted(reward.getQuest())) return false;
        if (choiceIndex < 0 || choiceIndex >= table.getWeightedRewards().size()) return false;
        // 先标记该自选奖励已领取再发放所选条目，防止重复领奖。
        if (!team.markRewardAsClaimed(player.getUUID(), reward, System.currentTimeMillis())) return false;
        table.getWeightedRewards().get(choiceIndex).getReward().claim(player, true);
        return true;
    }
}
