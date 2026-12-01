// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.touhoulittlemaid;

import java.util.Objects;
import java.util.function.Supplier;

import com.github.tartaricacid.touhoulittlemaid.advancements.maid.TriggerType;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidTaskEnableEvent;
import com.github.tartaricacid.touhoulittlemaid.api.task.IMaidTask;
import com.github.tartaricacid.touhoulittlemaid.client.gui.entity.maid.ai.AIChatScreen;
import com.github.tartaricacid.touhoulittlemaid.client.gui.entity.maid.other.CheckSchedulePosGui;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.MaidConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.MaidSchedule;
import com.github.tartaricacid.touhoulittlemaid.entity.item.EntityBroom;
import com.github.tartaricacid.touhoulittlemaid.entity.item.EntitySit;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.SchedulePos;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.init.InitTrigger;
import com.github.tartaricacid.touhoulittlemaid.network.message.MaidConfigPackage;
import com.github.tartaricacid.touhoulittlemaid.network.message.MaidModelPackage;
import com.github.tartaricacid.touhoulittlemaid.network.message.MaidTaskPackage;
import com.github.tartaricacid.touhoulittlemaid.network.message.ai.OpenMaidAIChatPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import org.maiwithu.maicraft.compat.touhoulittlemaid.MaidActions;
import org.maiwithu.maicraft.compat.touhoulittlemaid.MaidState;

/**
 * 车万女仆的双端写端：客户端模式照旧发送网络包与操作客户端对话框界面；
 * 纯服务端模式下带 {@link ServerPlayer} 直接调用车万女仆公开服务端 API 修改皮肤、工作、驻守、拾取、骑乘与班次，
 * 强依赖客户端屏幕的 AI 对话框操作安全跳过，不触碰任何客户端类。
 */
public final class TouhouLittleMaidActions implements MaidActions {

    private final Supplier<Player> playerSupplier;
    private final boolean serverSide;

    /** 客户端默认构造：沿用客户端网络包与对话框操作，零破坏兼容既有调用方。 */
    public TouhouLittleMaidActions() {
        this(() -> null, false);
    }

    /** 服务端构造：绑定当前服务端角色供给，皮肤、工作与设置修改走服务端权威入口，屏幕交互安全跳过。 */
    public TouhouLittleMaidActions(Supplier<Player> playerSupplier) {
        this(playerSupplier, true);
    }

    private TouhouLittleMaidActions(Supplier<Player> playerSupplier, boolean serverSide) {
        this.playerSupplier = Objects.requireNonNull(playerSupplier, "playerSupplier");
        this.serverSide = serverSide;
    }

    @Override public void openDialog(int entityId) {
        openDialog(playerSupplier.get(), entityId);
    }

    @Override public void openDialog(Player player, int entityId) {
        // AI 对话框强依赖客户端界面：服务端模式安全跳过而不发客户端包。
        if (serverSide || player instanceof ServerPlayer) return;
        PacketDistributor.sendToServer(new OpenMaidAIChatPacket(entityId));
    }

    // 一个字符一个字符交给对话框，和键盘输入的字符事件一样；纯服务端无客户端屏幕时安全跳过。
    @Override public void typeIntoDialog(String text) {
        if (serverSide) return;
        ClientOnly.typeIntoDialog(text);
    }

    @Override public void pressEnterInDialog() {
        if (serverSide) return;
        ClientOnly.pressEnterInDialog();
    }

    @Override public void closeDialog() {
        if (serverSide) return;
        ClientOnly.closeDialog();
    }

    @Override public void setSkin(int entityId, String skinId) {
        setSkin(playerSupplier.get(), entityId, skinId);
    }

    @Override public void setSkin(Player player, int entityId, String skinId) {
        if (player instanceof ServerPlayer serverPlayer) {
            applySkinOnServer(serverPlayer, entityId, skinId);
            return;
        }
        if (serverSide) return;
        PacketDistributor.sendToServer(new MaidModelPackage(entityId, ResourceLocation.parse(skinId)));
    }

    @Override public void setWork(int entityId, String workId) {
        setWork(playerSupplier.get(), entityId, workId);
    }

    @Override public void setWork(Player player, int entityId, String workId) {
        if (player instanceof ServerPlayer serverPlayer) {
            applyWorkOnServer(serverPlayer, entityId, workId);
            return;
        }
        if (serverSide) return;
        PacketDistributor.sendToServer(new MaidTaskPackage(entityId, ResourceLocation.parse(workId)));
    }

    @Override public void setConfig(int entityId, boolean stayInArea, boolean pickup, boolean rideable,
            MaidState.Shift shift) {
        setConfig(playerSupplier.get(), entityId, stayInArea, pickup, rideable, shift);
    }

    @Override public void setConfig(Player player, int entityId, boolean stayInArea, boolean pickup, boolean rideable,
            MaidState.Shift shift) {
        MaidSchedule schedule = toMaidSchedule(shift);
        if (player instanceof ServerPlayer serverPlayer) {
            applyConfigOnServer(serverPlayer, entityId, stayInArea, pickup, rideable, schedule);
            return;
        }
        if (serverSide) return;
        PacketDistributor.sendToServer(new MaidConfigPackage(entityId, stayInArea, pickup, rideable, schedule));
    }

    @Override public void closeSchedulePosScreen() {
        if (serverSide) return;
        ClientOnly.closeSchedulePosScreen();
    }

    // 服务端权威换皮肤：遵守主人归属与服主换模型配置开关，禁止时发系统消息给角色以便调用方识别拒绝原因。
    private static void applySkinOnServer(ServerPlayer sender, int entityId, String skinId) {
        Entity entity = sender.level().getEntity(entityId);
        if (!(entity instanceof EntityMaid maid) || !maid.isOwnedBy(sender)) return;
        ResourceLocation parsed = ResourceLocation.tryParse(skinId);
        if (parsed == null) return;
        if (sender.isCreative() || MaidConfig.MAID_CHANGE_MODEL.get()) {
            maid.setIsYsmModel(false);
            maid.setModelId(parsed.toString());
            InitTrigger.MAID_EVENT.get().trigger(sender, TriggerType.CHANGE_MAID_MODEL);
        } else {
            sender.sendSystemMessage(Component.translatable("message.touhou_little_maid.change_model.disabled"));
        }
    }

    // 服务端权威切换女仆工作：复核主人归属、启用事件与条件，通过后切换并触发对应进度。
    private static void applyWorkOnServer(ServerPlayer sender, int entityId, String workId) {
        Entity entity = sender.level().getEntity(entityId);
        if (!(entity instanceof EntityMaid maid) || !maid.isOwnedBy(sender)) return;
        ResourceLocation uid = ResourceLocation.tryParse(workId);
        if (uid == null) return;
        IMaidTask task = TaskManager.findTask(uid).orElse(TaskManager.getIdleTask());
        if (task != TaskManager.getIdleTask()
                && NeoForge.EVENT_BUS.post(new MaidTaskEnableEvent(task, maid)).isCanceled()) {
            return;
        }
        if (!task.isEnable(maid)) return;
        maid.setTask(task);
        if (!TaskManager.getIdleTask().equals(task)) {
            InitTrigger.MAID_EVENT.get().trigger(sender, TriggerType.SWITCH_TASK);
        }
    }

    // 服务端权威修改驻守、拾取、骑乘与班次：完全复刻车万女仆服务端包的归属、跨维度与 32 格距离校验。
    private static void applyConfigOnServer(ServerPlayer sender, int entityId, boolean home, boolean pickup,
            boolean rideable, MaidSchedule schedule) {
        Entity entity = sender.level().getEntity(entityId);
        if (!(entity instanceof EntityMaid maid) || !maid.isOwnedBy(sender)) return;
        if (maid.isHomeModeEnable() != home) {
            applyHomeMode(sender, maid, home);
        }
        if (maid.isPickup() != pickup) {
            maid.setPickup(pickup);
        }
        if (maid.isRideable() != rideable) {
            maid.setRideable(rideable);
            Entity vehicle = maid.getVehicle();
            if (!rideable && vehicle != null && !isKeepRidingVehicle(vehicle)) {
                maid.stopRiding();
            }
        }
        if (maid.getSchedule() != schedule) {
            maid.setSchedule(schedule);
            maid.getSchedulePos().restrictTo(maid);
            if (maid.isHomeModeEnable()) {
                BehaviorUtils.setWalkAndLookTargetMemories(maid, maid.getRestrictCenter(), 0.7f, 3);
            }
            InitTrigger.MAID_EVENT.get().trigger(sender, TriggerType.SWITCH_SCHEDULE);
        }
    }

    private static void applyHomeMode(ServerPlayer sender, EntityMaid maid, boolean home) {
        if (home) {
            SchedulePos schedulePos = maid.getSchedulePos();
            if (schedulePos.isConfigured()) {
                ResourceLocation dimension = schedulePos.getDimension();
                if (!dimension.equals(maid.level().dimension().location())) {
                    sender.sendSystemMessage(Component.translatable(
                            "message.touhou_little_maid.check_schedule_pos.dimension"));
                    return;
                }
                BlockPos nearestPos = schedulePos.getNearestPos(maid);
                if (nearestPos != null && nearestPos.distSqr(maid.blockPosition()) > 32 * 32) {
                    sender.sendSystemMessage(Component.translatable(
                            "message.touhou_little_maid.check_schedule_pos.too_far"));
                    return;
                }
            }
            schedulePos.setHomeModeEnable(maid, maid.blockPosition());
        } else {
            maid.restrictTo(BlockPos.ZERO, MaidConfig.MAID_NON_HOME_RANGE.get());
        }
        maid.setHomeModeEnable(home);
    }

    // 坐垫与飞行中的扫帚不因关闭骑乘开关而强行脱离，与车万女仆原生规则一致。
    private static boolean isKeepRidingVehicle(Entity vehicle) {
        return vehicle instanceof EntitySit || (vehicle instanceof EntityBroom broom && !broom.onGround());
    }

    private static MaidSchedule toMaidSchedule(MaidState.Shift shift) {
        return switch (shift) {
            case DAY -> MaidSchedule.DAY;
            case NIGHT -> MaidSchedule.NIGHT;
            case ALL -> MaidSchedule.ALL;
        };
    }

    /** 隔离客户端屏幕与键盘事件的惰性内部类：纯服务端环境永不加载本类。 */
    private static final class ClientOnly {
        private static void typeIntoDialog(String text) {
            if (!(Minecraft.getInstance().screen instanceof AIChatScreen screen)) return;
            for (int i = 0; i < text.length(); i++) {
                screen.charTyped(text.charAt(i), 0);
            }
        }

        private static void pressEnterInDialog() {
            if (Minecraft.getInstance().screen instanceof AIChatScreen screen) {
                screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
            }
        }

        private static void closeDialog() {
            if (Minecraft.getInstance().screen instanceof AIChatScreen screen) screen.onClose();
        }

        private static void closeSchedulePosScreen() {
            if (Minecraft.getInstance().screen instanceof CheckSchedulePosGui screen) screen.onClose();
        }
    }
}
