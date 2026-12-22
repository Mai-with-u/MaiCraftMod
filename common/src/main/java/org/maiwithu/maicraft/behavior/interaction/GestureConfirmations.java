// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 按手势取确认条件：手上是什么、效果落在哪，决定这次右键怎样算生效。
 *
 * <p>确认条件本身由游戏接口层的工厂提供（手上物品变了、方块变过了、界面开了、火出现了），
 * 这里按 {@link ItemUseAim} 的结论把它们组合起来：一种证据可能被客户端预测掩盖，
 * 几种证据有一项成立就算生效，都还等着才继续等。组合与「过期即没生效」也用游戏接口层
 * 的同一份工厂，不在这里另写一份。
 */
public final class GestureConfirmations {

    private GestureConfirmations() {}

    /**
     * 按手势结论取确认条件。
     *
     * @param confirmation 手势的生效方式
     * @param aim          瞄准决定（点哪格、效果落在哪格）
     * @param hand         用的是哪只手
     * @param handBefore   出手前手上的东西
     * @param targetBefore 出手前目标格的状态；目标是实体时传 null
     * @param menuIdBefore 出手前的界面编号；用它认"点开了新界面"这条证据
     */
    public static InteractionConfirmation forGesture(ItemUseAim.Confirmation confirmation, BlockPos effectCell,
            InteractionHand hand, ItemStack handBefore, BlockState targetBefore, int menuIdBefore) {
        return forGesture(confirmation, effectCell, hand, handBefore, targetBefore, menuIdBefore, null, null);
    }

    /**
     * 同上，带上出手前角色骑乘实体编号：右键坐垫等不改方块、不开界面、不换手的座具方块时，
     * 角色坐上去（骑乘实体变更）同样算确认生效。
     */
    public static InteractionConfirmation forGesture(ItemUseAim.Confirmation confirmation, BlockPos effectCell,
            InteractionHand hand, ItemStack handBefore, BlockState targetBefore, int menuIdBefore,
            Integer vehicleIdBefore) {
        return forGesture(confirmation, effectCell, hand, handBefore, targetBefore, menuIdBefore,
                vehicleIdBefore, null);
    }

    /**
     * 同上，支持自定义方块读取器（用于挂载在子世界里的方块）：方块状态变化从子世界读取而不是主世界，
     * 同时覆盖界面打开、主手变化与骑乘实体变更（坐上子世界坐垫）。
     */
    public static InteractionConfirmation forSubWorldGesture(ItemUseAim.Confirmation confirmation, BlockPos effectCell,
            InteractionHand hand, ItemStack handBefore, BlockState targetBefore, int menuIdBefore,
            Integer vehicleIdBefore, Function<PlayerContext, BlockState> subWorldBlockReader) {
        return forGesture(confirmation, effectCell, hand, handBefore, targetBefore, menuIdBefore,
                vehicleIdBefore, subWorldBlockReader);
    }

    private static InteractionConfirmation forGesture(ItemUseAim.Confirmation confirmation, BlockPos effectCell,
            InteractionHand hand, ItemStack handBefore, BlockState targetBefore, int menuIdBefore,
            Integer vehicleIdBefore, Function<PlayerContext, BlockState> blockReader) {
        // 放置类（放船、放床这类放出去手上少一个或目标格变样的手势）：确认窗过期而证据一样都没出现，
        // 就能断定没生效；船漂在深水上放不出去、床被两格碰撞挡住这类静默失败由此如实浮出来。
        boolean placement = confirmation == ItemUseAim.Confirmation.OWN_USE_TAKES_EFFECT
                || confirmation == ItemUseAim.Confirmation.TARGET_OR_HAND_CHANGES;
        return forGesture(confirmation, effectCell, hand, handBefore, targetBefore, menuIdBefore,
                vehicleIdBefore, blockReader, null, placement);
    }

    /**
     * 同上，再接一条调用方补的确认证据，并可改掉「过期即没生效」的断定：
     * 右键效果只落在方块实体里的方块（手摇曲柄的旋转、置物台空手取物）补上方块实体数据变化这条证据；
     * 这类方块出手后没有客户端可见变化不代表没生效（曲柄连转的第二下连方块实体都未必重新同步），
     * 传 allowExpiryAsNotApplied=false 让过期按没能确认交回，不冒充「没生效」。
     */
    public static InteractionConfirmation forGesture(ItemUseAim.Confirmation confirmation, BlockPos effectCell,
            InteractionHand hand, ItemStack handBefore, BlockState targetBefore, int menuIdBefore,
            Integer vehicleIdBefore, InteractionConfirmation extraEvidence, boolean allowExpiryAsNotApplied) {
        boolean placement = confirmation == ItemUseAim.Confirmation.OWN_USE_TAKES_EFFECT
                || confirmation == ItemUseAim.Confirmation.TARGET_OR_HAND_CHANGES;
        return forGesture(confirmation, effectCell, hand, handBefore, targetBefore, menuIdBefore,
                vehicleIdBefore, null, extraEvidence, placement && allowExpiryAsNotApplied);
    }

    private static InteractionConfirmation forGesture(ItemUseAim.Confirmation confirmation, BlockPos effectCell,
            InteractionHand hand, ItemStack handBefore, BlockState targetBefore, int menuIdBefore,
            Integer vehicleIdBefore, Function<PlayerContext, BlockState> blockReader,
            InteractionConfirmation extraEvidence, boolean expiryMeansNotApplied) {
        List<InteractionConfirmation> checks = new ArrayList<>();
        // 调用方补的证据排最先核对：它认出效果即整条立即生效，不再等世界与手上的变化。
        if (extraEvidence != null) {
            checks.add(extraEvidence);
        }
        switch (confirmation) {
            case HAND_BECOMES_FULL_BUCKET, HAND_EMPTIES_OR_FLUID_APPEARS ->
                checks.add(InteractionConfirmation.heldItemChanged(hand, handBefore));
            // 放船这类：方块不变、界面不开，放出去手上就少一个——手上变了是唯一可等的证据。
            case OWN_USE_TAKES_EFFECT -> checks.add(InteractionConfirmation.heldItemChanged(hand, handBefore));
            case FIRE_APPEARS -> checks.add(InteractionConfirmation.ignitionWorldEffect(effectCell));
            case BLOCK_TURNS_INTO -> {
                if (targetBefore != null) checks.add(blockChanged(effectCell, targetBefore, blockReader));
            }
            case TARGET_OR_HAND_CHANGES -> {
                if (targetBefore != null) checks.add(blockChanged(effectCell, targetBefore, blockReader));
                checks.add(InteractionConfirmation.menuChanged(menuIdBefore));
                checks.add(InteractionConfirmation.heldItemChanged(hand, handBefore));
                // 右键坐垫、椅子等座具方块时方块状态与主手均不变，角色新坐上载具实体即为生效证据。
                checks.add(mountedNewVehicle(vehicleIdBefore));
            }
        }
        InteractionConfirmation combined = checks.size() == 1
                ? checks.getFirst() : InteractionConfirmation.anyOf(checks.toArray(new InteractionConfirmation[0]));
        return expiryMeansNotApplied ? InteractionConfirmation.expiresAsNotApplied(combined) : combined;
    }

    private static InteractionConfirmation blockChanged(BlockPos cell, BlockState before,
            Function<PlayerContext, BlockState> customReader) {
        if (customReader == null) {
            return InteractionConfirmation.blockChanged(cell, before);
        }
        return context -> {
            BlockState live = customReader.apply(context);
            if (live == null) return InteractionConfirmation.Outcome.PENDING;
            return live.equals(before) ? InteractionConfirmation.Outcome.PENDING
                    : InteractionConfirmation.Outcome.APPLIED;
        };
    }

    // 右键座具类方块后服务端下发乘骑关系：当前坐骑存在且不同于出手前坐骑即确认坐上。
    private static InteractionConfirmation mountedNewVehicle(Integer vehicleIdBefore) {
        return context -> {
            if (context.player() == null) return InteractionConfirmation.Outcome.PENDING;
            Entity vehicle = context.player().getVehicle();
            return vehicle != null && !Objects.equals(vehicle.getId(), vehicleIdBefore)
                    ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING;
        };
    }
}
