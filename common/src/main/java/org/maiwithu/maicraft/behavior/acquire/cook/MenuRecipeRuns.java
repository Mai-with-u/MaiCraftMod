// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import net.minecraft.world.level.Level;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingRecipe;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.menu.client.ClientOpenedMenu;
import org.maiwithu.maicraft.behavior.menu.MenuClick;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuReopenCount;
import org.maiwithu.maicraft.behavior.menu.MenuSession;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.take.TransferRun;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerRecipeBooks;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 在工作站上动手做配方的生产实现：走到设施跟前、点开界面（见 {@link StationVisit}），按这种设施在原版里的用法摆料，
 * 产出格一出货就整堆收进背包，做够件数（按背包里实际多出来的算）再关上界面。界面中途被关掉（吃东西、自卫打断，
 * 或别的原因）不当成做完：回到设施跟前重新点开接着做，格子里的料关界面时原版已经还回背包。
 *
 * <p>几种设施的用法不同，都按原版界面真实的规矩来：
 * <ul>
 *   <li>背包合成格：摆得进 2×2 的合成不用工作台，打开背包照工作台的做法做（见 {@link InventoryCrafting}）；</li>
 *   <li>工作台：经配方簿一次摆一份原料，取走产出再摆下一份；配方簿点不了（还没解锁、原料带附魔或改过名）
 *       就逐格摆（见 {@link CraftingGridFill}），一次摆几份、一下取走；</li>
 *   <li>熔炉：装好原料和燃料就关上界面在旁边等，烧好了回来取；obtain 这一场一炉要烧一分钟以上就装好炉先走、
 *       挂计时，到点回来取（见 {@link FurnaceRun}）；</li>
 *   <li>锻造台：模板、要升级的物品、升级材料依次 shift 点进三格，一件一件升级（见 {@link SmithingRun}）；</li>
 *   <li>酿造台：燃料、瓶子、材料各放一件，看见冒泡就关上界面等，酿完一步回来放下一步的材料（见 {@link BrewingRun}）；</li>
 *   <li>石切台：配方簿不管石切台。把原料拿到手上，右键一件一件放进投入口，放够要切的件数，
 *       多的放回原格；再按下这条配方的按钮，取走产出。关界面时原版会把投入口剩下的还回背包。</li>
 * </ul>
 * 点格子的搬运（收成品、合成格清回背包）整笔交给搬运执行逐刻点、按标准核对式出结论；
 * 配方簿与石切台按钮走模组协议的挂起动作，石切台喂料按光标实况逐下点，都不在搬运执行里。
 * 每一下点击都等游戏确认再点下一下；设施到现场不在、点不开、界面认不出都如实失败，引擎换别的路。
 * 做完把这台设施记成"亲手用过的工作站"。
 */
public final class MenuRecipeRuns implements RecipeRuns, BrewingRuns {

    /** 一下点击等游戏确认的期限（刻）。 */
    private static final int CLICK_TIMEOUT_TICKS = 100;
    /** 合成、石切一轮的总期限：走过去、点开、摆料收货都算上。 */
    private static final int GIVE_UP_TICKS = 20 * 60;
    /** 逐格摆料时每一下点击多给的时间（刻）：一下要等游戏确认，一轮几十下。 */
    static final int TICKS_PER_GRID_CLICK = 5;
    /** 界面不是被打断关上、而是无缘无故没了，最多重开几次。 */

    /** 合成台界面的类型注册 ID。 */
    private static final String CRAFTING_MENU = "minecraft:crafting";
    /** 熔炉界面的类型注册 ID。高炉、烟熏炉的界面布局和熔炉一样（投入口、燃料槽、产出格），只是类型不同。 */
    private static final String FURNACE_MENU = "minecraft:furnace";
    private static final String BLAST_FURNACE_MENU = "minecraft:blast_furnace";
    private static final String SMOKER_MENU = "minecraft:smoker";
    /** 石切台界面的类型注册 ID。 */
    private static final String STONECUTTER_MENU = "minecraft:stonecutter";
    /** 锻造台界面的类型注册 ID。 */
    private static final String SMITHING_MENU = "minecraft:smithing";
    /** 酿造台界面的类型注册 ID。 */
    private static final String BREWING_MENU = "minecraft:brewing_stand";

    // 容器侧格子的次序（原版界面布局）：石切台 0 投入口、1 产出格；工作台 0 产出格、1 到 9 合成格。
    private static final int CUTTER_INPUT = 0;

    private final BringsPlayerClose close;
    private final Interactions interactions;
    private final ReadsFuels fuels;
    private final WorldMemory memory;
    private final Supplier<PlayerContext> context;
    /** 装炉就走留下的那几台：烧炉子的动作走的时候记一笔，回来时核对。 */
    private final FurnacesLeftCooking leftCooking;
    /** 刚用过但没用上的炉子（正忙、投料被拒）：记一阵，下一轮排熔炼路线先划掉（见 BusyStoves）。 */
    private final BusyStoves busyStoves = new BusyStoves(System::currentTimeMillis);

    public MenuRecipeRuns(BringsPlayerClose close, Interactions interactions, ReadsFuels fuels,
            WorldMemory memory, Supplier<PlayerContext> context, FurnacesLeftCooking leftCooking) {
        this.close = Objects.requireNonNull(close, "close");
        this.interactions = Objects.requireNonNull(interactions, "interactions");
        this.fuels = Objects.requireNonNull(fuels, "fuels");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.context = Objects.requireNonNull(context, "context");
        this.leftCooking = Objects.requireNonNull(leftCooking, "leftCooking");
    }

    @Override
    public Optional<Action> run(WorkstationRecipe recipe, WorldPosition station, int times, Permissions permissions,
            TaskRecords records) {
        return runAtAnyOf(recipe, List.of(station), times, permissions, records);
    }

    // 记得好几台同种炉子时都交给烧炉子的动作：第一台正忙就换下一台。合成与石切台站在跟前一口气做完，只用第一台。
    @Override
    public Optional<Action> runAtAnyOf(WorkstationRecipe recipe, List<WorldPosition> stations, int times,
            Permissions permissions, TaskRecords records) {
        return runAtAnyOf(recipe, stations, times, permissions, records, false);
    }

    // 只有 obtain 这一场 leavesLongCooking 为真：一炉要烧一分钟以上时装好炉先走；别的能力途中来烧照旧在旁边等。
    @Override
    public Optional<Action> runAtAnyOf(WorkstationRecipe recipe, List<WorldPosition> stations, int times,
            Permissions permissions, TaskRecords records, boolean leavesLongCooking) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        if (level == null) {
            return Optional.empty();
        }
        // 配方按注册 ID 认回游戏自己的配方对象：配方簿与石切台按钮都只认这个对象，认不回就动不了手。
        ResourceLocation id = ResourceLocation.tryParse(recipe.id());
        if (id == null) {
            return Optional.empty();
        }
        // 烧炼要关着界面等炉子、烧好再回来取，单独一个动作；锻造台三格各放一样、一件一件升级，也单独一个动作；
        // 合成与石切台站在跟前一口气做完。
        return level.getRecipeManager().byKey(id).flatMap(holder -> {
            if (recipe.kind().cooks()) {
                // 刚没用上的炉子先划掉：不再把同一台忙炉排回头。都划掉了这条熔炼路就不选，交引擎换路；
                // 只记得这一台（点名的那台）时照旧去试，试了正忙如实说，不由这里替 LLM 放弃点名的地方。
                List<WorldPosition> usable = stations.stream().filter(at -> !busyStoves.recent(at)).toList();
                if (usable.isEmpty() && stations.size() > 1) {
                    return Optional.empty();
                }
                List<WorldPosition> furnaces = usable.isEmpty() ? stations : usable;
                return Optional.<Action>of(new FurnaceRun(holder, recipe, furnaces, times, at -> visit(recipe, at, permissions),
                        fuels, memory, records, leftCooking, leavesLongCooking, busyStoves));
            }
            if (recipe.kind() == WorkstationRecipe.Kind.SMITHING) {
                return holder.value() instanceof SmithingRecipe upgrade
                        ? Optional.<Action>of(new SmithingRun(upgrade, recipe, stations.getFirst(), times,
                                at -> visit(recipe, at, permissions), memory, records))
                        : Optional.<Action>empty();
            }
            return Optional.<Action>of(new WorkAction(holder, recipe, stations.getFirst(), times, permissions, records));
        });
    }

    // 照一整条酿药水：酿造台关着界面等、回来接着放，单独一个动作；备料与清点身上由来源交进来。
    @Override
    public Optional<Action> brew(BrewPlan plan, List<WorldPosition> stands, Permissions permissions, TaskRecords records,
            ItemNeeds needs, ToIntFunction<String> carried, Consumer<WorldPosition> occupied) {
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null || stands.isEmpty()) return Optional.empty();
        String doing = "酿" + plan.target().written();
        return Optional.of(new BrewingRun(plan, stands,
                at -> visit(WorkstationRecipe.Kind.BREWING, doing, at, permissions),
                needs, carried, occupied, permissions, memory, records));
    }

    // 到设施跟前点开界面的一趟：站位、点开、等同步、认界面类型，做配方和烧炉子共用。
    private StationVisit visit(WorkstationRecipe recipe, WorldPosition station, Permissions permissions) {
        String doing = (recipe.kind().cooks() ? "烧" : "做") + recipe.result().describe();
        return visit(recipe.kind(), doing, station, permissions);
    }

    private StationVisit visit(WorkstationRecipe.Kind kind, String doing, WorldPosition station, Permissions permissions) {
        String menuType = switch (kind) {
            case CRAFTING -> CRAFTING_MENU;
            case SMELTING -> FURNACE_MENU;
            case BLASTING -> BLAST_FURNACE_MENU;
            case SMOKING -> SMOKER_MENU;
            case STONECUTTING -> STONECUTTER_MENU;
            case SMITHING -> SMITHING_MENU;
            case BREWING -> BREWING_MENU;
        };
        return new StationVisit(close, interactions, context, station, permissions,
                workstationName(kind), doing, reading -> menuTypeIs(reading, menuType));
    }

    // 界面类型对得上这种设施才动手。
    private static boolean menuTypeIs(MenuContent.Reading reading, String typeId) {
        String shown = reading.slots().menuTypeId() == null ? "" : reading.slots().menuTypeId().toLowerCase(Locale.ROOT);
        return shown.equals(typeId);
    }

    @Override
    public boolean craftsInInventory() {
        return true;
    }

    // 摆得进 2×2 的合成在背包合成格里做：按注册 ID 认回游戏自己的配方对象，配方簿只认它。
    @Override
    public Optional<Action> runInInventory(WorkstationRecipe recipe, int times, TaskRecords records) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        ResourceLocation id = ResourceLocation.tryParse(recipe.id());
        if (level == null || id == null || !recipe.fitsInInventory()) {
            return Optional.empty();
        }
        return level.getRecipeManager().byKey(id).map(holder -> new InventoryCrafting(holder, recipe, times, context,
                records));
    }

    @Override
    public Optional<Action> runAtRememberedStation(WorkstationRecipe recipe, int times, Permissions permissions,
            TaskRecords records) {
        return runAtRememberedStation(recipe, times, permissions, records, false);
    }

    @Override
    public Optional<Action> runAtRememberedStation(WorkstationRecipe recipe, int times, Permissions permissions,
            TaskRecords records, boolean leavesLongCooking) {
        // 刚就地摆下的那台就是最新记下的：按方块类型从记忆里找记录时刻最新的工作站。
        String blockType = workstationBlockType(recipe.kind());
        return memory.allRecords().stream()
                .filter(record -> record.kind() == MemoryKind.WORKSTATION)
                .filter(record -> blockType.equals(record.blockType()))
                .sorted((a, b) -> b.recordedAt().compareTo(a.recordedAt()))
                .findFirst()
                .flatMap(record -> runAtAnyOf(recipe, List.of(record.position()), times, permissions, records,
                        leavesLongCooking));
    }

    /** 一下点击确认之后要做的结算；拿到的是这下点击最后的状态。 */
    @FunctionalInterface
    private interface Settlement {
        ActionStatus settle(PendingMenuAction.Status status, TickContext tick);
    }

    /** 手上这笔搬运在做什么：收成品与清合成格的结论交待不同，按它分流。 */
    private enum MoveKind { TAKE_OUTPUT, CLEAR_GRID }

    /** 在工作台、石切台上动手做一轮：走到跟前点开 → 摆料与收货 → 关上，跨刻推进。 */
    private final class WorkAction implements Action {

        /** 推进的先后：走到跟前点开、摆料收货、关上。 */
        private enum Stage { VISIT, WORK, CLOSE }

        private final RecipeHolder<?> holder;
        /** 这次任务的许可：走到设施跟前时能动多少地形按它来。 */
        private final Permissions permissions;
        private final WorkstationRecipe recipe;
        private final WorldPosition station;
        /** 想做出的总件数：按配方的单次产出与次数估。 */
        private final int targetItems;
        /** 发起任务的记账口：每取一次货记一笔做出的东西；null 不记。 */
        private final TaskRecords records;

        private Stage stage = Stage.VISIT;
        /** 走到跟前点开的这一趟；界面被关掉要重开时换新的一趟。 */
        private StationVisit visit;
        /** 点开的那份界面的读取接口。 */
        private MenuContent menus;
        /** 收尾关界面用的那一份会话：认领一次，之后每刻只推进它。 */
        private MenuSession closingSession;
        private int waited;
        private final MenuReopenCount reopens = new MenuReopenCount();
        private boolean closedByPause;
        /** 背包里实际多出来的产出件数：每次取货按取货前后背包里的数量差记。 */
        private int produced;
        private Problem failure;
        /** 正在等游戏确认的那一下点击，以及确认后的结算；配方簿与石切台按钮走这里。 */
        private PendingMenuAction pending;
        private Settlement settlement;
        /** 认领到的那份界面与手上的搬运：收成品与清合成格交给它。 */
        private OpenedMenu menu;
        private TransferRun run;
        private MoveKind moveKind;
        private String moveWhat = "";
        /** 取货前背包里有几件产出：结论没直接报差时的对照。 */
        private int carriedBefore;
        /** 石切台喂料：原料拿在手上时从哪一格拿起来的、还要往投入口放几件；没在喂料时为 -1。 */
        private int feedFrom = -1;
        private int feedLeft;
        /** 配方簿点不了：这条还没解锁，或配方簿摆过一次没摆上；之后这一轮都逐格摆。 */
        private boolean byHand;
        /** 正在逐格摆的这一轮；没在摆时为 null。 */
        private CraftingGridFill filling;
        /** 总期限：逐格摆料时按点击的下数再多给一些。 */
        private int giveUpTicks = GIVE_UP_TICKS;

        WorkAction(RecipeHolder<?> holder, WorkstationRecipe recipe, WorldPosition station, int batches,
                Permissions permissions, TaskRecords records) {
            this.permissions = permissions;
            this.holder = holder;
            this.recipe = recipe;
            this.station = station;
            this.targetItems = batches * recipe.resultCount();
            this.records = records;
        }

        @Override
        public ActionStatus tick(TickContext tick) {
            if (failure != null) {
                return ActionStatus.failed(failure);
            }
            if (++waited > giveUpTicks) {
                return fail(Problem.Kind.STUCK, "在" + workstationName() + "上做" + recipe.result().describe() + "超时，先收手");
            }
            if (pending != null) {
                return awaitClick(tick);
            }
            return switch (stage) {
                case VISIT -> visit(tick);
                case WORK -> work(tick);
                case CLOSE -> close(tick);
            };
        }

        // 走到跟前点开：每次重开都重新走一遍，人可能被挤开、撤离过。
        private ActionStatus visit(TickContext tick) {
            if (visit == null) {
                visit = MenuRecipeRuns.this.visit(recipe, station, permissions);
            }
            ActionStatus status = visit.tick(tick);
            if (status instanceof ActionStatus.Failed failed) {
                failure = failed.problem();
                return status;
            }
            if (status instanceof ActionStatus.Done) {
                menus = visit.menus();
                menu = ClientOpenedMenu.claimCurrent(visit.context(), visit.menus());
                run = menu == null ? null : new TransferRun(menu);
                closingSession = null;
                stage = Stage.WORK;
                return ActionStatus.progressed();
            }
            return status;
        }

        // 界面没了：被生存需求打断时关的、或别的原因关的，都回到设施跟前重新点开接着做，不当成做完了。
        // 不是打断关的、一再被关掉才如实失败；格子里、鼠标上的料关界面时原版已经还回背包，石切台喂料从头来。
        private ActionStatus reopen() {
            if (!reopens.mayReopen(closedByPause)) {
                return fail(Problem.Kind.STUCK, workstationName() + "的界面一再被关掉，" + recipe.result().describe()
                        + "做不下去");
            }
            closedByPause = false;
            feedFrom = -1;
            feedLeft = 0;
            filling = null;
            dropVisit();
            stage = Stage.VISIT;
            return ActionStatus.progressed();
        }

        private void dropVisit() {
            if (visit != null) visit.close();
            visit = null;
            menus = null;
            menu = null;
            run = null;
            closingSession = null;
        }

        // 还在的界面才读：点开的那份已经关了（就算又开了别的界面）都按界面没了算。
        private Optional<MenuContent.Reading> openReading() {
            return menus == null ? Optional.empty() : menus.current().filter(reading -> reading.channel().stillOpen());
        }

        // 摆料与收货：产出格有货先收；做够了关界面；否则按设施种类摆下一份料。
        private ActionStatus work(TickContext tick) {
            Optional<MenuContent.Reading> reading = openReading();
            if (reading.isEmpty()) {
                return reopen();
            }
            MenuContent.Reading open = reading.get();
            // 逐格摆到一半：先摆完这一轮；摆到一半时产出格可能先出了别的东西（四块木板先凑成工作台），不去收它。
            if (filling != null) {
                return continueFilling(tick);
            }
            if (run != null && !run.idle()) {
                return run.tickAction(this::onMoveSettled);
            }
            if (feedFrom < 0 && produced >= targetItems) {
                memory.rememberWorkstationUsed(station, workstationBlockType(recipe.kind()), Instant.now());
                stage = Stage.CLOSE;
                return ActionStatus.progressed();
            }
            int output = outputIndex();
            if (feedFrom < 0 && !open.containerSnapshots().get(output).isEmpty()) {
                return takeOutput(open, output);
            }
            if (recipe.kind() == WorkstationRecipe.Kind.STONECUTTING) {
                return feedStonecutter(tick, open);
            }
            // 配方簿里这条还没解锁就直接逐格摆；解锁了先走配方簿。
            if (!byHand && !PlayerRecipeBooks.contains(tick.player().player(), holder)) {
                byHand = true;
            }
            return byHand ? placeByHand(tick, open) : placeByRecipeBook(tick);
        }

        // 逐格摆一轮：合成格里有上一份留下的东西（返还的空桶、配方簿摆到一半的料）先快速移动回背包，
        // 格子空了再按身上的料排一轮；身上的料一份都摆不满就如实说缺料。
        private ActionStatus placeByHand(TickContext tick, MenuContent.Reading open) {
            List<SlotSnapshot> container = open.containerSnapshots();
            for (int i = 1; i < container.size(); i++) {
                if (container.get(i).isEmpty()) continue;
                int slotId = open.containerSlotIds().get(i);
                SlotSnapshot shown = container.get(i);
                // 上一份留下的东西整堆快速移动回背包，收不回（背包满了）就如实说缺地方。
                moveWhat = "合成格里剩下的" + shown.stack().getHoverName().getString();
                run.begin(new TransferRun.Move(List.of(new MenuClick(slotId, true, 0, false)),
                        new TransferRun.Check.IntoBackpack(shown::sameIdentity, shown.count()),
                        moveWhat + "收回背包"));
                moveKind = MoveKind.CLEAR_GRID;
                return ActionStatus.progressed();
            }
            int stillToMake = Math.max(1, (targetItems - produced + recipe.resultCount() - 1) / recipe.resultCount());
            Optional<CraftingGridFill> fill = CraftingGridFill.plan(holder, 3,
                    open.containerSlotIds().subList(1, container.size()), open.containerSlotIds().get(0),
                    open.playerSlotIds(), open.playerSnapshots().stream().map(SlotSnapshot::stack).toList(),
                    stillToMake, recipe.result());
            if (fill.isEmpty()) {
                return fail(Problem.Kind.NEED_ITEM, "配方簿点不了，逐格摆时身上的料摆不满一份"
                        + recipe.result().describe());
            }
            filling = fill.get();
            giveUpTicks += filling.clickCount() * TICKS_PER_GRID_CLICK;
            return continueFilling(tick);
        }

        // 推进逐格摆的这一轮：摆完、产出格出了成品交回去取货；没得到确认或摆法对不上如实失败。
        private ActionStatus continueFilling(TickContext tick) {
            ActionStatus status = filling.tick(tick.player());
            if (status instanceof ActionStatus.Done) {
                filling = null;
                return ActionStatus.progressed();
            }
            if (status instanceof ActionStatus.Failed failed) {
                filling = null;
                failure = failed.problem();
            }
            return status;
        }

        // 取货：产出格整堆快速移动进背包，交给搬运执行核对——背包里这件东西真多出来才算。
        // 收到几件按取货前后背包里这件东西的数量差记，不按产出格上写的数猜；真收进来几件就记几件，
        // 自制的东西逐笔记进发起任务的结果，结果里的变化能和背包净变化对得上。
        private ActionStatus takeOutput(MenuContent.Reading open, int output) {
            int slotId = open.containerSlotIds().get(output);
            int amount = open.containerSnapshots().get(output).count();
            carriedBefore = carriedResults(open);
            run.begin(new TransferRun.Move(List.of(new MenuClick(slotId, true, 0, false)),
                    new TransferRun.Check.IntoBackpack(snapshot -> !snapshot.isEmpty()
                            && itemId(snapshot.stack()).equals(recipe.result().itemId()), amount),
                    "收" + recipe.result().describe()));
            moveKind = MoveKind.TAKE_OUTPUT;
            return ActionStatus.progressed();
        }

        // 一笔搬运出了结论：清格收不回如实说缺地方；收成品没动就是背包满了，
        // 对不上按实际多出来的记，界面中途没了照常往下走，下一刻发现界面没了会重开。
        private ActionStatus onMoveSettled(TransferRun.MoveResult result) {
            if (moveKind == MoveKind.CLEAR_GRID) {
                if (result instanceof TransferRun.MoveResult.Confirmed
                        || result instanceof TransferRun.MoveResult.MenuGone) {
                    return ActionStatus.progressed();
                }
                return fail(Problem.Kind.INVENTORY_FULL, moveWhat + "收不回背包，背包可能满了");
            }
            if (result instanceof TransferRun.MoveResult.MenuGone) {
                return ActionStatus.progressed();
            }
            if (result instanceof TransferRun.MoveResult.NotMoved) {
                return fail(Problem.Kind.INVENTORY_FULL,
                        "产出格的" + recipe.result().describe() + "收不进背包，背包可能满了");
            }
            int gained = result instanceof TransferRun.MoveResult.Confirmed(int amount) ? amount
                    : openReading().map(now -> Math.max(0, carriedResults(now) - carriedBefore)).orElse(0);
            produced += gained;
            if (gained > 0 && records != null) {
                records.change(Change.of(Change.Kind.ITEM_GAINED, recipe.result().itemId(), gained));
            }
            return ActionStatus.progressed();
        }

        // 工作台的原料经配方簿摆：一次一份，等格子里真的出现原料才算摆上。
        private ActionStatus placeByRecipeBook(TickContext tick) {
            PlayerContext player = tick.player();
            if (!ready(player)) {
                return ActionStatus.running();
            }
            PendingMenuAction placing = player.menuActions().placeRecipe(player, holder, false,
                    ingredientsPlaced(), CLICK_TIMEOUT_TICKS);
            // 配方簿没摆上（原料带附魔、改过名配方簿不认，或别的原因）：不在这里认输，改逐格摆，缺不缺料由逐格摆说。
            return submit(placing, (status, later) -> {
                if (status != PendingMenuAction.Status.CONFIRMED_APPLIED) byHand = true;
                return ActionStatus.progressed();
            });
        }

        // 石切台：手上拿着原料就接着往投入口放；投入口空着就去拿原料；料够了还没选配方就按配方按钮。
        private ActionStatus feedStonecutter(TickContext tick, MenuContent.Reading open) {
            if (feedFrom >= 0) {
                return continueFeeding(tick, open);
            }
            if (open.containerSnapshots().get(CUTTER_INPUT).isEmpty()) {
                return pickUpIngredient(tick, open);
            }
            return selectCut(tick);
        }

        // 拿原料：身上第一堆配方认的原料拿到手上，要放几件按还差几次记下。
        private ActionStatus pickUpIngredient(TickContext tick, MenuContent.Reading open) {
            for (int i = 0; i < open.playerSnapshots().size(); i++) {
                SlotSnapshot stack = open.playerSnapshots().get(i);
                if (stack.isEmpty() || !isIngredient(stack.stack())) continue;
                int slotId = open.playerSlotIds().get(i);
                int needed = Math.max(1, (targetItems - produced + recipe.resultCount() - 1) / recipe.resultCount());
                return click(tick, slotId, 0, ClickType.PICKUP, cursorFilled(), (status, later) -> {
                    if (status != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                        return fail(Problem.Kind.REFUSED_BY_GAME, "拿不起石切台要切的原料");
                    }
                    feedFrom = slotId;
                    feedLeft = needed;
                    return ActionStatus.progressed();
                });
            }
            return fail(Problem.Kind.NEED_ITEM, "身上没有石切台要切的原料，切不出" + recipe.result().describe());
        }

        // 喂料：右键一下放一件进投入口；放够了或手上没了，把多的放回原来那一格。
        private ActionStatus continueFeeding(TickContext tick, MenuContent.Reading open) {
            ItemStack carried = tick.player().player().containerMenu.getCarried();
            int inputSlot = open.containerSlotIds().get(CUTTER_INPUT);
            if (feedLeft > 0 && !carried.isEmpty()) {
                int inputBefore = open.containerSnapshots().get(CUTTER_INPUT).count();
                return click(tick, inputSlot, 1, ClickType.PICKUP, slotGrew(inputSlot, inputBefore), (status, later) -> {
                    if (status != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                        return fail(Problem.Kind.REFUSED_BY_GAME, "原料没能放进石切台的投入口");
                    }
                    feedLeft--;
                    return ActionStatus.progressed();
                });
            }
            if (carried.isEmpty()) {
                feedFrom = -1;
                return ActionStatus.progressed();
            }
            return click(tick, feedFrom, 0, ClickType.PICKUP, cursorEmptied(), (status, later) -> {
                if (status != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                    return fail(Problem.Kind.REFUSED_BY_GAME, "多拿的原料没能放回背包");
                }
                feedFrom = -1;
                return ActionStatus.progressed();
            });
        }

        // 选配方：按这条配方在石切台按钮里的次序按下去，产出格出货才算选上。
        private ActionStatus selectCut(TickContext tick) {
            PlayerContext player = tick.player();
            if (!(player.player().containerMenu instanceof StonecutterMenu cutter)) {
                return fail(Problem.Kind.UNSUPPORTED, "打开的不是石切台，切不了" + recipe.result().describe());
            }
            List<? extends RecipeHolder<?>> choices = cutter.getRecipes();
            int index = -1;
            for (int i = 0; i < choices.size(); i++) {
                if (choices.get(i).id().equals(holder.id())) index = i;
            }
            if (index < 0) {
                return fail(Problem.Kind.NEED_ITEM, "投入口的原料切不出" + recipe.result().describe());
            }
            if (!ready(player)) {
                return ActionStatus.running();
            }
            int chosen = index;
            MenuConfirmation selected = (who, click) -> who.player().containerMenu instanceof StonecutterMenu menu
                    && menu.getSelectedRecipeIndex() == chosen && menu.getSlot(1).hasItem()
                    ? MenuConfirmation.Outcome.APPLIED : MenuConfirmation.Outcome.PENDING;
            return submit(player.menuActions().pressButton(player, chosen, selected, CLICK_TIMEOUT_TICKS),
                    (status, later) -> status == PendingMenuAction.Status.CONFIRMED_APPLIED ? ActionStatus.progressed()
                            : fail(Problem.Kind.REFUSED_BY_GAME, "石切台没有选上切" + recipe.result().describe() + "的配方"));
        }

        // 关界面：打开者负责关闭；一份界面会话从头用到尾，只请求游戏关一次、期限按这份会话算。
        // 关不上不冒充没开过，照常收场让引擎清点。
        private ActionStatus close(TickContext tick) {
            Optional<MenuContent.Reading> reading = openReading();
            if (reading.isEmpty()) {
                return ActionStatus.done();
            }
            if (closingSession == null) {
                MenuSession.Claim claim = MenuSession.claim(reading.get().channel());
                if (claim instanceof MenuSession.Claim.Refused) {
                    return ActionStatus.done();
                }
                closingSession = ((MenuSession.Claim.Owned) claim).session();
            }
            var closing = closingSession.closeNow(reading.get().channel(), tick.player().gameTick());
            if (closing instanceof MenuSession.Closing.Closed || closing instanceof MenuSession.Closing.Failed) {
                return ActionStatus.done();
            }
            return ActionStatus.running();
        }

        // 点一下格子：别的界面操作没结清或界面还没真正显示时不点，下一刻再看。
        private ActionStatus click(TickContext tick, int slotId, int button, ClickType type,
                MenuConfirmation confirmation, Settlement after) {
            PlayerContext player = tick.player();
            if (!ready(player)) {
                return ActionStatus.running();
            }
            return submit(player.menuActions().click(player, slotId, button, type, confirmation, CLICK_TIMEOUT_TICKS),
                    after);
        }

        private boolean ready(PlayerContext player) {
            return !player.menuActions().hasPendingTransaction() && player.menuActions().ensureVisible(player);
        }

        private ActionStatus submit(PendingMenuAction submitted, Settlement after) {
            pending = submitted;
            settlement = after;
            return ActionStatus.progressed();
        }

        // 等这一下点击的结果；有了结果交给它的结算决定下一步。
        private ActionStatus awaitClick(TickContext tick) {
            pending = tick.player().menuActions().poll(tick.player(), pending);
            if (!pending.terminal()) {
                return ActionStatus.running();
            }
            PendingMenuAction.Status status = pending.status();
            Settlement after = settlement;
            pending = null;
            settlement = null;
            return after.settle(status, tick);
        }

        private ActionStatus fail(Problem.Kind kind, String message) {
            failure = Problem.of(kind, message, null);
            return ActionStatus.failed(failure);
        }

        // 背包侧有几件这次要做的东西：取货前后各数一次，差就是这次真收进来的。
        private int carriedResults(MenuContent.Reading open) {
            String wanted = recipe.result().itemId();
            int total = 0;
            for (SlotSnapshot stack : open.playerSnapshots()) {
                if (!stack.isEmpty() && itemId(stack.stack()).equals(wanted)) total += stack.count();
            }
            return total;
        }

        // 这件东西是不是这条配方的原料：石切台拿料时只拿它。
        private boolean isIngredient(ItemStack stack) {
            return holder.value().getIngredients().stream().anyMatch(ingredient -> ingredient.test(stack));
        }

        // 摆料的确认条件：该有料的格子里真的出现了东西才算摆上。
        private MenuConfirmation ingredientsPlaced() {
            return (player, click) -> {
                Optional<MenuContent.Reading> reading = openReading();
                if (reading.isEmpty()) return MenuConfirmation.Outcome.PENDING;
                List<SlotSnapshot> container = reading.get().containerSnapshots();
                boolean placed = container.subList(1, container.size()).stream().anyMatch(stack -> !stack.isEmpty());
                return placed ? MenuConfirmation.Outcome.APPLIED : MenuConfirmation.Outcome.PENDING;
            };
        }

        // 产出格在容器侧的下标：合成第 0 格，石切台第 1 格。
        private int outputIndex() {
            return recipe.kind() == WorkstationRecipe.Kind.STONECUTTING ? 1 : 0;
        }

        private String workstationName() {
            return MenuRecipeRuns.workstationName(recipe.kind());
        }

        // 被生存需求打断：走到一半、点到一半的先停住；界面开着就关上（格子里的料原版会还回背包），
        // 回来重新走到跟前点开接着做。
        @Override
        public void pause() {
            boolean menuOpen = openReading().isPresent();
            if (visit != null) visit.pause();
            abandonMenu();
            if (menuOpen) closedByPause = true;
            if (stage == Stage.VISIT) dropVisit();
        }

        // 收尾：没走完的走到、没确认的点开一并收尾，开着的界面请游戏关上，不让它们悬着占着身体。
        @Override
        public void close() {
            if (visit != null) visit.close();
            abandonMenu();
        }

        private void abandonMenu() {
            MenuContent open = menus != null ? menus : visit != null ? visit.menus() : null;
            if (open != null) {
                open.current().filter(reading -> reading.channel().stillOpen())
                        .ifPresent(reading -> reading.channel().requestClose());
            }
        }

        // 点到一半、逐格摆到一半时不宜打断：等这一下的结果出来、这一轮摆完再停，鼠标上可能还拿着料。
        @Override
        public Interruptibility interruptibility() {
            // 手上有一笔搬运、或逐格摆到一半时不宜打断：鼠标上可能还拿着料。
            if (pending != null || filling != null || (run != null && !run.idle())) {
                return Interruptibility.UNSAFE_TO_STOP;
            }
            return Interruptibility.WORKING;
        }

        @Override
        public String describe() {
            return "在" + workstationName() + "上做 " + recipe.result().describe();
        }
    }

    // 这一格比点之前多了才算放进去。
    private static MenuConfirmation slotGrew(int slotId, int before) {
        return (player, click) -> player.player().containerMenu.getSlot(slotId).getItem().getCount() > before
                ? MenuConfirmation.Outcome.APPLIED : MenuConfirmation.Outcome.PENDING;
    }

    // 手上拿起了东西才算拿起。
    private static MenuConfirmation cursorFilled() {
        return (player, click) -> player.player().containerMenu.getCarried().isEmpty()
                ? MenuConfirmation.Outcome.PENDING : MenuConfirmation.Outcome.APPLIED;
    }

    // 手上空了才算放下。
    private static MenuConfirmation cursorEmptied() {
        return (player, click) -> player.player().containerMenu.getCarried().isEmpty()
                ? MenuConfirmation.Outcome.APPLIED : MenuConfirmation.Outcome.PENDING;
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    static String workstationName(WorkstationRecipe.Kind kind) {
        return kind.displayName();
    }

    /** 配方的设施种类对应的方块类型；摆台与记设施都用它，只在设施种类那一处记。 */
    public static String workstationBlockType(WorkstationRecipe.Kind kind) {
        return kind.blockType();
    }
}
