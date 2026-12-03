// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.navigation.DismountsBeforeWalks;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.engine.ServerWalkDriver;
import org.maiwithu.maicraft.behavior.navigation.engine.WalkDriverDependencies;
import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSink;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端模式的寻路与下车接线：构造零客户端、零 Baritone 依赖的 {@link ServerWalkDriver}，
 * 接上原版硬碰撞实体障碍源与吃过亏方块只读快照，并用 {@link DismountsBeforeWalks} 包装，
 * 保证角色坐在载具上时先按住潜行下车再步行。关闭作用域时同步关闭算路守护线程池。
 */
final class ServerBotNavigation implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ServerBotNavigation.class);
    private static final String PAINFUL_SCOPE = "painful-blocks";
    private static final String PAINFUL_IDENTITY = "body";
    private static final String PAINFUL_KEY = "blocks";
    private static final int PAINFUL_LIMIT = 64 * 1024;

    private final ServerWalkDriver driver;
    private final HoldsSneak sneaks;
    private final WalkTo walks;

    ServerBotNavigation(Supplier<PlayerContext> now,
                        Interactions interactions,
                        ClientMovesToMainhand toMainhand,
                        LiveDigToolRule digTools,
                        Protection protection,
                        Supplier<Set<String>> protectedLandmarks,
                        Supplier<ItemsToKeep> itemsToKeep,
                        @Nullable DocumentStore documents) {
        this(now, interactions, toMainhand, digTools, protection,
                protectedLandmarks, itemsToKeep, fixedPainfulBlocks(documents));
    }

    ServerBotNavigation(Supplier<PlayerContext> now,
                        Interactions interactions,
                        ClientMovesToMainhand toMainhand,
                        LiveDigToolRule digTools,
                        Protection protection,
                        Supplier<Set<String>> protectedLandmarks,
                        Supplier<ItemsToKeep> itemsToKeep,
                        Supplier<Set<Block>> painfulBlocks) {
        this(now, interactions, toMainhand, digTools, protection,
                protectedLandmarks, itemsToKeep, painfulBlocks, List.of());
    }

    ServerBotNavigation(Supplier<PlayerContext> now,
                        Interactions interactions,
                        ClientMovesToMainhand toMainhand,
                        LiveDigToolRule digTools,
                        Protection protection,
                        Supplier<Set<String>> protectedLandmarks,
                        Supplier<ItemsToKeep> itemsToKeep,
                        Supplier<Set<Block>> painfulBlocks,
                        List<ObstacleSource> modObstacles) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(interactions, "interactions");
        Objects.requireNonNull(toMainhand, "toMainhand");
        Objects.requireNonNull(digTools, "digTools");
        Objects.requireNonNull(protectedLandmarks, "protectedLandmarks");
        Objects.requireNonNull(itemsToKeep, "itemsToKeep");
        Objects.requireNonNull(painfulBlocks, "painfulBlocks");

        // 合并原版硬碰撞实体与联动动态障碍（例如机械动力移动装置与列车），保证纯服务端寻路一并避让。
        List<ObstacleSource> obstacles = new ArrayList<>();
        obstacles.add(new ServerSolidEntityObstacles());
        if (modObstacles != null) {
            obstacles.addAll(modObstacles);
        }
        WalkDriverDependencies deps = WalkDriverDependencies.ofServerDefaults(
                interactions, toMainhand, digTools, protection,
                protectedLandmarks, itemsToKeep, List.copyOf(obstacles), painfulBlocks);
        this.driver = new ServerWalkDriver(now, deps);
        this.sneaks = new ServerSneakHold(now);
        // 所有步行入口起步前先检查是否坐在载具上，若仍在乘客位则先潜行下车再交给寻路。
        this.walks = new DismountsBeforeWalks(driver, sneaks);
    }

    private static Supplier<Set<Block>> fixedPainfulBlocks(@Nullable DocumentStore documents) {
        Set<Block> painful = readPainfulBlocks(documents);
        return () -> painful;
    }

    /** 返回已包装先下车保护的纯服务端走到入口。 */
    WalkTo walks() {
        return walks;
    }

    /** 返回本趟走到中垫下与挖掉方块的只读记录端。 */
    ReadsPlacedBlocks placedBlocks() {
        return driver;
    }

    /** 返回纯服务端按住潜行的复用入口，供跨维度下车与潜行右键共用。 */
    HoldsSneak sneaks() {
        return sneaks;
    }

    @Override
    public void close() {
        // 清理算路守护线程池并收回在途步行控制权，避免停服或反复建服泄漏后台线程。
        driver.close();
    }

    /** 从文档库读取已记录的伤人方块注册 ID 并解析为方块集合；读不到时返回空集。 */
    static Set<Block> readPainfulBlocks(@Nullable DocumentStore documents) {
        if (documents == null) {
            return Set.of();
        }
        try {
            String raw = documents.read(PAINFUL_SCOPE, PAINFUL_IDENTITY, PAINFUL_KEY, PAINFUL_LIMIT);
            if (raw == null || raw.isBlank()) {
                return Set.of();
            }
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            if (!root.has("blocks") || !root.get("blocks").isJsonArray()) {
                return Set.of();
            }
            Set<Block> resolved = new LinkedHashSet<>();
            for (JsonElement element : root.getAsJsonArray("blocks")) {
                if (!element.isJsonObject() || !element.getAsJsonObject().has("block")) {
                    continue;
                }
                ResourceLocation id = ResourceLocation.tryParse(element.getAsJsonObject().get("block").getAsString());
                if (id != null && BuiltInRegistries.BLOCK.containsKey(id)) {
                    resolved.add(BuiltInRegistries.BLOCK.get(id));
                }
            }
            return Set.copyOf(resolved);
        } catch (IOException | RuntimeException failure) {
            LOG.warn("读取纯服务端吃过亏方块记录失败，将按空名单起步", failure);
            return Set.of();
        }
    }

    /**
     * 纯服务端硬碰撞实体障碍源：在纯 Level 上识别船、运输船、潜影贝等具备硬碰撞箱的实体，
     * 排除角色自身与当前所乘载具，供寻路快照避开。
     */
    private static final class ServerSolidEntityObstacles implements ObstacleSource {
        private static final double STILL = 1.0e-3;
        private static final double MAX_SLIDE_PER_TICK = 4.0;

        @Override
        public void obstacles(Level level, Player viewer, AABB region, ObstacleSink sink) {
            if (level == null || region == null || sink == null) {
                return;
            }
            for (Entity entity : level.getEntities(viewer, region, candidate -> isObstacle(candidate, viewer))) {
                sink.add(toStructure(entity));
            }
        }

        private static boolean isObstacle(Entity entity, Player viewer) {
            if (entity == null || entity == viewer || entity.isRemoved() || entity.isSpectator()) {
                return false;
            }
            if (!entity.canBeCollidedWith()) {
                return false;
            }
            if (viewer != null && (entity == viewer.getVehicle() || viewer.isPassengerOfSameVehicle(entity))) {
                return false;
            }
            AABB box = entity.getBoundingBox();
            return box.getXsize() > 0 && box.getYsize() > 0 && box.getZsize() > 0;
        }

        private static MovingStructure toStructure(Entity entity) {
            AABB box = entity.getBoundingBox();
            Vec3 step = new Vec3(entity.getX() - entity.xo, entity.getY() - entity.yo, entity.getZ() - entity.zo);
            double speedSqr = step.lengthSqr();
            MovingStructure.Motion motion = speedSqr > STILL * STILL && speedSqr <= MAX_SLIDE_PER_TICK * MAX_SLIDE_PER_TICK
                    ? new MovingStructure.Motion.Sliding(step)
                    : new MovingStructure.Motion.Still();
            return new MovingStructure("entity:" + entity.getStringUUID(), List.of(box), box, true, motion, null, false);
        }
    }

    /**
     * 纯服务端按住潜行实现：直接通过 {@link PlayerContext#input()} 写入潜行状态与续按期限，
     * 不经过客户端输入边界，保证下车与潜行右键在专用服安全执行。
     */
    private static final class ServerSneakHold implements HoldsSneak {
        private static final int SETTLE_TICKS = 10;
        private static final int KEEP_TICKS = 10;

        private final Supplier<PlayerContext> contexts;

        ServerSneakHold(Supplier<PlayerContext> contexts) {
            this.contexts = contexts;
        }

        @Override
        public Action sneaking(Action inner) {
            return new SneakingAction(Objects.requireNonNull(inner, "inner"), false);
        }

        @Override
        public Action sneakingInARow(Action inner) {
            return new SneakingAction(Objects.requireNonNull(inner, "inner"), true);
        }

        private final class SneakingAction implements Action {
            private final Action inner;
            private final boolean inARow;
            private int waited;

            SneakingAction(Action inner, boolean inARow) {
                this.inner = inner;
                this.inARow = inARow;
            }

            @Override
            public ActionStatus tick(TickContext tick) {
                writeSneak(true);
                // 等待潜行真正落到角色实体上再执行内部动作，避免刚按下当刻就被当作站立交互。
                Player self = tick.player() == null ? null : tick.player().player();
                if (self != null && !self.isShiftKeyDown() && waited++ < SETTLE_TICKS) {
                    return ActionStatus.running();
                }
                return inner.tick(tick);
            }

            @Override
            public void pause() {
                writeSneak(false);
                keepUntil(Long.MIN_VALUE);
                inner.pause();
            }

            @Override
            public void close() {
                PlayerContext current = contexts.get();
                if (inARow && current != null) {
                    keepUntil(current.gameTick() + KEEP_TICKS);
                } else {
                    writeSneak(false);
                }
                inner.close();
            }

            @Override
            public Interruptibility interruptibility() {
                return inner.interruptibility();
            }

            @Override
            public String describe() {
                return "潜行着" + inner.describe();
            }

            private void writeSneak(boolean on) {
                PlayerContext current = contexts.get();
                if (current == null || !current.input().automationOwnsControls()) {
                    return;
                }
                current.input().applyMovement(
                        new PlayerInput.Movement(0.0f, 0.0f, false, on, false),
                        current.gameTick());
            }

            private void keepUntil(long untilTick) {
                PlayerContext current = contexts.get();
                if (current != null && current.input().automationOwnsControls()) {
                    current.input().keepSneakingUntil(untilTick);
                }
            }
        }
    }
}
