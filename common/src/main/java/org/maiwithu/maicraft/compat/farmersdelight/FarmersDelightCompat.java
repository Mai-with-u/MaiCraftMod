// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.compat.CompatRegistry;

/**
 * 农夫乐事（Farmer's Delight）的联动入口。交给登记表：厨锅、灶台与煎锅三种机器类型
 * （厨锅投料收餐点开界面，灶台与煎锅手持投料、产物掉在旁边捡）、厨锅界面的布局证明，
 * 与观察里的灶台、煎锅、切割板、篮子。每一下读写都经联动入口包一层：装的版本和编译时
 * 用的对不上时停用联动，不让游戏崩。
 */
public final class FarmersDelightCompat extends CompatModule {

    public static final String MOD_ID = "farmersdelight";

    private final FarmersDelightReads reads;

    public FarmersDelightCompat(FarmersDelightReads reads) {
        super(MOD_ID, "农夫乐事");
        this.reads = Objects.requireNonNull(reads, "reads");
    }

    @Override public void contribute(CompatRegistry registry) {
        // 厨锅界面的布局：角色背包 36 格，容器侧九格（六格食材、餐品显示、碗输入、成品输出）全按机器格核对。
        registry.menuLayout(this, new FarmersDelightCookingPotLayout());
        // 三种机器：厨锅点界面、灶台与煎锅手持投料。
        for (MachineCatalogEntry kind : FarmersDelightMachineCatalog.kinds()) {
            registry.machineType(this, services -> new FarmersDelightMachineType(kind, this, reads, services));
        }
        // 观察：厨房四件套在 mod_things 里的样子；切割板与篮子没有别的联动代码，只有观察。
        registry.modSight(this, new FarmersDelightSight(this));
    }

    /** 这一格厨锅里做好的餐；见 {@link FarmersDelightReads#meal}。 */
    public Optional<List<MachineState.Shown>> potMeal(Level level, BlockPos at) {
        return call("读厨锅里的餐", () -> reads.meal(level, at));
    }

    /** 这一格厨锅或煎锅下方有没有热源；见 {@link FarmersDelightReads#heated}。 */
    public Optional<Boolean> potHeated(Level level, BlockPos at) {
        return call("读供热", () -> reads.heated(level, at));
    }

    /** 这一格灶台顶面六格的食物；见 {@link FarmersDelightReads#stoveTop}。 */
    public Optional<List<MachineState.Shown>> stoveTop(Level level, BlockPos at) {
        return call("读灶台顶面", () -> reads.stoveTop(level, at));
    }

    /** 这一格煎锅锅里的食材；见 {@link FarmersDelightReads#skilletContents}。 */
    public Optional<List<MachineState.Shown>> skilletContents(Level level, BlockPos at) {
        return call("读煎锅里的食材", () -> reads.skilletContents(level, at));
    }

    /** 这一格煎锅展示的煎锅的火焰附加等级；见 {@link FarmersDelightReads#skilletFireAspect}。 */
    public Optional<Integer> skilletFireAspect(Level level, BlockPos at) {
        return call("读煎锅的火焰附加", () -> reads.skilletFireAspect(level, at));
    }

    /** 这一格切割板上放着的东西；见 {@link FarmersDelightReads#cuttingBoardContents}。 */
    public Optional<List<MachineState.Shown>> cuttingBoardContents(Level level, BlockPos at) {
        return call("读切割板上的东西", () -> reads.cuttingBoardContents(level, at));
    }

    /** 这一格切割板上放的是不是雕刻的工具；见 {@link FarmersDelightReads#cuttingBoardCarved}。 */
    public Optional<Boolean> cuttingBoardCarved(Level level, BlockPos at) {
        return call("读切割板的雕刻", () -> reads.cuttingBoardCarved(level, at));
    }

}
