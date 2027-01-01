// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import java.util.List;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

/**
 * 靠近的接口：给一个交互目标，返回把角色带到能动手位置的靠近动作。
 *
 * <p>站位判断、走向站位、补救这些依赖由实现方在启动时接好（游戏接口层的现场、出行轨的移动、许可）；
 * 能力只说"带我靠近这个目标"，不逐个传递底层服务。实现接在启动时创建并登记上，测试用替身。
 */
public interface BringsPlayerClose {

    /**
     * 走近站位这一趟的耐心：走了这么久（刻）还没到也没放弃，就当这一趟走不成，
     * 让调用方换一面、换一格。走向站位的走路自己不出走不通的结论（人掉进深坑、
     * 站位在够不着的高处时，走路一刻答一次"还在走"），不设时限一格就吃满上层任务的停滞闸。
     * 类别：玩家常识（绕工地走一圈用不了这么久）。
     */
    int WALK_PATIENCE_TICKS = 20 * 20;

    /** 生成一个靠近动作：走到够得着、看得见这个目标的位置。 */
    Action toward(ApproachTarget target, Permissions permissions);

    /**
     * 同上，但这些格不许当站位：放方块时脚下或头顶不能是要放的那一格，放下去会把自己卡在里面。
     * 默认实现不理会这些格；生产实现把它们并进受保护格判断。
     */
    default Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid) {
        return toward(target, permissions);
    }

    /**
     * 同上，并由调用方按需指定本次靠近内部走向站位的总耐心上限（刻）：
     * 外层任务对单次走近挂了超时（如施工砌筑/清障）时传入略短于外层上限的预算，
     * 让靠近动作在外层强杀前自主收场并写入 8 格邻域不可达记忆；
     * 传 {@link Long#MAX_VALUE} 或不指定预算时，正常完好整路不设总走步硬上限。
     */
    default Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid, long walkBudgetTicks) {
        return toward(target, permissions, avoid);
    }

    /**
     * 同上，并带上这次任务声明要动的格（蓝图声明范围）：站位脚下那一格在里面时，比人高出一跳以上的
     * 站位走不通一个不整批砍，挨个试到候选用尽再进补救——盖房时高处站位的脚下就是自己刚砌的墙和柱，
     * 与塔顶那种封闭顶面不是一回事；收场也不把"从这里到不了"写进共用记忆，旁边新放方块走法就变了，
     * 要不要重试由调用方按现场清。出行、采集这类没有声明范围的调用方不传，按空集算，行为不变。
     */
    default Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid,
            DeclaredCells declared, long walkBudgetTicks) {
        return toward(target, permissions, avoid, walkBudgetTicks);
    }

    /**
     * 同上，靠近过程里要跟着任务结果走的事实（要挖的方块在脚下、旁边站不了就地挖，下面是什么）
     * 记进这份任务记账口。默认实现收不到这些事实，只有生产实现记。
     */
    default Action toward(ApproachTarget target, Permissions permissions, TaskRecords records) {
        return toward(target, permissions);
    }

    /**
     * 刚结束的这一趟靠近里，带人走位时垫下的临时方块格（本趟或最近一趟；没垫过给空列表）。
     * 走近要爬高、够悬空站位时走路引擎会自己垫方块，这些不在调用方的计划里，但已经落在世界里——
     * 调用方（施工砌筑）在靠近收场后把它读走、记进自己的目标结算，玩家才知道多出来的是哪几块、
     * 收不收回另由调用方定。默认实现读不到走路引擎的账，只有生产实现有。
     */
    default List<BlockPos> placedDuringCurrentApproach() {
        return List.of();
    }
}
