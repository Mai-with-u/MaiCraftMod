// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.permission;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 读生物处境的只读接口：一只生物是玩家的吗、敌对吗、有名字吗、被谁驯服了、拴着绳吗、在围栏里吗。
 *
 * <p>"围栏里"需要一个统一的看法（脚下与四周是什么、圈了多大致算圈养），游戏接口层还没有这个视图，
 * 先以这个接口留位，实现留给游戏接口层轨；实现到位之前，行为层拿不到处境就按受保护处理。
 */
public interface ReadsCreatureSituation {

    /** 一只生物的处境；认不出（走远了、没了）返回空。 */
    Optional<CreatureSituation> situationOf(UUID entityId);

    /**
     * 身边已加载区里每只被拴着的生物：编号、类型、在哪、拴绳连接（拴绳者是谁、离角色多远）、
     * 拴绳者是不是角色本人。出行起步认"我牵着谁"用它，逐项处境与拴绳事实读的是同一处。
     * 读不到现场（角色不在线、世界没就绪）时为空，调用方按身边没有被拴生物算。
     */
    default List<LeashedCreature> leashedAround() {
        return List.of();
    }

    /**
     * 之后逐刻追问某一只被拴生物的现状：还在（带拴绳连接）吗、拴绳者还是本人吗。
     * 那只生物不在加载区或已经没了时返回空——与"还在但没被拴着"（link 为 null）分开，
     * 两种情况接下来要做的事不同。
     */
    default Optional<LeashedCreature> leashedNow(UUID entityId) {
        return Optional.empty();
    }

    /**
     * 一次追问手里每一只被拴生物的现状：逐刻牵着几只动物赶路时用它，实现在有实体表的那一侧
     * 覆写成一遍扫描读全部，别逐只各扫一遍全量实体表（每刻多几遍全量扫描就是进服卡顿的量级）。
     * 缺省实现逐个调 {@link #leashedNow(UUID)} 兜底。
     */
    default Map<UUID, Optional<LeashedCreature>> leashedNow(Collection<UUID> entityIds) {
        Map<UUID, Optional<LeashedCreature>> readings = new HashMap<>();
        for (UUID entityId : entityIds) {
            readings.put(entityId, leashedNow(entityId));
        }
        return readings;
    }

    /**
     * 每只随行实体能不能自己走到角色下一步位置附近：按原版寻路给它算一条到"离目标 2 格处"的路，
     * 水里没有陆路、被墙和超过 1 格的坎挡住、没在寻路状态或受击恐慌时算走不了。
     * 只读判断，不改变生物的寻路目标；读不到现场时按"不能证明走不了"放行，由上层按现场停步。
     *
     * @param entityIds 要问的随行实体
     * @param x         角色下一步位置的脚位 X
     * @param y         角色下一步位置的脚位 Y
     * @param z         角色下一步位置的脚位 Z
     */
    default Map<UUID, Boolean> canFollowTo(Collection<UUID> entityIds, double x, double y, double z) {
        Map<UUID, Boolean> readings = new HashMap<>();
        for (UUID entityId : entityIds) {
            readings.put(entityId, true);
        }
        return readings;
    }

    /** 一步读全：手里每只随行实体的现状与按下一步位置试算的可跟随路径。 */
    record LeashReadings(Map<UUID, Optional<LeashedCreature>> sightings, Map<UUID, Boolean> reachable) {}

    /**
     * 一次批量追问手里每只随行实体的现状，并按角色下一步位置试算它们还能不能自己走到身边。
     * 有实体表的一侧覆写成一遍扫描读全，避免每刻把实体表扫两遍；缺省实现分别走两个读法兜底。
     */
    default LeashReadings leashReadings(Collection<UUID> entityIds, double x, double y, double z) {
        return new LeashReadings(leashedNow(entityIds), canFollowTo(entityIds, x, y, z));
    }

    /**
     * 一只被拴生物的读数：拴绳连接在 {@code link} 里（拴绳者是谁、离角色多远）。
     * {@code link} 为 null 表示这只生物还在加载区里，但此刻没被拴着（解了绳或绳断了）；
     * {@code holderIsSelf} 标出拴绳者是不是角色本人——判断"我牵着谁"的是连接关系，不是主手物品。
     *
     * @param entityId     这只生物的编号
     * @param type         生物类型 ID（如 minecraft:pig）
     * @param at           它所在格（短写法 "x, y, z"）
     * @param link         拴绳连接；没被拴着为 null
     * @param holderIsSelf 拴绳者是不是角色本人
     * @param x            脚位 X
     * @param y            脚位 Y
     * @param z            脚位 Z
     * @param inWater      此刻是不是在水里（普通陆行寻路走不了水，只能靠浮力和弹力）
     * @param panicking    此刻是不是受伤恐慌（恐慌时 6 格内的随行跟随寻路会跳过）
     */
    record LeashedCreature(UUID entityId, String type, String at, LeashLink link, boolean holderIsSelf,
            double x, double y, double z, boolean inWater, boolean panicking) {

        /** 只带位置未知的旧读数：行为层按距离线判断，不参与下一步预测。 */
        public LeashedCreature(UUID entityId, String type, String at, LeashLink link, boolean holderIsSelf) {
            this(entityId, type, at, link, holderIsSelf, 0, 0, 0, false, false);
        }
    }

    /**
     * 一只可驯服生物被谁驯服了：原版狼、猫、马、鹦鹉与继承原版可驯服生物的模组生物（车万女仆的女仆）都一样认。
     * 角色自己驯服的是角色自己的；自家人驯服的照旧按别人的算（自家人只放行取用存储）。
     */
    enum TamedBy {
        /** 驯服者就是角色。 */
        SELF("你的"),
        /** 驯服者是所有者列的自家人。 */
        TRUSTED("自家人的"),
        /** 驯服者是别的玩家。 */
        SOMEONE_ELSE("别人的"),
        /** 没被驯服，或不是可驯服的生物。 */
        NOBODY(null);

        private final String word;

        TamedBy(String word) {
            this.word = word;
        }

        /** observe 实体 traits 里"驯服"一项的写法；没驯服给 null，不写这一项。 */
        public String word() {
            return word;
        }

        /**
         * 按驯服者编号与角色、自家人名单比对：纯函数，离线测试直接给编号。
         *
         * @param owner   生物同步给客户端的驯服者编号；没驯服给 null
         * @param self    角色自己的编号
         * @param trusted 自家人名单
         */
        public static TamedBy of(UUID owner, UUID self, TrustedPlayers trusted) {
            if (owner == null) return NOBODY;
            if (owner.equals(self)) return SELF;
            return trusted.includes(owner.toString()) ? TRUSTED : SOMEONE_ELSE;
        }
    }

    /**
     * 一条拴绳连接：拴绳者是哪个实体、是不是栏结、被拴的生物离角色多远。
     * 距离是三维直线距离，与原版拴绳每刻的判断用同一种量法。
     *
     * @param holderId           拴绳者的实体编号；拴在栏结上时是栏结自己的编号
     * @param holderIsFenceKnot  拴绳者是不是栏结（拴在栏结上的动物不会跟着走）
     * @param distance           被拴的生物离角色多少格（三维直线距离）
     */
    record LeashLink(UUID holderId, boolean holderIsFenceKnot, double distance) {}

    /**
     * 一只生物的处境。
     *
     * @param player      是不是一位玩家；对玩家动手不归 fight 之外的任何许可管
     * @param hostileMob  是不是敌对生物（僵尸、骷髅这类）
     * @param named       有没有起过名字（名牌、命名牌）
     * @param tamed       有没有被驯服（不管是谁驯服的）
     * @param leashed     有没有拴着绳
     * @param leashLink   拴绳连接（拴绳者是谁、离角色多远）；没拴绳、或拴着但一时读不到拴绳者为 null
     * @param inEnclosure 在不在围栏、栏圈这类圈养设施里（围栏里的牲畜是别人的）
     * @param inVehicle   是不是被放在船或矿车里
     * @param tamedBy     被谁驯服了
     */
    record CreatureSituation(boolean player, boolean hostileMob,
            boolean named, boolean tamed, boolean leashed, LeashLink leashLink,
            boolean inEnclosure, boolean inVehicle, TamedBy tamedBy) {

        public CreatureSituation {
            // 只说了"驯服了"没说是谁的，按别人的算：拿不准就不当自己的。
            if (tamedBy == null) tamedBy = tamed ? TamedBy.SOMEONE_ELSE : TamedBy.NOBODY;
            tamed = tamed || tamedBy != TamedBy.NOBODY;
        }

        public CreatureSituation(boolean player, boolean hostileMob, boolean named, boolean tamed, boolean leashed,
                                 boolean inEnclosure, boolean inVehicle, TamedBy tamedBy) {
            // 只知道拴着、读不到拴绳者是谁的旧调用方：连接细节按没有算。
            this(player, hostileMob, named, tamed, leashed, null, inEnclosure, inVehicle, tamedBy);
        }

        public CreatureSituation(boolean player, boolean hostileMob, boolean named, boolean tamed, boolean leashed,
                                 boolean inEnclosure, boolean inVehicle) {
            this(player, hostileMob, named, tamed, leashed, inEnclosure, inVehicle, null);
        }

        public CreatureSituation(boolean player, boolean hostileMob, boolean named, boolean tamed, boolean leashed,
                                 boolean inEnclosure) {
            this(player, hostileMob, named, tamed, leashed, inEnclosure, false, null);
        }

        /**
         * 有没有哪条占着"这是有主的"的理由：有名字、被驯服、拴着绳、圈养着、被放在船或矿车里（玩家运牲口才这么放），
         * 占上一条就不伤它。角色自己驯服的也算有主：打它、为掉落杀它照样要点名放开。
         */
        public boolean bondedToSomeone() {
            return named || tamed || leashed || inEnclosure || inVehicle;
        }

        /**
         * 对它用东西、喂、骑、抱、开它的界面、存取它身上的东西时，它算不算别人的：角色自己驯服的不算，
         * 它有名字、拴着绳、在围栏里也一样（那多半是角色自己弄的）；其余照 {@link #bondedToSomeone}。
         */
        public boolean someoneElses() {
            return tamedBy != TamedBy.SELF && bondedToSomeone();
        }
    }
}
