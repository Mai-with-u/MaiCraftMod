// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.permission.ContainerWhose;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.game.world.ContainerItems;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;

/**
 * 组装 use 任务最终一句话结论与打开容器记录的助手：把各类特殊现场（未能放入而落块在旁格、放进未知加工容器——
 * 摘要带上点开的界面内容与容器类物品的去向说明、点开未知界面、拆解转化、顺手塞入模组界面、营火放食、普通生效）
 * 以及容器归属与世界记忆更新统一收口。
 */
final class UseSummary {

    private UseSummary() {}

    /** 打开方块容器后记下的来源、最后改动者与此前是否亲手开过。 */
    record ContainerMeta(String whose, String lastModifiedBy, boolean openedBefore) {}

    /** 收场拼装所需的只读现场快照。 */
    record Facts(String targetLabel, String requestedItem, long appliedTimes, String tail,
            boolean placedIntoUnrecognizedProcessor,
            boolean openedUnrecognizedBlockMenu, boolean consumedHeldInUse,
            String openedMenu, boolean menuUnreadable, String unrecognizedSnapshotNote, String disassembledSummary,
            UseApi.MenuLook.Insertion menuInsertion, String menuInsertItem, int menuInsertedCount,
            String campfireSummary) {}

    /** 手持物品或实体点开了不在支持布局里的界面时的明确失败结论；关窗前抓到的只读现场附在句尾。 */
    static Problem unrecognizedMenuProblem(String targetLabel, String snapshotNote) {
        return Problem.of(Problem.Kind.UNSUPPORTED,
                targetLabel + "：点开了不在支持布局里的界面，看不出里面有什么，已关上界面" + snapshotNote,
                null);
    }

    /** 记录本次打开方块容器时的来源判断、稀罕战利品通报与世界记忆容器表；非方块目标返回 null。 */
    static ContainerMeta recordContainerOpen(UseServices services, ResolvedTarget target,
            List<String> itemIds, List<RareLootNotice.SeenPrecious> precious) {
        if (target == null || target.isEntity()) return null;
        BlockPos cell = target.cell();
        WorldPosition spot = new WorldPosition(cell.getX(), cell.getY(), cell.getZ(), services.world().dimension());
        // 先在把这次开箱写进世界记忆之前记下"此前有没有开过"，回答协议要求的"这一次点开之前开没开过"。
        boolean openedBefore = services.memory() != null
                && services.memory().recordAt(MemoryKind.CONTAINER, spot).map(MemoryRecord::openedBefore).orElse(false);
        boolean naturalLoot = services.facilities() != null
                && services.facilities().isNaturalLootContainer(target.typeId());
        ContainerWhose origin = services.others() == null
                ? new ContainerWhose(naturalLoot ? ContainerWhose.Kind.NATURAL_LOOT : ContainerWhose.Kind.UNKNOWN,
                        null, openedBefore)
                : services.others().containerWhose(target, naturalLoot, openedBefore);
        if (services.others() != null) {
            // 先在把这次开箱写进世界记忆前通报新发现的稀罕战利品，按上回记忆去重。
            services.others().reportRareLoot(target, origin, spot, precious);
        }
        // 世界记忆按物品记"里面有什么"，非通用储物箱机器不写进容器表以免存取误当箱子。
        if (services.memory() != null
                && (services.facilities() == null || services.facilities().isContainer(target.typeId()))) {
            services.memory().rememberContainerOpened(spot, target.typeId(), itemIds, Instant.now());
        }
        return new ContainerMeta(origin.wire(), origin.lastModifiedBy(), origin.openedBySelf());
    }

    /** 根据交互后的真实世界变化拼出面向玩家与上层 Agent 的最终任务结果。 */
    static TaskResult finish(Facts facts) {
        String openedNote = openedNote(facts);
        if (facts.placedIntoUnrecognizedProcessor()
                || (facts.openedUnrecognizedBlockMenu() && facts.consumedHeldInUse())) {
            // 提前收场的这两种同样带上点开的界面内容：机器格里有什么（倒进去的桶换成的空桶占着槽这类）读到了不丢。
            return TaskResult.done(facts.targetLabel()
                    + "：放进去了，不确认会不会做出东西（确认生效了 " + facts.appliedTimes() + " 次）"
                    + openedNote + containerDestinationNote(facts) + facts.tail());
        }
        if (facts.openedUnrecognizedBlockMenu()) {
            String note = facts.requestedItem() != null
                    ? "：点开了不认识的加工或容器界面，手上的 " + facts.requestedItem() + " 没有放进去，不确认会不会做出东西，已关上界面"
                    : "：点开了不认识的界面，看不出里面有什么、也不确认会不会做出东西，已关上界面";
            return TaskResult.done(facts.targetLabel() + note + facts.unrecognizedSnapshotNote() + facts.tail());
        }
        if (facts.disassembledSummary() != null) {
            return TaskResult.done(facts.targetLabel() + "：手上的 " + facts.disassembledSummary() + facts.tail());
        }
        if (facts.menuInsertion() == UseApi.MenuLook.Insertion.INSERTED && facts.menuInsertItem() != null) {
            // 件数按实际搬过去的写，快速移动整份都进去时就是整份的件数。
            return TaskResult.done(facts.targetLabel() + "：已把 " + facts.menuInsertItem()
                    + " ×" + facts.menuInsertedCount() + " 放进界面" + openedNote + facts.tail());
        }
        if (facts.menuInsertion() == UseApi.MenuLook.Insertion.REJECTED && facts.menuInsertItem() != null) {
            return TaskResult.done(facts.targetLabel() + "：点开了界面，但手上的 " + facts.menuInsertItem()
                    + " 没有放进去（槽位已满或界面不收此物品）" + openedNote + facts.tail());
        }
        if (facts.campfireSummary() != null) {
            return TaskResult.done(facts.targetLabel() + "：" + facts.campfireSummary() + facts.tail());
        }
        return TaskResult.done(facts.targetLabel() + "：确认生效了 " + facts.appliedTimes() + " 次"
                + openedNote + facts.tail());
    }

    /** 点开的界面内容那句：读到了有什么写什么，没同步完如实说；没点开或不用提为空串。 */
    private static String openedNote(Facts facts) {
        return facts.openedMenu() == null || facts.openedMenu().isBlank()
                ? (facts.menuUnreadable() ? "（界面开了，但内容未同步完，未能列出里面有什么）" : "")
                : "（里面有：" + facts.openedMenu() + "）";
    }

    // 容器类物品（桶这类）塞进未知加工容器的去向说明：倒空后空容器往往留在机器的槽里占位，
    // 不腾出来别的料放不进这个槽。塞进的是哪种机器、空容器到底留没留下，use 不掌握（界面内容没读到时更没有），
    // 所以说"往往"，不当成事实断言；机器自己投料那一侧读到过机器格，说的才是事实。
    private static String containerDestinationNote(Facts facts) {
        if (!facts.placedIntoUnrecognizedProcessor() || !facts.consumedHeldInUse()
                || !ContainerItems.isContainerItem(facts.requestedItem())) {
            return "";
        }
        return "；" + facts.requestedItem() + " 是容器类物品：倒空后空容器往往留在机器的槽里占位，"
                + "放别的料前先腾出这个槽";
    }

    /**
     * 未识别界面关窗前抓下的只读现场那句：菜单类型与背包外的槽里可能有什么，读到了就写出来；
     * 截图拍到时附上保存路径。抓到但槽是空的写"没看到东西"，不当成断言；快照没抓到给空串——
     * 为什么抓不到（界面认不出、槽位没同步完）已由收场句自己说明，不重复。
     */
    static String unrecognizedSnapshotNote(MenuContent.UnrecognizedMenuSnapshot snapshot, Path screenshot) {
        if (snapshot == null) return "";
        List<String> parts = new ArrayList<>();
        if (!snapshot.menuTypeId().isBlank()) parts.add("界面类型 " + snapshot.menuTypeId());
        if (snapshot.possibleContainerItems().isEmpty()) {
            parts.add("背包外的槽里没看到东西");
        } else {
            parts.add("背包外的槽里可能有：" + formatMenuContents(snapshot.possibleContainerItems()));
        }
        if (screenshot != null) parts.add("截图已存到 " + screenshot);
        return "（" + String.join("；", parts) + "）";
    }

    /** 把点开的容器/界面内容表格式化为可读清单（空表返回“空的”）。 */
    static String formatMenuContents(Map<String, Integer> contents) {
        if (contents.isEmpty()) return "空的";
        List<String> lines = new ArrayList<>(contents.size());
        contents.forEach((itemId, count) -> lines.add(itemId + " ×" + count));
        return String.join("、", lines);
    }

    /** 阶段名称的中文展示，用于进度日志与状态回报。 */
    static String describePhase(UseTask.Phase value) {
        return switch (value) {
            case RESOLVE -> "找目标";
            case TRAVEL -> "走到目标那一片";
            case FETCH -> "去拿要用的东西";
            case HAND -> "准备手上的东西";
            case APPROACH -> "靠近目标";
            case CLEAR -> "打掉压在目标上面的草木";
            case INTERACT -> "对目标用一下";
            case WRITE -> "在告示牌上写字";
            case LOOK -> "看看点开的界面";
            case COLLECT -> "捡起掉出的东西";
        };
    }
}
