// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ftbquests;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import dev.ftb.mods.ftbquests.quest.BaseQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestLink;
import dev.ftb.mods.ftbquests.quest.QuestObject;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.loot.RewardTable;
import dev.ftb.mods.ftbquests.quest.reward.ChoiceReward;
import dev.ftb.mods.ftbquests.quest.reward.RandomReward;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.reward.RewardAutoClaim;
import dev.ftb.mods.ftbquests.quest.reward.RewardClaimType;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import dev.ftb.mods.ftbquests.quest.task.Task;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;

import org.maiwithu.maicraft.compat.ftbquests.QuestBook;

/**
 * FTB 任务书双端共享的快照翻译器：把 {@link BaseQuestFile} 与 {@link TeamData} 里的章节、条目、要求与奖励
 * 原样翻译为 {@link QuestBook.Chapter} 列表。仅依赖双端通用的 FTB 模型类，供客户端与服务端读取实现共用。
 */
final class FtbQuestSnapshots {

    private FtbQuestSnapshots() {
    }

    /** 把指定任务书文件中的所有章节翻成与运行端无关的只读快照列表。 */
    static List<QuestBook.Chapter> chapters(BaseQuestFile file, TeamData team, UUID player) {
        List<QuestBook.Chapter> chapters = new ArrayList<>();
        file.forAllChapters(chapter -> chapters.add(chapter(chapter, team, player)));
        return chapters;
    }

    // 一章：本章的条目，加上链接到别章的条目（链接本身也要对这个队伍可见），按编号去重。
    private static QuestBook.Chapter chapter(Chapter chapter, TeamData team, UUID player) {
        Map<String, QuestBook.Quest> quests = new LinkedHashMap<>();
        for (Quest quest : chapter.getQuests()) {
            quests.putIfAbsent(quest.getCodeString(), quest(quest, team, player));
        }
        for (QuestLink link : chapter.getQuestLinks()) {
            if (!link.isVisible(team)) continue;
            link.getQuest().ifPresent(quest -> quests.putIfAbsent(quest.getCodeString(), quest(quest, team, player)));
        }
        return new QuestBook.Chapter(chapter.getCodeString(), chapter.getTitle().getString(), chapter.getRawSubtitle(),
                chapter.isVisible(team), List.copyOf(quests.values()));
    }

    private static QuestBook.Quest quest(Quest quest, TeamData team, UUID player) {
        boolean hideText = quest.getHideTextUntilComplete().get(quest.getChapter().isHideTextUntilComplete());
        List<QuestBook.Requirement> requirements = new ArrayList<>();
        for (Task task : quest.getTasks()) requirements.add(requirement(task, team));
        List<QuestBook.Reward> rewards = new ArrayList<>();
        for (Reward reward : quest.getRewards()) rewards.add(reward(reward, team, player));
        List<QuestBook.Dependency> dependencies = new ArrayList<>();
        try (Stream<QuestObject> stream = quest.streamDependencies()) {
            stream.forEach(dependency -> dependencies.add(new QuestBook.Dependency(dependency.getCodeString(),
                    dependency.getTitle().getString(), team.isCompleted(dependency))));
        }
        return new QuestBook.Quest(quest.getCodeString(), quest.getTitle().getString(), quest.getSubtitle().getString(),
                quest.isVisible(team), quest.hideDetailsUntilStartable(), hideText, lines(quest.getDescription()),
                team.isCompleted(quest), team.isStarted(quest), team.canStartTasks(quest), team.areDependenciesComplete(quest),
                quest.isOptional(), quest.canBeRepeated(), quest.getRequireSequentialTasks(), requirements, rewards, dependencies);
    }

    private static QuestBook.Requirement requirement(Task task, TeamData team) {
        String type = task.getType().getTypeId().toString();
        List<String> accepted = task instanceof ItemTask item
                ? item.getValidDisplayItems().stream().map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())
                        .distinct().toList()
                : List.of();
        QuestBook.SubmitButton button = switch (type) {
            case "ftbquests:item" -> task.consumesResources() ? QuestBook.SubmitButton.YES : QuestBook.SubmitButton.NO;
            case "ftbquests:checkmark" -> QuestBook.SubmitButton.YES;
            case "ftbquests:custom" -> QuestBook.SubmitButton.UNKNOWN;
            default -> QuestBook.SubmitButton.NO;
        };
        return new QuestBook.Requirement(task.getCodeString(), type, task.getTitle().getString(), team.getProgress(task),
                task.getMaxProgress(), team.isCompleted(task), task.consumesResources(), button, accepted);
    }

    private static QuestBook.Reward reward(Reward reward, TeamData team, UUID player) {
        RewardClaimType claim = team.getClaimType(player, reward);
        boolean hidden = team.isRewardBlocked(reward) || reward.getAutoClaimType() == RewardAutoClaim.INVISIBLE;
        QuestBook.RewardTable table = null;
        if (reward instanceof RandomReward random && random.getTable() != null) {
            RewardTable ftbTable = random.getTable();
            table = new QuestBook.RewardTable(ftbTable.shouldShowTooltip(), reward instanceof ChoiceReward,
                    ftbTable.getWeightedRewards().stream()
                            .map(row -> new QuestBook.RewardOption(row.getReward().getTitle().getString(), row.getWeight()))
                            .toList());
        }
        return new QuestBook.Reward(reward.getCodeString(), reward.getType().getTypeId().toString(), reward.getTitle().getString(),
                hidden, claim.isClaimed(), claim.canClaim(), reward.isTeamReward(), table);
    }

    private static List<String> lines(List<Component> components) {
        return components.stream().map(Component::getString).toList();
    }
}
