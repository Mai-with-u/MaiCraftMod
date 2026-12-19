// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashLink;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashedCreature;

/**
 * 随行实体：travel 步行期间被角色拴绳牵着的实体（拴绳者是角色本人的被拴实体）。
 * 起步扫身边已加载区认出它们，多头并牵全部计入、按最难跟上的那只配速与预测；
 * 拴在栏结上的不算随行（不会跟着走），只提醒一句。判据是拴绳连接关系，不是主手物品。
 */
public record LeashCompanion(UUID entityId, String type, String at, double distance,
        double x, double y, double z, boolean inWater, boolean panicking) {

    /** 这趟随行的收场：随行实体后来怎么样了。 */
    public enum Ending {
        /** 一直跟着，到达时还在身边。 */
        ARRIVED("跟随到达"),
        /** 停车、倒退、换路等恢复后仍走不回来，出行按没走到收场时它没跟上。 */
        LEFT_BEHIND("走不下去"),
        /** 原版把绳拉断（或分不清断绳与解绳而背包里没有多出拴绳）：拴绳掉在它最后所在的位置。 */
        SNAPPED("断绳"),
        /** 别的连接消失：不见踪影（死亡、跨维度、不在加载区）、它上了载具、手动解绳拴绳回了背包。 */
        LINK_GONE("其他连接消失"),
        /** 行程提前停下或被取消时它还拴在角色手里：绳没断，牲口就在现场。 */
        STILL_TETHERED("行程停下时还在牵着");

        private final String word;

        Ending(String word) {
            this.word = word;
        }

        /** 结果说明里的一句话写法。 */
        public String word() {
            return word;
        }
    }

    /**
     * 一只随行实体在结果细节里的一行：编号、类型、最后目击位置、结束原因、拴绳物品去向。
     * 到达与牵行现场分开：到达照报，这只跟没跟上是牵行现场，两个结论各自成立。
     *
     * @param id         随行实体的编号
     * @param type       生物类型 ID（拴的是哪只猪）
     * @param lastSeenAt 最后一次看得到它的坐标；看不到时写明什么时候还在身边
     * @param ending     结束原因
     * @param leadWhere  拴绳物品去向（掉在它最后所在的位置 / 回到了背包 / 还拴着）
     */
    public record Report(UUID id, String type, String lastSeenAt, Ending ending, String leadWhere) {}

    /**
     * 起步扫描的结论：谁算随行实体、谁拴在栏结上要提醒。
     *
     * @param led    拴绳者是角色本人的被拴实体，全计入选随行
     * @param onKnot 身边拴在栏结上的动物：不随行，走远会把绳拉断，报事实不拦行程
     */
    public record Selection(List<LeashCompanion> led, List<LeashedCreature> onKnot) {}

    /** 起步判断（纯函数）：扫身边被拴生物，按拴绳连接挑出随行实体与栏结上的动物。 */
    public static Selection scan(List<LeashedCreature> around) {
        List<LeashCompanion> led = new ArrayList<>();
        List<LeashedCreature> onKnot = new ArrayList<>();
        for (LeashedCreature found : around) {
            if (found.link() == null) continue;
            if (found.holderIsSelf()) {
                led.add(of(found));
            } else if (found.link().holderIsFenceKnot()) {
                onKnot.add(found);
            }
        }
        return new Selection(led, onKnot);
    }

    /** 从拴绳读数落成随行实体：距离取连接里读到的离角色的远近。 */
    public static LeashCompanion of(LeashedCreature found) {
        LeashLink link = found.link();
        return new LeashCompanion(found.entityId(), found.type(), found.at(),
                link == null ? 0 : link.distance(),
                found.x(), found.y(), found.z(), found.inWater(), found.panicking());
    }

    /** 多头并牵按离得最远、最难跟上的那只配速与判断。 */
    public static Optional<LeashCompanion> farthest(List<LeashCompanion> companions) {
        LeashCompanion best = null;
        for (LeashCompanion companion : companions) {
            if (best == null || companion.distance() > best.distance()) {
                best = companion;
            }
        }
        return Optional.ofNullable(best);
    }
}
