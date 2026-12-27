// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import org.maiwithu.maicraft.kernel.result.TaskResult;

import java.util.List;
import java.util.Objects;

/**
 * 一条任务事件：目标开始、向 LLM 提问、暂停、解除暂停、sequence 的一步结束、目标结束，
 * 或者角色自己处理不了的生存需求。
 *
 * <p>事件只说发生了什么。问题的选项、结果里的全部变化，由 LLM 按编号去查目标运行；
 * 事件被挤出事件流也不会丢掉这些事实。
 *
 * @param cursor    在事件流里的序号，从 1 开始递增
 * @param kind      发生了什么
 * @param goalRunId 相关的目标运行编号；和目标无关的事件为 -1。sequence 里某一步的事件记在整个 sequence 的编号上，
 *                  LLM 只认识自己下达的那个编号
 * @param message   一句话，例如问题的原文、结果的一句话结论
 * @param status    目标或某一步结束时的结果状态；其余事件为 null
 * @param selfBrief 目标或某一步结束那一刻角色的一行自身摘要（在哪、血、饱食、氧气、主手、开着的界面）；
 *                  其余事件、或结束时读不到角色时为 null
 * @param readyNow  sequence 的一步做完时，后面还没开始的步骤里此刻不用走路就能做的那几步；其余事件为空
 * @param facts     附带的结构化事实（例如饿急了从别人的箱子拿了什么）；没有为 null
 * @param ability   目标的事件说的是哪个能力（能力 ID，和 execute 时传的一样；sequence 的一步是那一步的能力）：
 *                  宿主按它认，不解析消息开头；生存需求、死亡恢复决策这些不挂在能力上的事件为 null
 */
public record TaskEvent(long cursor, Kind kind, long goalRunId, String message, TaskResult.Status status,
                        String selfBrief, List<ReadyStep> readyNow, EventFacts facts, String ability,
                        String playId, int revision) {

    /** 不关联角色现场的独立事件。 */
    public TaskEvent(long cursor, Kind kind, long goalRunId, String message, TaskResult.Status status,
                     String selfBrief, List<ReadyStep> readyNow, EventFacts facts, String ability) {
        this(cursor, kind, goalRunId, message, status, selfBrief, readyNow, facts, ability, null, 0);
    }

    /** 事件发出的一刻记下现场，读日志时角色可能早已重登。 */
    TaskEvent at(String play, int version) {
        return new TaskEvent(cursor, kind, goalRunId, message, status, selfBrief, readyNow, facts, ability, play, version);
    }

    /**
     * sequence 后面还没开始的一步，此刻不用走路就能做。
     *
     * @param step    第几步（从 1 数）
     * @param ability 能力
     * @param purpose 这一步写的目的；没写为 null
     * @param how     估算说的怎么弄
     */
    public record ReadyStep(int step, String ability, String purpose, String how) {

        /** 和步骤结束事件同一种叫法："第 4 步（maicraft:obtain，做木剑）"。 */
        public String label() {
            return "第 " + step + " 步（" + ability + (purpose == null || purpose.isBlank() ? "" : "，" + purpose) + "）";
        }
    }

    /** 发生了什么。 */
    public enum Kind {
        /** 目标开始推进。 */
        STARTED,
        /** 向 LLM 提问了，回答之前这个目标不往下做。 */
        ASKED,
        /** 目标暂停：被要求暂停，或者重启后恢复为暂停。 */
        PAUSED,
        /** 解除暂停，接着推进。 */
        RESUMED,
        /** sequence 里的一步结束了。 */
        STEP_FINISHED,
        /** 目标结束，完整结果按编号查。 */
        FINISHED,
        /** 目标长时间没有任何新事件仍未结束：没有终态也没有动静，agent 好提前处置，不用干等。 */
        STALLED,
        /** 临时任务开始：生存需求自己派活（自卫、回洞、退开）顶上，主任务让路。 */
        TEMPORARY_TASK_STARTED,
        /** 临时任务结束：威胁解除或条件恢复，主任务接着做。 */
        TEMPORARY_TASK_FINISHED,
        /** 角色自己处理不了的生存需求，例如饿了、身上没吃的、也弄不到。 */
        NEED_UNHANDLED,
        /** 角色死了：血量见底进了死亡流程，循环停摆只报这一条，等重生。 */
        CHARACTER_DIED,
        /** 死亡恢复决策已经执行：重生或观战的请求发出去了，或任务已取消；做了什么在消息里。 */
        DEATH_RECOVERY_APPLIED,
        /** 在用的工具或盔甲耐久打空消灭了：坏的是哪一件、在哪个槽位、满耐久多少在消息里。 */
        GEAR_BROKEN,
        /** 角色身上有事要 LLM 知道（快溺水、装备快坏、黑暗里反复挨打……），或这条提醒撤下了；证据在 observe(self) 的 reminders。 */
        REMINDER,
        /** 探索途中的发现：看见什么、在哪，一句话在消息里；同一条发现只发一条，完整的清单在探索结果里。 */
        DISCOVERED,
        /**
         * 刚才挨了一阵打：同一个来源（攻击者或伤害类型）连着挨的算一段，不分开始结束，一段一条；
         * 谁、什么伤、几下、掉了多少、还剩多少在消息里，没收到伤害包的写明只看到血掉了。
         */
        HURT,
        /** 换了维度：从哪到哪、落在哪在消息里（走门过去、重生到另一个维度都算）。 */
        DIMENSION_CHANGED,
        /**
         * 跟随的状况变了：跟不过去停下等、跟丢了在找、又跟上了、跟着过门、上下他那辆载具、开始与结束帮他打；
         * 发生了什么、他在哪、我在哪在消息里。角色不因这条停下等回答，照常跟着。
         */
        FOLLOW_STATUS,
        /**
         * 天色变了：天黑（到了能睡的时间）、天亮（过了能睡的时间）、开始下雨、雨停，只在变的那一刻发一条；
         * 此刻的时间与天气在消息里。没有昼夜的维度不发。
         */
        SKY_CHANGED,
        /**
         * 计时到点：LLM 自己设下的计时到了（不占身体，角色这期间照常干别的）；
         * 计时编号、设时写的备注、设了多少秒、到点时的游戏时间在消息里。
         */
        TIMER_DUE,
        /**
         * 被别人放的方块封死在小坑里，按卡坑脱困挖开了别人放的普通方块：那次脱困一收场（出了坑或走不通）当场发一条；
         * 在哪被封住、挖了谁的几格、出没出来在消息里，逐格的明细在出行结果的 others_blocks_broken。
         */
        OTHERS_BLOCKS_BROKEN,
        /**
         * 饿到危险线、身上和能用的箱子里都没口粮，从别人的箱子拿了刚好够的口粮：每确认拿到一次发一条；
         * 谁的、在哪、拿了什么几件、当时多饿在消息里，按字段的在附带的 others_food_taken。
         */
        OTHERS_FOOD_TAKEN,
        /**
         * 别的玩家冲角色做的肢体动作：蹲起、挥手、拍一下、拿出东西、点头、摇头、原地跳、扔东西、走开又回头。
         * 按人归成一段发一条，拍一下当刻发；谁、做了什么、几下、对着谁、在哪在消息里，是谁在附带的 player 里。
         */
        PLAYER_BODY_LANGUAGE,
        /**
         * 别的玩家用了一下机器与机关（拉了拉杆、按了按钮、开了机器或箱子的界面）：服务端推来的事实，
         * 按人与方块合并成一条；谁、对哪台机器、连着几下、在哪在消息里，明细在附带的 player_block_use 里。
         * 开门、踩压力板这类环境动作不报；只推感知范围内的事，与目标无关不带 goal_id。
         */
        PLAYER_BLOCK_USE,
        /**
         * 从别人放的容器里取放东西、拆掉或改动别人放的方块：确认发生后发一条，归属不拦动作，宿主按它知情；
         * 做了什么、谁放的、在哪、几件或几格在附带的 others_things 里。
         */
        OTHERS_THINGS_TOUCHED,
        /**
         * 打开战利品容器（natural_loot 或 no_record）看到稀罕贵重物品（precious）时发出的里程碑事件：
         * 同一只容器同一样东西按世界记忆上回看到的内容去重只报一次，开出了什么与拿走几件在附带的 rare_loot 里。
         */
        RARE_LOOT_FOUND,
        /**
         * 在眼前视野里亲眼看见罕见目标（Boss 级强敌或露在外面的天然稀有矿脉）：
         * 同一只 Boss 或同一处矿脉去重只报一次，是什么、几块、在哪在消息与附带的 rare_sighting 里。
         */
        RARE_SIGHTING,
        /**
         * 角色朝某位玩家扔出了物品（只对确认从背包扣减的数量发出，未确认的不算）：
         * 如实记录朝谁扔出了什么几件、扔出时角色在哪，不假定对方已捡起；
         * 对方名字、UUID、扔出坐标与物品清单在附带的 items_tossed 里。
         */
        ITEMS_TOSSED,
        /**
         * 角色上线开始本趟会话：标明当前运行模式（客户端或服务端角色）、上线原因及归档锚点，
         * 供外部 Agent 对齐在线态与长期记忆时间线。
         */
        SESSION_STARTED,
        /**
         * 角色结束或交接本趟会话（真人客户端接管、达到运行上限或主动休眠）：
         * 附带归档锚点与本趟会话摘要，供外部长期记忆系统在收尾时归档经历。
         */
        SESSION_HANDOVER,
        /**
         * 世界记忆发生重要变化（新增或修改地标、完工建筑、新建机器档案）：
         * 附带归档锚点与语义摘要，坐标明细仍留在世界存储中。
         */
        WORLD_MEMORY_CHANGED,
        /**
         * 服务器上有其他玩家进服（服务端角色自己上下线走 session_started/session_handover，不发这条）：
         * 是谁在附带的 player 里；角色休眠离线期间发生的一样照记。
         */
        PLAYER_JOINED,
        /** 服务器上有其他玩家退服：是谁在附带的 player 里；角色休眠离线期间发生的一样照记。 */
        PLAYER_LEFT,
        /** 一步开始执行，沿用整件任务的编号，能力取当前这一步。 */
        STEP_STARTED
    }

    /** 不附自身摘要的事件：开始、提问、暂停、生存需求这些都是这一种。 */
    public TaskEvent(long cursor, Kind kind, long goalRunId, String message, TaskResult.Status status) {
        this(cursor, kind, goalRunId, message, status, null);
    }

    /** 不带"后面哪几步现在就能做"的事件：除了 sequence 的一步做完，都是这一种。 */
    public TaskEvent(long cursor, Kind kind, long goalRunId, String message, TaskResult.Status status,
                     String selfBrief) {
        this(cursor, kind, goalRunId, message, status, selfBrief, List.of());
    }

    /** 不附结构化事实的事件：除了要宿主按字段处理的几种，都是这一种。 */
    public TaskEvent(long cursor, Kind kind, long goalRunId, String message, TaskResult.Status status,
                     String selfBrief, List<ReadyStep> readyNow) {
        this(cursor, kind, goalRunId, message, status, selfBrief, readyNow, null);
    }

    /** 不说是哪个能力的事件：生存需求、死亡恢复决策这些不挂在目标的能力上。 */
    public TaskEvent(long cursor, Kind kind, long goalRunId, String message, TaskResult.Status status,
                     String selfBrief, List<ReadyStep> readyNow, EventFacts facts) {
        this(cursor, kind, goalRunId, message, status, selfBrief, readyNow, facts, null);
    }

    public TaskEvent {
        readyNow = readyNow == null ? List.of() : List.copyOf(readyNow);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(message, "message");
        if (cursor < 1) throw new IllegalArgumentException("事件序号从 1 开始：" + cursor);
    }
}
