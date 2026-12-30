// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.behavior.menu.action.MenuWork;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 样板编码终端（ae2:pattern_encoding_terminal）动作：
 * 支持单独切换编码模式/替换开关/切石配方，以及执行一次完整编码（4 种模式均支持，处理模式支持流体与大于 64 数量）。
 *
 * <p>严格遵守防洗样板纪律：编码前先清空输出槽里已有编码样板 → 写入幽灵格并等待同步 →
 * 调 encode() 前核验当前模式配方有效，无效直接报 INVALID_PARAMETER 绝不调 encode() →
 * 缺空白样板报 NEED_ITEM → 编码完成后取出新编码样板回背包再关窗。
 */
final class PatternEncodingAction extends MenuWork {

    private static final String BLANK_PATTERN_ID = "ae2:blank_pattern";

    private enum Step {
        CLEAR_OLD_OUTPUT, WAIT_OLD_CLEARED, SET_MODE_AND_CLEAR, WAIT_MODE_SYNC,
        WRITE_SLOTS, WAIT_RECIPE_SYNC, ENSURE_BLANK, COMMIT_ENCODE, WAIT_ENCODED,
        TAKE_ENCODED, WAIT_TAKEN
    }

    private final BlockPos host;
    private final Direction side;
    private final Ae2Compat compat;
    private final Ae2MachineReads reads;
    private final Ae2MachineCache cache;
    /** 完整编码请求；仅改单一项开关/模式时为 null。 */
    private final PatternEncodingRequest request;
    // 编码和取回各记一次现场，防止输出槽被其他人取空也算入包。
    private int blanksBefore;
    private SlotSnapshot encoded;
    private int matchingBefore;
    /** 单一项修改键名与值；完整编码时为 null。 */
    private final String singleKey;
    private final String singleValue;

    private Step step;
    private String encodedOutputNote = "";

    /** 完整样板编码构造器。 */
    static PatternEncodingAction encode(BlockPos host, Direction side, PatternEncodingRequest request,
            Ae2Compat compat, Ae2MachineReads reads, Ae2MachineCache cache,
            PlayerServices services, Permissions permissions) {
        return new PatternEncodingAction(host, side,
                Ae2MenuActionSupport.openBlockOrPart(host, side, reads, services, permissions),
                compat, reads, cache, Objects.requireNonNull(request, "request"),
                null, null);
    }

    /** 单项参数调整构造器（encode_mode / substitute / substitute_fluids / stonecutting_recipe）。 */
    static PatternEncodingAction singleSetting(BlockPos host, Direction side, String singleKey, String singleValue,
            Ae2Compat compat, Ae2MachineReads reads, Ae2MachineCache cache,
            PlayerServices services, Permissions permissions) {
        return new PatternEncodingAction(host, side,
                Ae2MenuActionSupport.openBlockOrPart(host, side, reads, services, permissions),
                compat, reads, cache, null, Objects.requireNonNull(singleKey, "singleKey"),
                Objects.requireNonNull(singleValue, "singleValue"));
    }

    /** 离线测试用构造器：可注入替身 MenuOpening。 */
    PatternEncodingAction(BlockPos host, Direction side, MenuOpening opening, Ae2Compat compat,
            Ae2MachineReads reads, Ae2MachineCache cache, PatternEncodingRequest request,
            String singleKey, String singleValue) {
        super(opening, "样板编码终端界面没打开");
        this.host = host.immutable();
        this.side = side;
        this.compat = Objects.requireNonNull(compat, "compat");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.request = request;
        this.singleKey = singleKey;
        this.singleValue = singleValue;
        this.step = request == null ? Step.SET_MODE_AND_CLEAR : Step.CLEAR_OLD_OUTPUT;
    }

    @Override protected ActionStatus work(TickContext tick) {
        return switch (step) {
            case CLEAR_OLD_OUTPUT -> clearOldOutput();
            case WAIT_OLD_CLEARED -> waitOldCleared();
            case SET_MODE_AND_CLEAR -> setModeAndClear();
            case WAIT_MODE_SYNC -> waitModeSync();
            case WRITE_SLOTS -> writeSlots();
            case WAIT_RECIPE_SYNC -> waitRecipeSync();
            case ENSURE_BLANK -> ensureBlankPattern();
            case COMMIT_ENCODE -> commitEncode();
            case WAIT_ENCODED -> waitEncoded();
            case TAKE_ENCODED -> takeEncoded();
            case WAIT_TAKEN -> waitTaken();
        };
    }

    // 编码前第一步：若输出槽里已有旧编码样板，先移回背包，防止洗掉旧样板或覆盖失败。
    private ActionStatus clearOldOutput() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isEmpty()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "样板编码终端界面同步超时"));
        }
        if (!view.get().hasEncodedPattern()) {
            step = Step.SET_MODE_AND_CLEAR;
            return ActionStatus.progressed();
        }
        List<Integer> outSlots = compat.menuSlotsOf("ENCODED_PATTERN");
        if (outSlots.isEmpty()) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "找不到样板编码终端的输出样板槽"));
        }
        if (!menu().quickMove(outSlots.getFirst())) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "无法从样板编码终端输出槽移出旧编码样板"));
        }
        resetWait();
        step = Step.WAIT_OLD_CLEARED;
        return ActionStatus.progressed();
    }

    private ActionStatus waitOldCleared() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isPresent() && !view.get().hasEncodedPattern()) {
            step = Step.SET_MODE_AND_CLEAR;
            return ActionStatus.progressed();
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                "输出槽里已有编码样板且无法取回背包（可能背包已满），拒绝覆盖或洗掉旧样板"));
    }

    // 处理单项配置或为完整编码切换目标模式并清空旧幽灵格。
    private ActionStatus setModeAndClear() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isEmpty()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "样板编码终端界面同步超时"));
        }
        if (request == null) {
            return applySingleSetting(view.get());
        }
        if (!reads.sendEncodeMode(request.mode())) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME, "无法切换编码模式至 " + request.mode()));
        }
        reads.sendEncodeClear();
        if (request.substitute() != null) reads.sendEncodeSubstitute(request.substitute());
        if (request.substituteFluids() != null) reads.sendEncodeSubstituteFluids(request.substituteFluids());
        resetWait();
        step = Step.WAIT_MODE_SYNC;
        return ActionStatus.progressed();
    }

    private ActionStatus applySingleSetting(Ae2MachineReads.PatternEncodingMenuView current) {
        boolean sent = switch (singleKey) {
            case "encode_mode" -> reads.sendEncodeMode(PatternEncodingRequest.normalizeMode(singleValue));
            case "substitute" -> reads.sendEncodeSubstitute(Boolean.parseBoolean(singleValue));
            case "substitute_fluids" -> reads.sendEncodeSubstituteFluids(Boolean.parseBoolean(singleValue));
            case "stonecutting_recipe" -> reads.sendEncodeStonecuttingRecipe(singleValue);
            default -> false;
        };
        if (!sent) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                    "无法发送样板编码终端设置 " + singleKey + "=" + singleValue));
        }
        String mode = "encode_mode".equals(singleKey)
                ? PatternEncodingRequest.normalizeMode(singleValue) : current.mode();
        boolean sub = "substitute".equals(singleKey) ? Boolean.parseBoolean(singleValue) : current.substitute();
        boolean subFluids = "substitute_fluids".equals(singleKey)
                ? Boolean.parseBoolean(singleValue) : current.substituteFluids();
        String stone = "stonecutting_recipe".equals(singleKey) ? singleValue : current.stonecuttingRecipeId();
        Ae2MachineCache.EncodingCache prev = cache.encoding(host, side).orElse(null);
        cache.putEncoding(host, side, new Ae2MachineCache.EncodingCache(mode, sub, subFluids, stone,
                prev == null ? "" : prev.lastOutput()));
        return closeWith(null);
    }

    // 不仅要核对模式已切到目标模式，还要等待 clear() 确实把旧网格清空，防止同模式下旧配方残留绕过后续校验。
    private ActionStatus waitModeSync() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isPresent()
                && request.mode().equals(PatternEncodingRequest.normalizeMode(view.get().mode()))
                && isGridCleared(view.get())) {
            step = Step.WRITE_SLOTS;
            resetWait();
            return ActionStatus.progressed();
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.STUCK,
                "等待样板编码终端切换模式 " + request.mode() + " 并清空旧网格超时"));
    }

    /** 判断编码终端旧网格是否已被 clear() 清空：四个模式的残留结果/输入均为空才算干净。 */
    static boolean isGridCleared(Ae2MachineReads.PatternEncodingMenuView view) {
        if (view == null) return false;
        boolean craftEmpty = view.craftingResultId() == null || view.craftingResultId().isEmpty();
        boolean procEmpty = !view.processingInputNonEmpty() && !view.processingPrimaryOutputNonEmpty();
        boolean stoneEmpty = view.stonecuttingRecipeId() == null || view.stonecuttingRecipeId().isEmpty();
        return craftEmpty && procEmpty && stoneEmpty && !view.smithingValid();
    }

    // 逐格写入幽灵槽：处理模式支持流体与 >64 数量（经 GenericStack.wrapInItemStack 包装）。
    private ActionStatus writeSlots() {
        boolean ok = switch (request.mode()) {
            case "crafting" -> writeSlotList("CRAFTING_GRID", request.inputs(), false, true);
            case "processing" -> writeProcessingSlots();
            case "stonecutting" -> writeStonecuttingSlots();
            case "smithing" -> writeSmithingSlots();
            default -> false;
        };
        if (!ok) {
            return closeWith(Problem.of(Problem.Kind.INVALID_PARAMETER,
                    "无法向样板编码终端写入目标模式的幽灵槽（请检查物品、流体或化学品 ID）"));
        }
        resetWait();
        step = Step.WAIT_RECIPE_SYNC;
        return ActionStatus.progressed();
    }

    private boolean writeProcessingSlots() {
        return writeSlotList("PROCESSING_INPUTS", request.inputs(), true, false)
                && writeSlotList("PROCESSING_OUTPUTS", request.outputs(), true, false);
    }

    private boolean writeStonecuttingSlots() {
        if (!writeSlotList("STONECUTTING_INPUT", List.of(request.inputs().getFirst()), false, false)) return false;
        return reads.sendEncodeStonecuttingRecipe(request.stonecuttingRecipe());
    }

    private boolean writeSmithingSlots() {
        return writeSingleSemanticSlot("SMITHING_TABLE_TEMPLATE", request.inputs().get(0))
                && writeSingleSemanticSlot("SMITHING_TABLE_BASE", request.inputs().get(1))
                && writeSingleSemanticSlot("SMITHING_TABLE_ADDITION", request.inputs().get(2));
    }

    private boolean writeSingleSemanticSlot(String semantic, PatternEncodingRequest.SlotEntry entry) {
        List<Integer> slots = compat.menuSlotsOf(semantic);
        if (slots.isEmpty()) return false;
        ItemStack stack = buildGhostStack(entry, false);
        if (stack.isEmpty()) return false;
        return compat.sendSetFilter(slots.getFirst(), stack);
    }

    private boolean writeSlotList(String semantic, List<PatternEncodingRequest.SlotEntry> entries,
            boolean allowGenericWrap, boolean clearUnusedSlots) {
        List<Integer> slots = compat.menuSlotsOf(semantic);
        if (slots.isEmpty()) return false;
        int limit = clearUnusedSlots ? slots.size() : Math.min(slots.size(), entries.size());
        for (int i = 0; i < limit; i++) {
            PatternEncodingRequest.SlotEntry entry = i < entries.size() ? entries.get(i) : null;
            if (entry == null || entry.isEmpty()) {
                if (clearUnusedSlots && !compat.sendSetFilter(slots.get(i), ItemStack.EMPTY)) return false;
                continue;
            }
            ItemStack ghost = buildGhostStack(entry, allowGenericWrap);
            if (ghost.isEmpty()) return false;
            if (!compat.sendSetFilter(slots.get(i), ghost)) return false;
        }
        return true;
    }

    private ItemStack buildGhostStack(PatternEncodingRequest.SlotEntry entry, boolean allowGenericWrap) {
        if (entry.isEmpty()) return ItemStack.EMPTY;
        // 流体、化学品或处理模式下超过 64 的数量必须通过 GenericStack.wrapInItemStack 包装后发 SET_FILTER。
        if (entry.requiresGenericWrap() || (allowGenericWrap && entry.amount() > 64)) {
            if (!allowGenericWrap) return ItemStack.EMPTY;
            return reads.wrapGenericStack(entry.kind(), entry.id(), entry.amount());
        }
        ResourceLocation key = ResourceLocation.tryParse(entry.id());
        if (key == null) return ItemStack.EMPTY;
        Item item = BuiltInRegistries.ITEM.getOptional(key).orElse(Items.AIR);
        if (item == Items.AIR) return ItemStack.EMPTY;
        return new ItemStack(item, (int) Math.max(1, Math.min(64, entry.amount())));
    }

    // 关键防洗样板门槛：先等至少一刻让服务端新槽位同步回来，再确认当前模式配方有效，无效绝不发 encode()！
    private ActionStatus waitRecipeSync() {
        boolean elapsed = syncWaitElapsed();
        if (waitedTicks() == 1) return ActionStatus.running();
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isPresent()) {
            Optional<String> invalid = PatternEncodingRequest.validateMenuBeforeEncode(request, view.get());
            if (invalid.isEmpty()) {
                step = Step.ENSURE_BLANK;
                resetWait();
                return ActionStatus.progressed();
            }
            if (elapsed) {
                return closeWith(Problem.of(Problem.Kind.INVALID_PARAMETER, invalid.get()));
            }
            return ActionStatus.running();
        }
        if (!elapsed) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.STUCK, "等待样板编码配方核验同步超时"));
    }

    // 确保空白样板槽里有 ae2:blank_pattern，没有则从角色背包移入，背包也没有报 NEED_ITEM。
    private ActionStatus ensureBlankPattern() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isEmpty()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "读取空白样板槽超时"));
        }
        if (view.get().blankPatternCount() > 0) {
            step = Step.COMMIT_ENCODE;
            return ActionStatus.progressed();
        }
        Optional<MenuContent.Reading> reading = menu().reading();
        if (reading.isEmpty()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "读取背包空白样板超时"));
        }
        int playerBlankSlot = findBlankPatternSlot(reading.get());
        if (playerBlankSlot < 0) {
            return closeWith(Problem.of(Problem.Kind.NEED_ITEM,
                    "缺少空白样板（ae2:blank_pattern），请先备好空白样板再编码"));
        }
        if (!menu().quickMove(playerBlankSlot)) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "无法将背包里的空白样板移入样板编码终端"));
        }
        resetWait();
        step = Step.COMMIT_ENCODE;
        return ActionStatus.progressed();
    }

    private ActionStatus commitEncode() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isEmpty() || menu().busy()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "编码前界面未完成同步"));
        }
        // 等备料期间别人也能放入样板，提交前仍要保护已有成品。
        if (view.get().hasEncodedPattern()) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "编码前输出格已有样板，未覆盖"));
        }
        blanksBefore = view.get().blankPatternCount();
        if (blanksBefore <= 0) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.NEED_ITEM, "空白样板未能放入样板编码终端"));
        }
        // 发送 encode() 前最后一次防洗样板确认。
        Optional<String> invalid = PatternEncodingRequest.validateMenuBeforeEncode(request, view.get());
        if (invalid.isPresent()) {
            return closeWith(Problem.of(Problem.Kind.INVALID_PARAMETER, invalid.get()));
        }
        if (!reads.sendEncodeCommit()) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME, "发送样板编码指令失败"));
        }
        resetWait();
        step = Step.WAIT_ENCODED;
        return ActionStatus.progressed();
    }

    private ActionStatus waitEncoded() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isPresent() && view.get().hasEncodedPattern() && view.get().blankPatternCount() == blanksBefore - 1) {
            // 冻结刚编码完成时的样板，下一刻收取前再比对，避免把已被换掉的另一张当作本次产物。
            encoded = SlotSnapshot.of(view.get().encodedPattern());
            encodedOutputNote = view.get().encodedPatternOutputId() == null ? "" : view.get().encodedPatternOutputId();
            step = Step.TAKE_ENCODED;
            resetWait();
            return ActionStatus.progressed();
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.STUCK, "已发编码指令，未确认消耗一张空白样板并产出新样板，请核对终端"));
    }

    private ActionStatus takeEncoded() {
        List<Integer> outSlots = compat.menuSlotsOf("ENCODED_PATTERN");
        if (outSlots.isEmpty()) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "找不到输出样板槽以收回编码样板"));
        }
        // 通用布局只提供背包侧，样板格以 AE2 的输出语义为准。
        MenuContent.Reading reading = menu().reading().orElse(null);
        var current = reads.openPatternEncodingMenu().map(view -> SlotSnapshot.of(view.encodedPattern()));
        if (reading == null || current.isEmpty() || current.get().count() != 1 || !encoded.sameIdentity(current.get())) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "已编码，未确认输出格里仍是刚编好的那张样板"));
        }
        matchingBefore = matchingPatterns(reading);
        if (!menu().quickMove(outSlots.getFirst())) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "无法从输出槽收回刚编好的样板"));
        }
        resetWait();
        step = Step.WAIT_TAKEN;
        return ActionStatus.progressed();
    }

    private ActionStatus waitTaken() {
        Optional<Ae2MachineReads.PatternEncodingMenuView> view = reads.openPatternEncodingMenu();
        if (view.isPresent() && !view.get().hasEncodedPattern() && !menu().busy()
                && menu().reading().map(this::matchingPatterns).orElse(-1) == matchingBefore + 1) {
            Ae2MachineReads.PatternEncodingMenuView snap = view.get();
            cache.putEncoding(host, side, new Ae2MachineCache.EncodingCache(
                    snap.mode(), snap.substitute(), snap.substituteFluids(),
                    snap.stonecuttingRecipeId(), encodedOutputNote));
            return closeWith(null);
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "已编出样板，未确认同一张样板进背包，请核对背包和终端"));
    }

    private int matchingPatterns(MenuContent.Reading reading) {
        return reading.playerSnapshots().stream().filter(encoded::sameIdentity).mapToInt(SlotSnapshot::count).sum();
    }

    private static int findBlankPatternSlot(MenuContent.Reading reading) {
        for (int i = 0; i < reading.playerSnapshots().size(); i++) {
            SlotSnapshot snap = reading.playerSnapshots().get(i);
            if (!snap.isEmpty() && BLANK_PATTERN_ID.equals(snap.key())) {
                return reading.playerSlotIds().get(i);
            }
        }
        return -1;
    }

    @Override protected String doing() {
        return request == null
                ? "调整样板编码终端设置 " + singleKey + "=" + singleValue
                : "在样板编码终端按 " + request.mode() + " 模式编码样板";
    }
}
