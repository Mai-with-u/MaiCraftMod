// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.behavior.travel.planning.LandmarkResolver;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 找目标：把目标对象和 block、entity 参数落实成具体的一格方块或一只实体。
 *
 * <p>观察编号 b#、e# 和坐标就是那一个，block、entity 参数只用来核对；记得的地点（或附近写着这个名字的告示牌）、地形特征 f#、
 * 脚边是一片地方，给了 block 或 entity 时在那片地方 radius 内找最近的，没给就用那一格本身。
 * 只给 item、不给目标时不对着任何东西用。别的维度去不了；没加载的先走过去，到了再找。
 * 扫描没扫完不冒充"没有"，下一刻接着问。
 *
 * <p>会改动世界的用法（倒流体、点火、耕地、剪毛、挤奶这类）对圈起来的地盘、额外保护的地标要过保护：
 * 按类型找时跳过它们，坐标和地点落到它们上时要 LLM 用观察编号点名；观察编号点名的就是许可。归属（谁放的）不看。
 */
final class UseTargets {

    /** 找目标的结论。 */
    sealed interface Lookup {
        /** 落实到了具体的一格或一只；named 为真表示由观察编号直接点名（点名即显式许可）。 */
        record Found(ResolvedTarget target, boolean named) implements Lookup {}

        /** 不对着任何方块和实体用，只用手上的东西（喝药水、吹山羊角）。 */
        record HandOnly() implements Lookup {}

        /** 附近搜索还没扫完，下一刻再问。 */
        record Scanning(String what) implements Lookup {}

        /** 目标那一片还没加载：先走过去；heightKnown 为假时只走到那一柱列。 */
        record TravelFirst(WorldPosition where, boolean heightKnown) implements Lookup {}

        /** 落实不了，带该上报的问题。 */
        record Failed(Problem problem) implements Lookup {}
    }

    private final UseInput input;
    private final UseServices services;
    /** 这一次按类型找时有没有因为是别人的而跳过：找不到时据此说清是"只有别人的"。 */
    private boolean skippedOthers;

    UseTargets(UseInput input, UseServices services) {
        this.input = input;
        this.services = services;
    }

    /** 按目标对象的种类落实这一刻的目标。 */
    Lookup lookup() {
        // 每次重新找都重新数跳过了几个别人的：上一刻的扫描结论不带到这一刻。
        skippedOthers = false;
        return switch (input.target()) {
            case null -> nearOrHandOnly(services.world().feet(), false);
            case Target.Here here -> nearOrHandOnly(services.world().feet(), true);
            case Target.Seen seen -> seen(seen.id());
            case Target.Position position -> position(position);
            case Target.Landmark landmark -> landmark(landmark.name());
            default -> new Lookup.Failed(Problem.of(Problem.Kind.UNSUPPORTED,
                    "use 不接受这种目标：" + input.target().kind(), "用观察编号、坐标或记得的地点指定对什么用"));
        };
    }

    // 脚边：给了类型就在身边找最近的；显式传了 target=here 又配了 face（没给 block/entity）是点脚下地面那一格；
    // 其余什么类型都没给就只用手上的东西。
    private Lookup nearOrHandOnly(BlockPos feet, boolean explicitHere) {
        if (input.block() == null && input.entity() == null) {
            if (explicitHere && input.face() != null) {
                return groundUnderFeet(feet);
            }
            return new Lookup.HandOnly();
        }
        if (feet == null) {
            return new Lookup.Failed(Problem.of(Problem.Kind.WRONG_TIME, "这一刻角色不在世界里，找不了目标", null));
        }
        return search(feet);
    }

    // target=here 配了 face：空气没有面，按角色脚下踩着的那块地面落实——站在半砖、耕地、楼梯上时 feet 本身就是非可替换地面，
    // 站在完整方块上（feet 是空气或短草这类可替换方块）时取 feet.below()，走普通指格流程去点那一面。
    private Lookup groundUnderFeet(BlockPos feet) {
        if (feet == null) {
            return new Lookup.Failed(Problem.of(Problem.Kind.WRONG_TIME, "这一刻角色不在世界里，找不了目标", null));
        }
        if (!services.world().loaded(feet)) {
            return travelTo(feet);
        }
        if (!services.world().replaceable(feet)) {
            return block(feet, "脚下地面", Pick.POINTED);
        }
        BlockPos below = feet.below();
        if (!services.world().loaded(below)) {
            return travelTo(below);
        }
        if (!services.world().air(below)) {
            return block(below, "脚下地面", Pick.POINTED);
        }
        return new Lookup.Failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                "脚下没有地面方块可点（角色正悬空），target=here 配 face 找不到落点",
                "落回地面再试，或给具体方块的观察编号 b#、坐标"));
    }

    // 观察编号：实体按游戏实体编号找回当刻的那一只；地形特征是一片地方；设施就是那一格。
    private Lookup seen(String seenId) {
        if (services.seen() == null) {
            return new Lookup.Failed(Problem.of(Problem.Kind.TARGET_GONE,
                    "观察编号 " + seenId + " 对应的东西读不到（感知侧还没接上）", "重新 observe 拿新的观察编号"));
        }
        Optional<ResolvesSeen.Resolved> resolved = services.seen().resolve(seenId);
        if (resolved.isEmpty()) {
            return new Lookup.Failed(Problem.of(Problem.Kind.TARGET_GONE,
                    "观察编号 " + seenId + " 对应的东西已经不在了（走远、被拆或消失）", "重新 observe 拿新的观察编号"));
        }
        ResolvesSeen.Resolved found = resolved.get();
        if (found.gameEntityId() != null) {
            return entity(found.gameEntityId(), "观察编号 " + seenId, true);
        }
        if (seenId.startsWith("f") && (input.block() != null || input.entity() != null)) {
            return search(found.blockPos());
        }
        return block(found.blockPos(), "观察编号 " + seenId, Pick.NAMED);
    }

    // 坐标：别的维度去不了；没给 y 用那一列最上面的方块；没加载先走过去。
    private Lookup position(Target.Position position) {
        String here = services.world().dimension();
        if (position.dimension() != null && here != null && !position.dimension().equals(here)) {
            return new Lookup.Failed(Problem.of(Problem.Kind.UNREACHABLE,
                    "目标坐标在别的维度（" + position.dimension() + "），跨维度出行还没接上", null));
        }
        BlockPos cell;
        if (position.y() == null) {
            BlockPos column = new BlockPos(position.x(), 0, position.z());
            if (!services.world().loaded(column)) {
                return new Lookup.TravelFirst(new WorldPosition(position.x(), 0, position.z(), here), false);
            }
            Optional<BlockPos> ground = services.world().ground(position.x(), position.z());
            if (ground.isEmpty()) {
                return new Lookup.Failed(Problem.of(Problem.Kind.NOT_FOUND,
                        "（" + position.x() + ", " + position.z() + "）那一列没有方块可用", "给出 y 坐标"));
            }
            cell = ground.get();
        } else {
            cell = new BlockPos(position.x(), position.y(), position.z());
        }
        if (input.entity() != null) {
            return services.world().loaded(cell) ? search(cell) : travelTo(cell);
        }
        return block(cell, "坐标", Pick.POINTED);
    }

    // 地点名：记过的地点优先，没记过认附近唯一写着它的告示牌；都落不了如实说，绝不退回到脚边去找。
    // 落出来的是一片地方：给了类型在那一片找（牌子旁边的拉杆、箱子），没给就是那一格。
    private Lookup landmark(String name) {
        ReadsRememberedPlaces places = services.memory() == null ? unknown -> Optional.empty() : services.memory();
        var located = LandmarkResolver.resolve(name, places,
                () -> services.seen() == null ? List.of() : services.seen().signs());
        if (located instanceof LandmarkResolver.Resolution.Missing missing) {
            return new Lookup.Failed(Problem.of(Problem.Kind.NOT_FOUND, missing.reason(), missing.suggestion()));
        }
        WorldPosition at = ((LandmarkResolver.Resolution.Found) located).position();
        String here = services.world().dimension();
        if (at.dimension() != null && here != null && !at.dimension().equals(here)) {
            return new Lookup.Failed(Problem.of(Problem.Kind.UNREACHABLE,
                    "地点「" + name + "」在别的维度（" + at.dimension() + "），跨维度出行还没接上", null));
        }
        BlockPos cell = new BlockPos(at.x(), at.y(), at.z());
        if (!services.world().loaded(cell)) {
            return travelTo(cell);
        }
        if (input.block() != null || input.entity() != null) {
            return search(cell);
        }
        return block(cell, "地点「" + name + "」", Pick.POINTED);
    }

    // 在一片地方按类型找最近的；没扫完不说话，扫完了还没有就是没找到，写明查了多大范围。
    private Lookup search(BlockPos center) {
        if (services.search() == null) {
            return new Lookup.Failed(Problem.of(Problem.Kind.UNSUPPORTED,
                    "附近搜索没接上，按类型找不了目标", "用观察编号或坐标指定对什么用"));
        }
        int radius = (int) input.radius();
        if (input.entity() != null) {
            SearchesNearby.EntityResult result = services.search().nearestEntity(input.entity(), center, radius,
                    this::othersCreature);
            if (result.found().isPresent()) {
                return entity(result.found().getAsInt(), input.entity(), false);
            }
            return result.scannedComplete() ? notFound(input.entity()) : new Lookup.Scanning("正在扫附近的" + input.entity());
        }
        SearchesNearby.BlockResult result = services.search().nearestBlock(input.block(), center, radius,
                this::othersBlock);
        if (result.subWorld().isPresent()) {
            return subWorldBlock(result.subWorld().get(), input.block(), Pick.FOUND);
        }
        if (result.found().isPresent()) {
            return block(result.found().get(), input.block(), Pick.FOUND);
        }
        return result.scannedComplete() ? notFound(input.block()) : new Lookup.Scanning("正在扫附近的" + input.block());
    }

    // 一只实体：按编号找回当刻的它；准星选不中的（掉落物、经验球、箭）用不了；类型对不上就是换了东西。
    private Lookup entity(int entityId, String label, boolean named) {
        Optional<UseSeams.ReadsWorld.SeenEntity> seen = services.world().entity(entityId);
        if (seen.isEmpty()) {
            return new Lookup.Failed(Problem.of(Problem.Kind.TARGET_GONE,
                    label + " 对应的实体已经不在了", "重新 observe 拿新的观察编号"));
        }
        UseSeams.ReadsWorld.SeenEntity now = seen.get();
        if (!now.pickable()) {
            return new Lookup.Failed(Problem.of(Problem.Kind.UNSUPPORTED,
                    now.typeId() + " 准星选不中（掉落物、经验球、射出去的箭这类），use 用不了", "捡东西用 gather"));
        }
        if (input.block() != null) {
            return new Lookup.Failed(Problem.of(Problem.Kind.TARGET_GONE,
                    "目标应为方块 " + input.block() + "，" + label + " 对应的是实体 " + now.typeId(), null));
        }
        if (input.entity() != null && !now.typeId().equals(input.entity())) {
            return new Lookup.Failed(Problem.of(Problem.Kind.TARGET_GONE,
                    "目标应为 " + input.entity() + "，现在是 " + now.typeId(), null));
        }
        return new Lookup.Found(ResolvedTarget.entity(entityId, now.cell(), now.typeId()), named);
    }

    // 按类型找到的一格受圈地保护或结构保护、这次的用法又会改动/破坏它：跳过，记下跳过过。
    private boolean othersBlock(BlockPos cell) {
        String now = services.world().blockId(cell).orElse("minecraft:air");
        ResolvedTarget candidate = ResolvedTarget.block(cell, now, now);
        boolean skip = guarded(candidate, false) || structureGuarded(candidate).isPresent();
        skippedOthers |= skip;
        return skip;
    }

    // 按类型找到的一只是别人的（有名字、驯服、拴绳、圈养）、这次的用法又会改动它：跳过，记下跳过过。
    private boolean othersCreature(int entityId) {
        boolean skip = services.world().entity(entityId)
                .map(seen -> guarded(ResolvedTarget.entity(entityId, seen.cell(), seen.typeId()), false))
                .orElse(false);
        skippedOthers |= skip;
        return skip;
    }

    // 角色自己挑的目标能不能用：只有会改动世界的用法才看保护（圈地与额外保护的地标）；归属（谁放的）不看。
    private boolean guarded(ResolvedTarget target, boolean pointed) {
        UseSeams.OthersThings others = services.others();
        if (others == null) return true;
        Set<String> landmarks = input.permissions().protectedLandmarks();
        return others.changesWorld(input.item(), target)
                && (pointed ? others.someoneElsesPointedAt(target, landmarks) : others.someoneElses(target, landmarks));
    }

    // 结构保护区检查：非点名（纯坐标/地点直指或按类型查找）且会破坏或舀取流体时，拦截建筑、机器与农田灌溉水。
    private Optional<String> structureGuarded(ResolvedTarget target) {
        UseSeams.OthersThings others = services.others();
        return others == null ? Optional.empty() : others.structureGuardReason(input.item(), target);
    }

    /**
     * 备手完成后持实际主手物品对非点名方块目标复核结构保护：
     * 覆盖任意自定义工具标签（备手前还看不出最终拿到手的具体工具），只拦截破坏性或舀取流体手势。
     */
    static Optional<Problem> guardStructureAfterHand(UseServices services, ResolvedTarget target, String heldItem) {
        UseSeams.OthersThings others = services.others();
        if (others == null || target == null || target.isEntity()) return Optional.empty();
        return others.structureGuardReason(heldItem, target).map(why -> Problem.of(Problem.Kind.NEED_APPROVAL,
                target.describe() + why + "，纯坐标直指不破坏或舀取受保护结构，不碰；若确需操作，请先 observe 用 b# 点名",
                "确实要操作，请先 observe 获取目标的观察编号 b# 后点名执行"));
    }

    /**
     * 空桶点到流动流体后自动改舀到同种源格时，必须对新坐标重跑圈地与结构保护检查：
     * 即使原流动水格经过了点名或放行，也不能借自动改舀偷抽受保护区域、建筑、机器或农田的源格。
     */
    static Optional<Problem> guardRedirectedScoop(UseServices services, UseInput input, ResolvedTarget redirected,
            String heldItem) {
        UseSeams.OthersThings others = services.others();
        if (others == null) return Optional.empty();
        Set<String> landmarks = input.permissions().protectedLandmarks();
        if (others.someoneElsesPointedAt(redirected, landmarks)) {
            String why = others.whyOthers(redirected, landmarks);
            return Optional.of(Problem.of(Problem.Kind.NEED_APPROVAL,
                    "点到的是流动流体，追溯到的源格 " + redirected.describe() + why + "，不能自动改舀",
                    "确实要舀这格源格，请先 observe 获取该源格的观察编号 b# 后点名执行"));
        }
        Optional<String> structureWhy = others.structureGuardReason(heldItem, redirected);
        if (structureWhy.isPresent()) {
            return Optional.of(Problem.of(Problem.Kind.NEED_APPROVAL,
                    "点到的是流动流体，追溯到的源格 " + redirected.describe() + structureWhy.get() + "，不能自动改舀",
                    "确实要舀这格源格，请先 observe 获取该源格的观察编号 b# 后点名执行"));
        }
        return Optional.empty();
    }

    /** 一格方块是怎么落到这次 use 上的：点了观察编号、给了坐标或地点、按类型找到的。 */
    private enum Pick {
        /** LLM 用观察编号点名：点名就是许可，不问保护。 */
        NAMED,
        /** 给了坐标或地点：指着这一格。 */
        POINTED,
        /** 按类型找到的最近一格：角色自己挑的，过保护。 */
        FOUND
    }

    // 一格方块：没加载先走过去；若主世界是空气或不符合 block 要求，再查该处挂载的子世界物理结构；
    // 给了 block 就核对那一格现在是不是它；不是点名的，圈地与结构保护区里的破坏/舀取不碰。
    private Lookup block(BlockPos cell, String label, Pick pick) {
        if (!services.world().loaded(cell)) {
            return travelTo(cell);
        }
        boolean worldAir = services.world().air(cell);
        boolean worldMatches = input.block() == null ? !worldAir : services.world().blockIs(cell, input.block());
        if (!worldMatches) {
            Optional<SearchesNearby.SubWorldHit> subHit = services.world().subWorldBlockAt(cell, input.block());
            if (subHit.isPresent()) {
                return subWorldBlock(subHit.get(), label, pick);
            }
        }
        String now = services.world().blockId(cell).orElse("minecraft:air");
        if (input.block() != null && !services.world().blockIs(cell, input.block())) {
            return new Lookup.Failed(Problem.of(Problem.Kind.TARGET_GONE,
                    "目标应为 " + input.block() + "，" + cell.toShortString() + " 现在是 " + now, null));
        }
        ResolvedTarget target = ResolvedTarget.block(cell, now, label + " " + now + " " + cell.toShortString());
        return finalizeBlockTarget(target, pick);
    }

    // 挂载在物理结构子世界上的方块：带上结构身份与地块局部格，沿用同一套保护核对。
    private Lookup subWorldBlock(SearchesNearby.SubWorldHit hit, String label, Pick pick) {
        ResolvedTarget target = ResolvedTarget.subWorldBlock(hit.structureId(), hit.localCell(), hit.worldCell(),
                hit.blockId(), label + " " + hit.blockId() + " " + hit.worldCell().toShortString());
        return finalizeBlockTarget(target, pick);
    }

    private Lookup finalizeBlockTarget(ResolvedTarget target, Pick pick) {
        if (pick != Pick.NAMED && guarded(target, pick == Pick.POINTED)) {
            // 说清是哪一路挡的（记住的区域、额外保护的地标），不只给一句笼统的。
            UseSeams.OthersThings others = services.others();
            String why = others == null ? "保护判断还没接上，拿不准就按受保护算"
                    : others.whyOthers(target, input.permissions().protectedLandmarks());
            return new Lookup.Failed(Problem.of(Problem.Kind.NEED_APPROVAL,
                    target.describe() + why + "，这样用会改动它，不碰",
                    "确实要用，就先 observe 再用观察编号点名它"));
        }
        if (pick != Pick.NAMED) {
            Optional<String> structureWhy = structureGuarded(target);
            if (structureWhy.isPresent()) {
                return new Lookup.Failed(Problem.of(Problem.Kind.NEED_APPROVAL,
                        target.describe() + structureWhy.get()
                                + "，纯坐标直指不破坏或舀取受保护结构，不碰；若确需操作，请先 observe 用 b# 点名",
                        "确实要操作，请先 observe 获取目标的观察编号 b# 后点名执行"));
            }
        }
        return new Lookup.Found(target, pick == Pick.NAMED);
    }

    private Lookup travelTo(BlockPos cell) {
        return new Lookup.TravelFirst(
                new WorldPosition(cell.getX(), cell.getY(), cell.getZ(), services.world().dimension()), true);
    }

    private Lookup notFound(String what) {
        if (skippedOthers) {
            // 附近有，但都在圈地里或点名保护着：要 LLM 点名才动，不是没有。
            return new Lookup.Failed(Problem.of(Problem.Kind.NEED_APPROVAL,
                    input.radius() + " 格内的 " + what + " 都受保护，这样用会改动它们，不碰",
                    "确实要用，就先 observe 再用观察编号点名其中一个"));
        }
        return new Lookup.Failed(Problem.of(Problem.Kind.NOT_FOUND,
                input.radius() + " 格内没有找到 " + what + "（只查了已加载的区域）", null));
    }
}
