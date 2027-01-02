// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.design.api.BuildingArchive;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.photograph.spi.VehicleCameras;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.perception.FacilitySighting;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneCampPit;
import org.maiwithu.maicraft.behavior.perception.SceneEntity;
import org.maiwithu.maicraft.behavior.perception.SceneSighting;
import org.maiwithu.maicraft.behavior.perception.SceneSign;
import org.maiwithu.maicraft.behavior.perception.SceneThing;
import org.maiwithu.maicraft.behavior.perception.TerrainFeature;
import org.maiwithu.maicraft.behavior.perception.looking.TurnsHead;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.picture.CameraPerspective;
import org.maiwithu.maicraft.game.picture.CameraPicture;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.picture.ClientCameraBooth;
import org.maiwithu.maicraft.game.picture.PhotoFiles;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 拍照能力的生产现场实现：组合客户端拍照机位、感知场景、世界记忆、建筑档案、容器打开、步行寻路、
 * 联动载具镜头与本地落盘，全程不直接引入任何 Minecraft 客户端类。
 */
public final class LivePhotoScene implements PhotoScene {
    private static final Logger LOG = LoggerFactory.getLogger(LivePhotoScene.class);
    /** 构图走位单次最长耐心（刻）：8 秒走不到就不再硬卡，改在原地尽力拍下。 */
    private static final int REPOSITION_MAX_TICKS = 160;
    /** 物理结构（s#）未提供精确尺寸时的默认半宽（格），用于自动退步留出全景余量。 */
    private static final double DEFAULT_STRUCTURE_HALF_EXTENT = 4.0;

    private final ClientCameraBooth booth;
    private final Supplier<Scene> scenes;
    private final WorldMemory memory;
    private final BuildingArchives archives;
    private final BringsPlayerClose bringsClose;
    private final Interactions interactions;
    private final MenuLayouts menuLayouts;
    private final MovesToMainhand toMainhand;
    private final HoldsSneak sneaks;
    private final WalkTo walks;
    private final Supplier<PlayerContext> contexts;
    private final List<VehicleCameras> vehicleCameras;
    private final Path screenshotsDirectory;

    public LivePhotoScene(
            ClientCameraBooth booth,
            Supplier<Scene> scenes,
            WorldMemory memory,
            BuildingArchives archives,
            BringsPlayerClose bringsClose,
            Interactions interactions,
            MenuLayouts menuLayouts,
            MovesToMainhand toMainhand,
            HoldsSneak sneaks,
            WalkTo walks,
            Supplier<PlayerContext> contexts,
            List<VehicleCameras> vehicleCameras,
            Path screenshotsDirectory) {
        this.booth = Objects.requireNonNull(booth, "booth");
        this.scenes = Objects.requireNonNull(scenes, "scenes");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.archives = archives;
        this.bringsClose = Objects.requireNonNull(bringsClose, "bringsClose");
        this.interactions = Objects.requireNonNull(interactions, "interactions");
        this.menuLayouts = Objects.requireNonNull(menuLayouts, "menuLayouts");
        this.toMainhand = Objects.requireNonNull(toMainhand, "toMainhand");
        this.sneaks = Objects.requireNonNull(sneaks, "sneaks");
        this.walks = Objects.requireNonNull(walks, "walks");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.vehicleCameras = List.copyOf(Objects.requireNonNull(vehicleCameras, "vehicleCameras"));
        this.screenshotsDirectory = Objects.requireNonNull(screenshotsDirectory, "screenshotsDirectory");
    }

    @Override public boolean captureSupported() {
        return booth.available();
    }

    @Override public boolean humanTookOver(TickContext context) {
        PlayerContext player = context == null ? null : context.player();
        return player != null && player.input() != null && player.input().humanTookOver();
    }

    @Override public boolean riding(TickContext context) {
        Player player = playerOf(context);
        return player != null && player.isPassenger();
    }

    @Override public boolean hasOpenScreen(TickContext context) {
        return booth.hasOpenScreen();
    }

    @Override public boolean vehicleCameraAvailable(TickContext context) {
        for (VehicleCameras camera : vehicleCameras) {
            if (camera.available(context)) return true;
        }
        return false;
    }

    @Override public CameraPerspective currentPerspective() {
        return booth.currentPerspective();
    }

    @Override public Resolution resolveTarget(TickContext context, Target target) {
        if (target == null || target instanceof Target.Here) return new Resolution.None();
        Player player = playerOf(context);
        if (player == null) {
            return new Resolution.Missing(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "当前不在世界里，无法定位拍摄目标", null));
        }
        if (target instanceof Target.Seen seen) return resolveSeen(player, seen.id());
        if (target instanceof Target.Player named) return resolvePlayer(player, named.name());
        if (target instanceof Target.Landmark landmark) return resolveLandmark(player, landmark.name());
        if (target instanceof Target.Position pos) return resolvePosition(player, pos);
        return new Resolution.Missing(Problem.of(Problem.Kind.INVALID_PARAMETER,
                "拍照不支持这种目标对象：" + target.kind(), "请使用 here、seen、landmark、position 或 player"));
    }

    private Resolution resolveSeen(Player player, String rawId) {
        Scene scene = scenes.get();
        if (scene == null) {
            return new Resolution.Missing(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "感知场景尚未就绪", null));
        }
        String id = rawId.trim().toLowerCase(Locale.ROOT);
        List<SceneSighting> sightings = scene.sighting(id);
        if (sightings.isEmpty()) {
            return new Resolution.Missing(Problem.of(Problem.Kind.TARGET_GONE,
                    "观察编号 " + id + " 已经不在附近或已失效", "重新 observe(scene) 拿新的编号"));
        }
        for (SceneSighting sighting : sightings) {
            if (sighting instanceof SceneEntity entity) {
                Optional<Entity> live = scene.seen().entityIn(player.level(), entity.id());
                if (live.isEmpty()) {
                    return new Resolution.Missing(Problem.of(Problem.Kind.TARGET_GONE,
                            "观察编号 " + id + " 对应的实体已经离开视野或消失", "重新 observe(scene) 确认位置"));
                }
                AABB box = live.get().getBoundingBox();
                String label = entity.name() != null ? entity.name() : id;
                return new Resolution.Found(PhotoTarget.ofEntity(label, live.get().getId(), toBounds(box)));
            }
            WorldPosition at = positionOf(sighting);
            if (at == null) continue;
            if (!sameDimension(player.level(), at)) {
                return new Resolution.Missing(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        id + " 不在当前维度，无法拍摄", null));
            }
            // 物理结构（s#）体积通常大于单格，按成片结构外框处理，方便自动构图退到合适距离。
            if (id.startsWith("s")) {
                PhotoTarget.Bounds box = new PhotoTarget.Bounds(
                        at.x() - DEFAULT_STRUCTURE_HALF_EXTENT, at.y() - 1.0, at.z() - DEFAULT_STRUCTURE_HALF_EXTENT,
                        at.x() + DEFAULT_STRUCTURE_HALF_EXTENT, at.y() + 4.0, at.z() + DEFAULT_STRUCTURE_HALF_EXTENT);
                return new Resolution.Found(PhotoTarget.ofBox(id, box, true));
            }
            return new Resolution.Found(PhotoTarget.ofBlock(id, new BlockPos(at.x(), at.y(), at.z())));
        }
        return new Resolution.Missing(Problem.of(Problem.Kind.TARGET_GONE, "找不到观察编号 " + id + " 的位置", null));
    }

    private Resolution resolvePlayer(Player self, String playerName) {
        for (Player other : self.level().players()) {
            if (other == self || other.isRemoved()) continue;
            if (other.getGameProfile().getName().equalsIgnoreCase(playerName)) {
                return new Resolution.Found(PhotoTarget.ofEntity(
                        other.getGameProfile().getName(), other.getId(), toBounds(other.getBoundingBox())));
            }
        }
        return new Resolution.Missing(Problem.of(Problem.Kind.TARGET_GONE,
                "附近找不到玩家 " + playerName + "（可能离得太远或已离线）", "先走近对方再拍"));
    }

    private Resolution resolveLandmark(Player self, String rawName) {
        String name = rawName.trim();
        String dimension = self.level().dimension().location().toString();
        // 先认本维度的在役建筑档案：按整栋建筑的完整三维包围盒构图，自动退到能装下全貌的距离。
        if (archives != null) {
            Optional<BuildingArchive> building = archives.find(name)
                    .filter(archive -> !archive.removed() && dimension.equals(archive.dimension()));
            if (building.isPresent()) {
                var bounds = building.get().bounds();
                PhotoTarget.Bounds box = new PhotoTarget.Bounds(
                        bounds.min().getX(), bounds.min().getY(), bounds.min().getZ(),
                        bounds.max().getX() + 1.0, bounds.max().getY() + 1.0, bounds.max().getZ() + 1.0);
                BlockPos center = BlockPos.containing(box.centerX(), box.centerY(), box.centerZ());
                if (!self.level().isLoaded(center)) {
                    return new Resolution.Missing(tooFarProblem(name));
                }
                return new Resolution.Found(PhotoTarget.ofBox(name, box, true));
            }
        }
        Optional<WorldPosition> place = memory.place(name);
        if (place.isPresent()) {
            WorldPosition at = place.get();
            if (!sameDimension(self.level(), at)) {
                return new Resolution.Missing(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "地标 " + name + " 位于其他维度（" + at.dimension() + "），无法在这里拍摄", null));
            }
            BlockPos cell = new BlockPos(at.x(), at.y(), at.z());
            if (!self.level().isLoaded(cell)) {
                return new Resolution.Missing(tooFarProblem(name));
            }
            return new Resolution.Found(PhotoTarget.ofBlock(name, cell));
        }
        return new Resolution.Missing(Problem.of(Problem.Kind.NOT_FOUND,
                "找不到叫「" + name + "」的建筑档案或记住的地点", "先用 observe(world_memory) 核对地标名"));
    }

    private Resolution resolvePosition(Player self, Target.Position pos) {
        String currentDimension = self.level().dimension().location().toString();
        if (pos.dimension() != null && !pos.dimension().equals(currentDimension)) {
            return new Resolution.Missing(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "目标坐标在 " + pos.dimension() + "，角色当前在 " + currentDimension, null));
        }
        int y = pos.y() != null ? pos.y() : self.getBlockY();
        BlockPos cell = new BlockPos(pos.x(), y, pos.z());
        if (!self.level().isLoaded(cell)) {
            return new Resolution.Missing(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "坐标 " + cell.toShortString() + " 距离太远，那一带还没进入画面加载范围，拍不到它",
                    "先走近或传送到目标附近再拍"));
        }
        return new Resolution.Found(PhotoTarget.ofBlock(cell.toShortString(), cell));
    }

    /** 目标所在区块没有加载（远在画面范围之外）时的拒绝原因：镜头对过去只能拍到眼前景物，硬拍只会虚报入画。 */
    private static Problem tooFarProblem(String name) {
        return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                "「" + name + "」距离太远，那一带还没进入画面加载范围，拍不到它",
                "先走近或传送到它附近再拍");
    }

    @Override public MenuOpening openMenu(PhotoTarget subject, Permissions permissions) {
        if (subject == null) return null;
        if (subject.menuBlock() != null) {
            return new ClientMenuOpening(subject.menuBlock(), permissions, menuLayouts, bringsClose,
                    interactions, contexts);
        }
        if (subject.menuEntityId() != null) {
            return ClientMenuOpening.ofEntity(subject.menuEntityId(), false, permissions, menuLayouts,
                    bringsClose, interactions, toMainhand, sneaks, contexts);
        }
        return null;
    }

    @Override public Action walkToSpot(BlockPos spot, Permissions permissions) {
        return new RepositionWalk(spot);
    }

    @Override public double eyeX(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0.0 : player.getEyePosition().x;
    }

    @Override public double eyeY(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0.0 : player.getEyePosition().y;
    }

    @Override public double eyeZ(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0.0 : player.getEyePosition().z;
    }

    @Override public double playerX(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0.0 : player.getX();
    }

    @Override public double playerY(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0.0 : player.getY();
    }

    @Override public double playerZ(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0.0 : player.getZ();
    }

    @Override public float baseYaw(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0f : player.getYRot();
    }

    @Override public float basePitch(TickContext context) {
        Player player = playerOf(context);
        return player == null ? 0f : player.getXRot();
    }

    @Override public TurnsHead head(TickContext context) {
        return TurnsHead.of(context);
    }

    @Override public void snapshotPerspective() {
        booth.snapshotPerspective();
    }

    @Override public boolean applyPerspective(PhotoPlan.CameraDecision decision) {
        if (decision.perspective() == CameraPerspective.VEHICLE) {
            for (VehicleCameras camera : vehicleCameras) {
                if (camera.switchToVehicleCamera(decision.unlockedVehicle())) {
                    return true;
                }
            }
            return false;
        }
        return booth.applyVanillaPerspective(decision.perspective());
    }

    @Override public void restorePerspective() {
        booth.restorePerspective();
    }

    @Override public long nowNanos() {
        return System.nanoTime();
    }

    @Override public CameraPictures.Asked requestFrame(boolean withMenu, long nowNanos) {
        return booth.requestCapture(withMenu, nowNanos);
    }

    @Override public void cancelFrame(CompletableFuture<CameraPicture> pending) {
        booth.cancelCapture(pending);
    }

    @Override public String evaluateFraming(TickContext context, CameraPicture picture, PhotoTarget subject) {
        if (picture == null || subject == null) return null;
        Player player = playerOf(context);
        boolean visible = isSubjectVisible(player, picture, subject);
        return PhotoPlan.evaluateFramed(picture, subject.bounds(), visible);
    }

    @Override public SavedFile savePhoto(CameraPicture picture) {
        try {
            Path saved = PhotoFiles.saveJpeg(screenshotsDirectory, picture, Instant.now());
            return new SavedFile.Ok(saved);
        } catch (IOException | RuntimeException failure) {
            LOG.warn("拍照落盘失败：目录 {}", screenshotsDirectory, failure);
            return new SavedFile.Failed("照片保存失败：" + failure.getMessage());
        }
    }

    // 用与 observe(picture) 同一套视线起点（真实镜头位置）当刻现算主体是否可见；拍照取景要当刻准，不读结论表。
    private static boolean isSubjectVisible(Player player, CameraPicture picture, PhotoTarget subject) {
        if (player == null) return false;
        Vec3 origin = new Vec3(picture.cameraX(), picture.cameraY(), picture.cameraZ());
        if (subject.menuBlock() != null) {
            return BlockVisibilityTable.evaluateFrom(player, origin, subject.menuBlock());
        }
        if (subject.menuEntityId() != null) {
            Entity entity = player.level().getEntity(subject.menuEntityId());
            if (entity != null && !entity.isRemoved()) {
                return EntityVisibilityTable.evaluateFrom(player, origin, entity);
            }
        }
        PhotoTarget.Bounds box = subject.bounds();
        if (BlockVisibilityTable.evaluatePointFrom(player, origin, new Vec3(box.centerX(), box.centerY(), box.centerZ()))) {
            return true;
        }
        for (double[] corner : box.corners()) {
            BlockPos cell = BlockPos.containing(corner[0], corner[1], corner[2]);
            if (BlockVisibilityTable.evaluateFrom(player, origin, cell)) return true;
        }
        return false;
    }

    private static WorldPosition positionOf(SceneSighting sighting) {
        return switch (sighting) {
            case FacilitySighting facility -> facility.position();
            case SceneSign sign -> sign.position();
            case SceneThing thing -> thing.position();
            case TerrainFeature feature -> feature.center();
            case SceneCampPit pit -> pit.position();
            case SceneEntity entity -> null;
        };
    }

    private static PhotoTarget.Bounds toBounds(AABB box) {
        return new PhotoTarget.Bounds(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    private static boolean sameDimension(Level level, WorldPosition position) {
        return level != null && (position.dimension() == null
                || position.dimension().equals(level.dimension().location().toString()));
    }

    private static Player playerOf(TickContext context) {
        PlayerContext player = context == null ? null : context.player();
        return player == null ? null : player.player();
    }

    /** 构图选景的短距离步行动作：只走路不破坏方块，到不了或超时及时收手让拍照在当前位置完成。 */
    private final class RepositionWalk implements Action {
        private final BlockPos destination;
        private WalkRun run;
        private int ticks;

        RepositionWalk(BlockPos destination) {
            this.destination = destination.immutable();
        }

        @Override public ActionStatus tick(TickContext context) {
            Player player = playerOf(context);
            if (player == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "角色不在世界里", null));
            }
            if (player.blockPosition().distManhattan(destination) <= 2) {
                stop();
                return ActionStatus.done();
            }
            if (++ticks > REPOSITION_MAX_TICKS) {
                stop();
                return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "构图退步未在限定时间内到达指定站位", null));
            }
            if (run == null) {
                run = walks.start(GoalCompiler.near(destination, 1.5), TerrainPermit.WALK_ONLY);
                return ActionStatus.progressed();
            }
            WalkReport report = run.report();
            if (report.state() == WalkReport.State.ARRIVED) {
                stop();
                return ActionStatus.done();
            }
            if (report.state() == WalkReport.State.FAILED) {
                stop();
                return ActionStatus.failed(report.problem());
            }
            if (report.state() == WalkReport.State.STOPPED) {
                stop();
                return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "构图走位提前停下", null));
            }
            return ActionStatus.running();
        }

        private void stop() {
            if (run != null) run.stop();
            run = null;
        }

        @Override public void pause() {
            stop();
        }

        @Override public void close() {
            stop();
        }

        @Override public String describe() {
            return "挪到取景站位 " + destination.toShortString();
        }
    }
}
