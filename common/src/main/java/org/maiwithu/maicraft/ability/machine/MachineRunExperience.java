// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;
import org.maiwithu.maicraft.behavior.experience.LongTermValue;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;

/**
 * 机器运行经历：选配方时只作同档最后比较，选定后在真实推进中计时并按确认终态留档。
 * 工序按配方编号认，没有编号时按可见原料、催化剂、产物与加工时长认；记录还带批次数，
 * 先验取配方加工时长乘批次，旧粗粒度读数不会冒充这条具体工序。
 */
final class MachineRunExperience {
    private final MachineServices services;
    private final AttemptCollector attempts;
    private final AttemptRun run;

    MachineRunExperience(MachineServices services) {
        this.services = services;
        this.attempts = services.attempts();
        this.run = new AttemptRun(attempts);
    }

    double recipePreference(ShownRecipe recipe, String typeId, String targetItem, int targetCount,
                            BlockPos cell, long asOf) {
        int batches = batches(recipe, targetItem, targetCount);
        double raw = raw(recipe, batches);
        return ExperienceScore.knownTimePreference(attempts,
                key(recipe, typeId, targetItem, batches, cell), raw, asOf);
    }

    /** 当前世界运行刻；选工序按它看经历年龄，不把任务调度刻当存档时间。 */
    long now() {
        return attempts.now();
    }

    void begin(ShownRecipe recipe, String typeId, String targetItem, int batches, BlockPos cell, long gameTick) {
        run.begin(key(recipe, typeId, targetItem, batches, cell), raw(recipe, batches), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    /** 整段作业、投燃料和开机没有可比的配方周期。只记实际推进，不把文件名和蓝图内容写入经验。 */
    void beginDirect(String typeId, String item, BlockPos cell, boolean whole, long gameTick) {
        String method = whole ? "full" : item == null ? "switch" : "fuel";
        run.begin(key(typeId, item == null ? "machine" : item, "machine_run/" + method, cell), 0, gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    /** 往机器里倒桶的耗时独立记，不混进投燃料和加工的估算。 */
    void beginBuckets(String typeId, String item, BlockPos cell, long gameTick) {
        run.begin(key(typeId, item, "machine_run/bucket", cell), 0, gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void waitForOutput(long tick, boolean overlapping) {
        run.waitForOutput(tick, overlapping);
    }

    /** 排程只读此刻已经加载的机器和配方。正式开工时还要按当时的存量重新选配方。 */
    ProductionSchedule.Work estimate(ProductionInput.Job job) {
        BlockPos cell = job.cell();
        MachineType type = services.world().stateAt(cell).map(services::claiming).orElse(null);
        boolean unattended = type != null && type.dropArea(cell).isEmpty() && !type.outputVisible(cell);
        long duration = LookBackSchedule.DEFAULT_CYCLE_TICKS;
        long occupied = 2;
        if (type != null) {
            var candidates = services.recipes().making(job.item()).recipes().stream()
                    .filter(recipe -> recipe.madeAt(type.id())).toList();
            if (!candidates.isEmpty()) {
                ShownRecipe recipe = choose(candidates, type.id(), job.item(), job.count(), cell);
                double predicted = recipePreference(recipe, type.id(), job.item(), job.count(), cell, now());
                int count = batches(recipe, job.item(), job.count());
                double raw = raw(recipe, count);
                duration = Math.max(3, Math.round(Double.isFinite(predicted) ? predicted : raw));
                if (unattended) {
                    var key = key(recipe, type.id(), job.item(), count, cell);
                    occupied = Math.clamp(Math.round(attempts.occupied(key, raw, occupied)), 2L, duration - 1);
                }
            }
        }
        // 只有整趟手上工时，没有每次开界面的拆分。留一刻收货，其余手上工作先付，避免过早放出身体。
        return new ProductionSchedule.Work(cell, job.after(), unattended ? occupied - 1 : duration - 1,
                unattended ? duration - occupied : 0, 1);
    }

    ShownRecipe choose(List<ShownRecipe> candidates, String type, String item, int count, BlockPos cell) {
        return MachineRecipeChoice.choose(candidates, item, count, services.world()::carriedCount,
                candidate -> recipePreference(candidate, type, item, count, cell, now()));
    }

    void finish(AttemptEnd end, String why) {
        run.finishNow(end, why);
    }

    private AttemptKey key(ShownRecipe recipe, String typeId, String targetItem, int batches, BlockPos cell) {
        return key(typeId, targetItem, "machine_run/" + identity(recipe) + "/b" + batches, cell);
    }

    private AttemptKey key(String typeId, String targetItem, String method, BlockPos cell) {
        String dimension = services.world().playerSpot().map(MachineWorldView.Spot::dimension).orElse("unknown");
        String area = cell == null ? "" : cell.getX() + "/" + cell.getY() + "/" + cell.getZ();
        return new AttemptKey(dimension, targetItem, method, typeId, area);
    }

    /**
     * 工序的稳定身份：有配方编号用编号；没有编号的展示配方按类别、各格原料与催化剂、
     * 产物与加工时长拼成语义串，选项排序后再拼，同一配方跨次查询得到同一个键。
     */
    static String identity(ShownRecipe recipe) {
        if (recipe.recipeId() != null && !recipe.recipeId().isBlank()) return "id:" + recipe.recipeId();
        StringBuilder text = new StringBuilder("seen:").append(recipe.category());
        appendIngredients(text, "in", recipe.inputs());
        appendIngredients(text, "cat", recipe.catalysts());
        for (ShownStack out : recipe.outputs()) {
            text.append("|out:").append(out.kind()).append(':').append(out.id()).append(':')
                    .append(out.amount()).append(':').append(out.chance());
        }
        return text.append("|cycle:").append(LookBackSchedule.cycleTicks(recipe.definition())).toString();
    }

    private static void appendIngredients(StringBuilder text, String label, List<ShownIngredient> items) {
        for (ShownIngredient ingredient : items) {
            text.append('|').append(label).append(':').append(ingredient.amount()).append(':');
            if (ingredient.tag() != null) {
                text.append('#').append(ingredient.tag());
            } else {
                ingredient.options().stream()
                        .map(stack -> stack.kind() + ":" + stack.id() + ":" + stack.amount())
                        .sorted()
                        .forEach(option -> text.append(option).append(','));
            }
        }
    }

    private static int batches(ShownRecipe recipe, String targetItem, int targetCount) {
        return Math.max(1, MachineIngredients.batchesNeeded(recipe, targetItem, targetCount));
    }

    /** 完整批次的真实加工先验：配方定义的加工时长乘批次数，读不到时长时按机器默认周期算。 */
    private static double raw(ShownRecipe recipe, int batches) {
        // 加工可与别的事并行，但角色投料与收尾前后不重叠：未接上别的活时只按加工段乘批次算先验。
        long processing = (long) LookBackSchedule.cycleTicks(recipe.definition()) * batches;
        return Math.max(1, LongTermValue.production(0, processing, 0, 0));
    }
}
