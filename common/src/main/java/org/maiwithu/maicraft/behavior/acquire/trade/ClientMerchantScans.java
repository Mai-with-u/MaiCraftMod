// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.trade;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.world.entity.player.Player;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.game.world.WorldEntities;

/**
 * 商人扫描的读取接口：把角色周围认得的村民逐只读一遍，只留下点开会有交易界面的那些。
 *
 * <p>右键能不能开出交易界面是游戏事实：幼年村民、无业的村民和傻子（一生不干活的那个职业）
 * 都开不出界面，只有成年、有业的村民与流浪商人能交易。职业数据随实体同步到客户端，读得到。
 */
public final class ClientMerchantScans implements ScansMerchants {

    private final Supplier<PlayerContext> context;

    public ClientMerchantScans(Supplier<PlayerContext> context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    @Override public List<MerchantSpot> merchants(WorldPosition center, int radiusBlocks) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            return List.of();
        }
        Level level = current.gameLevel();
        List<MerchantSpot> found = new ArrayList<>();
        // 半径过滤在遍历入口里按实体坐标做，圆心取目标格中心；这里只留村民类型的额外匹配。
        for (Entity entity : WorldEntities.loaded(level,
                new Vec3(center.x() + 0.5, center.y() + 0.5, center.z() + 0.5), radiusBlocks)) {
            if (!(entity instanceof AbstractVillager villager)) continue;
            found.add(new MerchantSpot(entity.getId(), entity.getUUID(),
                    WorldPosition.here((int) Math.floor(entity.getX()), (int) Math.floor(entity.getY()),
                            (int) Math.floor(entity.getZ())),
                    describe(villager), villager.isBaby(), canTrade(villager), villager.isSleeping()));
        }
        Player player = current.player();
        found.sort(Comparator.comparingDouble(spot -> {
            Entity entity = level.getEntity(spot.entityId());
            return entity == null || player == null ? Double.MAX_VALUE : entity.distanceToSqr(player);
        }));
        return List.copyOf(found);
    }

    // 右键能不能开出交易界面是游戏事实：幼年开不出；成年村民里无业与傻子（一生不干活的职业）也开不出。
    private static boolean canTrade(AbstractVillager villager) {
        if (villager.isBaby()) return false;
        return !(villager instanceof Villager grown)
                || (grown.getVillagerData().getProfession() != VillagerProfession.NONE
                && grown.getVillagerData().getProfession() != VillagerProfession.NITWIT);
    }

    private static String describe(AbstractVillager villager) {
        if (villager instanceof Villager grown) {
            VillagerProfession profession = grown.getVillagerData().getProfession();
            if (profession == VillagerProfession.NONE) return "无业的村民";
            if (profession == VillagerProfession.NITWIT) return "傻子村民";
            return BuiltInRegistries.VILLAGER_PROFESSION.getKey(profession).getPath() + " 村民";
        }
        return "流浪商人";
    }
}
