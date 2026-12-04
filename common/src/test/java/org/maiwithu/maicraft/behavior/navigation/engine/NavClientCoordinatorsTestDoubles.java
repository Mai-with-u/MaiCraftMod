// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.landing.CatchesFall;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 寻路客户端协调组件测试（NavClientCoordinatorsTest）的离线替身与搭台：方块样例、脚本动作、落地救援与输入界面替身都从这里拿。 */
final class NavClientCoordinatorsTestDoubles {

    static final BlockState AIR;
    static final BlockState STONE;

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        AIR = Blocks.AIR.defaultBlockState();
        STONE = Blocks.STONE.defaultBlockState();
    }

    static final class ScriptedAction implements Action {
        private final String description;
        private final List<ActionStatus> steps;
        private int cursor;

        ScriptedAction(String description, List<ActionStatus> steps) {
            this.description = description;
            this.steps = steps;
        }

        @Override public ActionStatus tick(TickContext context) {
            int index = Math.min(cursor++, steps.size() - 1);
            return steps.get(index);
        }

        @Override public String describe() {
            return description;
        }
    }

    static final class FakeRescue implements CatchesFall {
        final List<Change> changes = new ArrayList<>();
        final List<String> stoppedWith = new ArrayList<>();
        final boolean failed;
        boolean complete = true;
        boolean prepareReady = true;
        boolean touchedDown = true;
        int prepareCalls;
        int tickCalls;
        PlayerInput.Movement airborneMove = PlayerInput.Movement.STOPPED;

        FakeRescue(boolean failed) {
            this.failed = failed;
        }

        void placed(BlockPos cell) {
            changes.add(new Change(cell, AIR, STONE));
        }

        void collected(BlockPos cell) {
            changes.add(new Change(cell, STONE, AIR));
        }

        @Override public boolean prepare(PlayerContext context) {
            prepareCalls++;
            return prepareReady;
        }

        @Override public void tick(PlayerContext context) {
            tickCalls++;
        }

        @Override public boolean complete() { return complete; }
        @Override public boolean failed() { return failed; }
        @Override public String detail() { return "测试接住"; }
        @Override public String itemId() { return "minecraft:water_bucket"; }
        @Override public BlockPos landingFeet() { return new BlockPos(1, 63, 2); }
        @Override public boolean touchedDown(PlayerContext context) { return touchedDown; }
        @Override public PlayerInput.Movement steering(PlayerContext context, float yaw) { return airborneMove; }
        @Override public void stop(PlayerContext context, String reason) { stoppedWith.add(reason); }

        @Override public List<Change> drainChanges() {
            List<Change> drained = new ArrayList<>(changes);
            changes.clear();
            return drained;
        }
    }

    static final class StubProbe implements NavLandingCoordinator.LandingProbe {
        boolean onGround;
        boolean passenger;
        float yaw;
        boolean standsAtTarget;
        boolean emergencyNeeded;
        Supplier<Optional<CatchesFall>> onPlanAidedFall = Optional::empty;
        Supplier<Optional<CatchesFall>> onEmergencyFind = Optional::empty;

        @Override public boolean onGround(PlayerContext context) { return onGround; }
        @Override public boolean isPassenger(PlayerContext context) { return passenger; }
        @Override public float yaw(PlayerContext context) { return yaw; }
        @Override public boolean standsAt(PlayerContext context, BlockPos cell) { return standsAtTarget; }

        @Override public Optional<CatchesFall> planAidedFall(PlayerContext context, BlockPos from, BlockPos to,
                                                             boolean mayUseLandingAids,
                                                             Predicate<BlockPos> protectedCell,
                                                             LongSet noEntryCells) {
            return onPlanAidedFall.get();
        }

        @Override public boolean emergencyNeeded(PlayerContext context) { return emergencyNeeded; }

        @Override public Optional<CatchesFall> findEmergencyRescue(PlayerContext context,
                                                                   Predicate<BlockPos> protectedCell,
                                                                   LongSet noEntryCells) {
            return onEmergencyFind.get();
        }
    }

    static final class StubMenus implements MenuActions {
        private final boolean blocks;
        private final boolean inUse;
        int closeRequests;

        StubMenus(boolean blocks, boolean inUse) {
            this.blocks = blocks;
            this.inUse = inUse;
        }

        @Override public boolean blocksWorld(PlayerContext context) { return blocks; }
        @Override public boolean screenInUse(PlayerContext context) { return inUse; }
        @Override public boolean ensureWorldVisible(PlayerContext context) {
            closeRequests++;
            return false;
        }
        @Override public boolean hasPendingTransaction() { return false; }
        @Override public boolean ensureVisible(PlayerContext context) { return true; }
        @Override public void interactionSubmitted(PlayerContext context) {}
        @Override public PendingMenuAction click(PlayerContext context, int slot, int button, ClickType clickType,
                                                 MenuConfirmation confirmation, int timeoutTicks) { return null; }
        @Override public PendingMenuAction swapInventoryToHotbar(PlayerContext context, int sourceInventorySlot,
                                                                 int hotbarSlot, int timeoutTicks) { return null; }
        @Override public PendingMenuAction placeRecipe(PlayerContext context, RecipeHolder<?> recipe, boolean shift,
                                                       MenuConfirmation confirmation, int timeoutTicks) { return null; }
        @Override public PendingMenuAction close(PlayerContext context, int timeoutTicks) { return null; }
        @Override public PendingMenuAction closeForTaskBoundary(PlayerContext context, int timeoutTicks,
                                                                String boundaryReason) { return null; }
        @Override public PendingMenuAction poll(PlayerContext context, PendingMenuAction pending) { return pending; }
    }

    static final class StubContext implements PlayerContext {
        private final PlayerInput input;
        private final MenuActions menus;
        private final LongSupplier tickSupplier;

        StubContext(PlayerInput input, MenuActions menus, LongSupplier tickSupplier) {
            this.input = input;
            this.menus = menus;
            this.tickSupplier = tickSupplier;
        }

        @Override public PlayerInput input() { return input; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return menus; }
        @Override public long gameTick() { return tickSupplier.getAsLong(); }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }

    static final class StubInput implements PlayerInput {
        int stoppedCount;
        int navLookCount;
        float lastLookYaw;
        float lastLookPitch;
        long lastLookTick;

        @Override public boolean automationOwnsControls() { return true; }

        @Override public void applyMovement(Movement movement, long requestTick) {
            if (Movement.STOPPED.equals(movement)) stoppedCount++;
        }

        @Override public void requestLook(float yaw, float pitch, long requestTick) {}

        @Override public void requestNavigationLook(float yaw, float pitch, long requestTick) {
            navLookCount++;
            lastLookYaw = yaw;
            lastLookPitch = pitch;
            lastLookTick = requestTick;
        }

        @Override public void clearLook() {}
        @Override public void releaseAll() {}
        @Override public void lookAt(Player player, Vec3 point) {}
        @Override public void halt(Player player) {}
    }

    static final class FlatBlockView implements BlockGetter {
        private final Map<BlockPos, BlockState> blocks = new HashMap<>();

        void put(BlockPos pos, BlockState state) {
            blocks.put(pos.immutable(), state);
        }

        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return blocks.getOrDefault(pos, AIR); }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
    }
}
