// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.permission;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.WorldEntities;

/**
 * 生物处境的读取接口：从客户端世界里把一只生物是玩家吗、敌对吗、有名字吗、被谁驯服了、
 * 拴着绳吗、在圈养设施里吗、被放在船或矿车里吗逐项读出来。
 *
 * <p>"在围栏里"是客户端能看到的粗看法：生物四周与脚下的小范围里有没有栅栏、墙、
 * 栏门这类圈养方块（见 {@link #enclosedBy}）。它回答的是"这像是别人圈的牲畜"，
 * 不是精确的圈养判断；认不出处境时整条返回空，调用方按受保护处理。
 */
public final class ClientCreatureSituations implements ReadsCreatureSituation {

    // 圈养扫描范围：以生物为中心的水平半径 3 格、脚下到头顶上 2 格，够认出常见的栏圈。
    private static final int ENCLOSURE_RADIUS = 3;

    private final Supplier<PlayerContext> context;
    private final TrustedPlayers trusted;

    public ClientCreatureSituations(Supplier<PlayerContext> context) {
        this(context, TrustedPlayers.NOBODY);
    }

    /** @param trusted 自家人名单：分清一只驯服的生物是自家人的还是别人的 */
    public ClientCreatureSituations(Supplier<PlayerContext> context, TrustedPlayers trusted) {
        this.context = Objects.requireNonNull(context, "context");
        this.trusted = Objects.requireNonNull(trusted, "trusted");
    }

    @Override
    public Optional<CreatureSituation> situationOf(UUID entityId) {
        PlayerContext current = context.get();
        if (current == null || current.player() == null || current.gameLevel() == null) {
            return Optional.empty();
        }
        Player self = current.player();
        Level level = current.gameLevel();
        Entity found = null;
        for (Entity entity : WorldEntities.loaded(level)) {
            if (entityId.equals(entity.getUUID())) {
                found = entity;
                break;
            }
        }
        if (found == null || found.isRemoved()) {
            return Optional.empty();
        }
        return Optional.of(of(level, self, found, trusted));
    }

    /**
     * 手上已经拿着这只生物时直接读它的处境，不再按 UUID 满世界找一遍：打龙前逐颗看水晶爆炸范围里的生物用它，
     * 和按 UUID 问的是同一套判断。
     */
    public static CreatureSituation of(Level level, Player self, Entity found) {
        return of(level, self, found, TrustedPlayers.NOBODY);
    }

    /** 同上，按自家人名单分清驯服者是自家人还是别人。 */
    public static CreatureSituation of(Level level, Player self, Entity found, TrustedPlayers trusted) {
        TamedBy tamedBy = tamedBy(found, self, trusted);
        return new CreatureSituation(
                found instanceof Player && found != self,
                found instanceof Enemy,
                found.hasCustomName(),
                tamedBy != TamedBy.NOBODY,
                found instanceof Leashable leashable && leashable.isLeashed(),
                leashLinkOf(found, self),
                enclosedBy(level::getBlockState, found.blockPosition()),
                // 坐在船里、矿车里的：多半是有人运着的牲口；骑在蜘蛛上的骷髅这类不算。
                found.getVehicle() instanceof Boat || found.getVehicle() instanceof AbstractMinecart,
                tamedBy);
    }

    /** 只读这么远以内的拴绳（格）：原版距离超 10 格下一刻必断绳，16 格丢不了活连接，
     *  顺手把扫描范围压住，远处成群被拴的生物不进每刻的读数。F 游戏事实。 */
    static final double LEASH_READ_RANGE = 16;

    /**
     * 身边已加载区里每只被拴着的生物。拴绳连接在服务端判断、同步给客户端渲染拴绳，
     * 两端都能照同一个读法读；拴在栏结上的也算（栏结是拴绳者，但它不会跟着走）。
     */
    @Override
    public List<LeashedCreature> leashedAround() {
        List<LeashedCreature> found = new ArrayList<>();
        for (Entity entity : nearbyEntities()) {
            LeashedCreature leashed = leashOf(entity);
            if (leashed != null) {
                found.add(leashed);
            }
        }
        return found;
    }

    /** 逐刻追问某一只：它还在加载区里吗、此刻还被拴着吗、拴绳者还是本人吗。 */
    @Override
    public Optional<LeashedCreature> leashedNow(UUID entityId) {
        for (Entity entity : nearbyEntities()) {
            if (entityId.equals(entity.getUUID())) {
                // 没被拴着也照实交回（link 为 null）：与"这只生物不在了"（返回空）分开。
                return Optional.of(leashReading(entity));
            }
        }
        return Optional.empty();
    }

    /** 一次追问手里每一只：一遍实体表把要查的都读出来，不逐只各扫一遍全量。 */
    @Override
    public Map<UUID, Optional<LeashedCreature>> leashedNow(Collection<UUID> entityIds) {
        Map<UUID, Optional<LeashedCreature>> readings = new HashMap<>();
        for (UUID entityId : entityIds) {
            // 没查到的先记"不在了"：扫描中真碰到了再覆盖成实况。
            readings.put(entityId, Optional.empty());
        }
        for (Entity entity : nearbyEntities()) {
            UUID id = entity.getUUID();
            if (readings.containsKey(id)) {
                // 没被拴着也照实交回（link 为 null）：与"这只生物不在了"（返回空）分开。
                readings.put(id, Optional.of(leashReading(entity)));
            }
        }
        return readings;
    }

    /**
     * 每只随行实体能不能自己寻路走到角色下一步位置附近：在原版陆行寻路里试算到离目标 2 格处有没有路。
     * 水里、受击恐慌、距离超过原版 6 格跟随线的都算走不了；只读判断，不替生物移动。
     */
    @Override
    public Map<UUID, Boolean> canFollowTo(Collection<UUID> entityIds, double x, double y, double z) {
        return leashReadings(entityIds, x, y, z).reachable();
    }

    /** 一遍实体表读出每只随行实体的现状，并按角色下一步位置试算它还有没有可走的跟随路径。 */
    @Override
    public LeashReadings leashReadings(Collection<UUID> entityIds, double x, double y, double z) {
        Map<UUID, Optional<LeashedCreature>> sightings = new HashMap<>();
        Map<UUID, Boolean> reachable = new HashMap<>();
        for (UUID entityId : entityIds) {
            sightings.put(entityId, Optional.empty());
            reachable.put(entityId, false);
        }
        for (Entity entity : nearbyEntities()) {
            UUID id = entity.getUUID();
            if (!sightings.containsKey(id)) continue;
            LeashedCreature reading = leashReading(entity);
            sightings.put(id, Optional.of(reading));
            reachable.put(id, reading.link() != null && reading.holderIsSelf()
                    && companionCanReach(entity, x, y, z));
        }
        return new LeashReadings(sightings, reachable);
    }

    /** 原版拴绳近距离跟随的试算：到离目标 2 格处有寻路；水里、恐慌和超过 6 格的都算走不了。 */
    private static boolean companionCanReach(Entity entity, double x, double y, double z) {
        if (!(entity instanceof PathfinderMob mob)) {
            // 非陆行寻路的被拴实体（船、矿车之类）不按动物的寻路能力判断；
            // 它们是否跟随由各自的载具逻辑管，这里只保证角色下一步不把它们拉出 6 格。
            return entity instanceof Mob && !entity.isInWater() && entity.distanceToSqr(x, y, z) <= 36.0;
        }
        if (entity.isInWater() || mob.isPanicking() || entity.distanceToSqr(x, y, z) > 36.0) {
            return false;
        }
        double dx = x - entity.getX();
        double dy = y - entity.getY();
        double dz = z - entity.getZ();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance < 1.0e-4) {
            return true;
        }
        // 原版近距离跟随的目标是离拴绳者 2 格的位置，沿动物到目标的方向缩到那里再问寻路。
        double scale = Math.max(distance - 2.0, 0.0) / distance;
        double targetX = entity.getX() + dx * scale;
        double targetY = entity.getY() + dy * scale;
        double targetZ = entity.getZ() + dz * scale;
        return new PathProbe(mob).createPath(targetX, targetY, targetZ, 1) != null;
    }

    /** 只做寻路试算的临时陆行寻路：不改生物真正的导航目标，也不受客户端落地同步空档影响。 */
    private static final class PathProbe extends GroundPathNavigation {
        PathProbe(Mob mob) {
            super(mob, mob.level());
        }

        @Override
        protected boolean canUpdatePath() {
            return true;
        }
    }

    /** 这一刻能读到的角色与世界（拴绳读取距离内的实体）；读不到（没进世界）时逐项处境按没有算。 */
    private List<Entity> nearbyEntities() {
        PlayerContext current = context.get();
        if (current == null || current.player() == null || current.gameLevel() == null) {
            return List.of();
        }
        List<Entity> found = new ArrayList<>();
        for (Entity entity : WorldEntities.loaded(current.gameLevel())) {
            if (!entity.isRemoved()
                    && (current.player() == null || current.player().distanceTo(entity) <= LEASH_READ_RANGE)) {
                found.add(entity);
            }
        }
        return found;
    }

    /** 一只生物的拴绳读数；没被拴着返回 null，扫描时就不列它。 */
    private LeashedCreature leashOf(Entity entity) {
        LeashedCreature reading = leashReading(entity);
        return reading.link() == null ? null : reading;
    }

    /** 一只生物的拴绳读数：被拴着给连接，没被拴着 link 为 null（生物本身还在）。 */
    private LeashedCreature leashReading(Entity entity) {
        PlayerContext current = context.get();
        Player self = current == null ? null : current.player();
        return new LeashedCreature(entity.getUUID(),
                BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                entity.blockPosition().toShortString(),
                leashLinkOf(entity, self),
                isLeashedToSelf(entity, self),
                entity.getX(), entity.getY(), entity.getZ(),
                entity.isInWater(),
                entity instanceof PathfinderMob mob && mob.isPanicking());
    }

    /** 一只生物的拴绳连接：拴绳者是谁、是不是栏结、离角色多远；没拴绳为 null。 */
    private static LeashLink leashLinkOf(Entity entity, Player self) {
        if (!(entity instanceof Leashable leashable) || !leashable.isLeashed()) {
            return null;
        }
        Entity holder = leashable.getLeashHolder();
        if (holder == null) {
            return null;
        }
        // 距离与原版拴绳判断同一种量法：三维直线距离；读不到角色时按 0，调用方只认连接不看这个数。
        return new LeashLink(holder.getUUID(), holder instanceof LeashFenceKnotEntity,
                self == null ? 0 : self.distanceTo(entity));
    }

    /** 拴绳者是不是角色本人：出行起步认"我牵着谁"用的是连接关系，不是主手物品。 */
    private static boolean isLeashedToSelf(Entity entity, Player self) {
        if (self == null || !(entity instanceof Leashable leashable) || !leashable.isLeashed()) {
            return false;
        }
        Entity holder = leashable.getLeashHolder();
        return holder != null && holder.getUUID().equals(self.getUUID());
    }

    /**
     * 一只生物被谁驯服了：读原版可驯服生物同步给客户端的驯服者编号，与角色、自家人名单比对。
     * 观察的"驯服"特征与保护判断读的是这同一份。
     */
    public static TamedBy tamedBy(Entity found, Player self, TrustedPlayers trusted) {
        UUID owner = found instanceof OwnableEntity ownable ? ownable.getOwnerUUID() : null;
        return TamedBy.of(owner, self == null ? null : self.getUUID(), trusted);
    }

    /**
     * 生物周围的小范围内有没有圈养方块：栅栏、墙、栏门，脚下踩着的也算。
     * 圈住半边也算——半圈里的牲畜多半还是别人家的，拿不准时宁可不碰。
     * 纯函数，离线测试给一个按坐标回方块状态的查找函数。
     */
    static boolean enclosedBy(Function<BlockPos, BlockState> stateAt, BlockPos center) {
        BlockPos from = center.offset(-ENCLOSURE_RADIUS, -1, -ENCLOSURE_RADIUS);
        BlockPos to = center.offset(ENCLOSURE_RADIUS, 2, ENCLOSURE_RADIUS);
        for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
            BlockState state = stateAt.apply(pos.immutable());
            if (state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS)
                    || state.is(BlockTags.FENCE_GATES)) {
                return true;
            }
        }
        return false;
    }
}
