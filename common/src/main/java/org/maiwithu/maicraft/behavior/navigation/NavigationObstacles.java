// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSolidEntityObstacles;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 寻路障碍服务：进世界时装上联动登记的障碍来源（原版硬碰撞实体在前），每次算路、沿路检查时问一遍，
 * 按 {@link ObstacleShapes} 的统一规矩换成走不得的地方。baritone 管线与引擎管线都从这一份取。
 * 只在主线程问；同一刻、关注位置没挪一格时复用上一回的答案（后台算路用的是开算时冻结的那一份）。
 * 正坐着的电梯由 {@link #ride} 登记并在两条管线一并排除，坐完 {@link #leave} 撤掉。
 * 实例由构造方持有并注入各消费方，不设全局静态登记。
 */
public final class NavigationObstacles {
    private static final Logger LOG = LoggerFactory.getLogger(NavigationObstacles.class);

    /** 问多大范围：角色周围水平 64 格、上下 32 格。 */
    static final double HORIZONTAL = 64;
    static final double VERTICAL = 32;

    /** 进世界装上的障碍来源：原版硬碰撞实体源在前，联动来源随后；没进世界时是空表。 */
    private final AtomicReference<List<ObstacleSource>> sources = new AtomicReference<>(List.of());
    /** 这一段正坐着的结构（电梯）：轿厢与电梯井不挡自己。 */
    private final Set<String> riding = ConcurrentHashMap.newKeySet();
    /** 上一回问的答案：同一个世界、同一刻、关注位置没挪一格时复用。 */
    private final AtomicReference<Answer> last = new AtomicReference<>(null);

    /**
     * 这一刻的障碍：给碰撞检查的全部，和其中正在动的那些（挡路时先等它过去）。
     *
     * @param all    全部走不得的地方，含没读全的结构的整体范围
     * @param moving 其中正在动的结构换出来的地方
     */
    public record View(PhysicalObstacleSnapshot all, List<AABB> moving) {
        static final View EMPTY = new View(PhysicalObstacleSnapshot.EMPTY, List.of());

        public View {
            moving = List.copyOf(moving);
        }
    }

    private record Answer(WeakReference<Level> level, long tick, Vec3 focus, View view) {
        boolean reusable(Level asked, Vec3 at) {
            return level.get() == asked && tick == asked.getGameTime() && focus.distanceToSqr(at) < 1;
        }
    }

    /** 进世界时装上联动登记的障碍来源；原版硬碰撞实体源自动排在前，保证未装模组时船和潜影贝也照常避让。 */
    public void install(List<ObstacleSource> modSources) {
        List<ObstacleSource> combined = new ArrayList<>(1 + modSources.size());
        combined.add(NavSolidEntityObstacles.INSTANCE);
        for (ObstacleSource source : modSources) {
            if (source != null) {
                combined.add(source);
            }
        }
        sources.set(List.copyOf(combined));
        riding.clear();
        last.set(null);
    }

    /** 离开世界时卸下全部障碍来源，并撤掉乘坐登记与当刻缓存。 */
    public void uninstall() {
        sources.set(List.of());
        riding.clear();
        last.set(null);
    }

    /** 这一段坐上了这个结构（电梯）：它的轿厢与电梯井在两条管线都不挡；坐完调 {@link #leave}。 */
    public void ride(String structureId) {
        riding.add(structureId);
        invalidate();
    }

    public void leave(String structureId) {
        riding.remove(structureId);
        invalidate();
    }

    /** 这一段正坐着的结构编号集合；快照栅格化与动态等待用它排除坐着的结构。 */
    public Set<String> riding() {
        return Set.copyOf(riding);
    }

    /** 装上的障碍来源清单；快照栅格化按它逐个来源问。 */
    public List<ObstacleSource> sources() {
        return sources.get();
    }

    /** 这一刻在走路的角色附近的障碍；没装任何来源时是空的。 */
    public View capture(Level level, Player viewer) {
        List<ObstacleSource> installed = sources.get();
        if (installed.isEmpty() || level == null || viewer == null) return View.EMPTY;
        Vec3 focus = viewer.position();
        Answer lastAnswer = last.get();
        if (lastAnswer != null && lastAnswer.reusable(level, focus)) return lastAnswer.view();
        AABB region = new AABB(focus.x - HORIZONTAL, focus.y - VERTICAL, focus.z - HORIZONTAL,
                focus.x + HORIZONTAL, focus.y + VERTICAL, focus.z + HORIZONTAL);
        List<MovingStructure> structures = structures(level, viewer, region);
        View view = convert(structures, Set.copyOf(riding));
        last.set(new Answer(new WeakReference<>(level), level.getGameTime(), focus, view));
        return view;
    }

    /** 向装上的障碍来源问给定范围内的结构，逐个来源问：一个来源读坏了只少它这一份，别的照常。 */
    public List<MovingStructure> structures(Level level, Player viewer, AABB region) {
        List<ObstacleSource> installed = sources.get();
        if (installed.isEmpty() || level == null || viewer == null || region == null) return List.of();
        List<MovingStructure> structures = new ArrayList<>();
        for (ObstacleSource source : installed) {
            try {
                source.obstacles(level, viewer, region, structures::add);
            } catch (RuntimeException failure) {
                // 一个来源读坏了只少它这一份，别的照常；读不到的结构这一刻就看不见，日志写明。
                LOG.warn("障碍来源读不出来，这一刻少它这一份", failure);
            }
        }
        return structures;
    }

    /** 一串结构换成走不得的地方：全部的给碰撞检查，在动的另列一份。 */
    public static View convert(List<MovingStructure> structures, Set<String> riding) {
        if (structures.isEmpty()) return View.EMPTY;
        List<AABB> all = new ArrayList<>();
        List<AABB> moving = new ArrayList<>();
        int conservative = 0;
        for (MovingStructure structure : structures) {
            List<AABB> blocked = ObstacleShapes.blocked(structure, riding);
            all.addAll(blocked);
            if (structure.moving()) moving.addAll(blocked);
            if (!blocked.isEmpty() && ObstacleShapes.collision(structure).size() == 1 && !structure.complete()) conservative++;
        }
        return new View(new PhysicalObstacleSnapshot(all, structures.size(), conservative,
                conservative > 0 ? "partial" : "observed"), moving);
    }

    private void invalidate() {
        last.set(null);
    }
}
