// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.mekanism;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import mekanism.api.RelativeSide;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalTank;
import mekanism.api.recipes.ItemStackToChemicalRecipe;
import mekanism.api.security.IBlockSecurityUtils;
import mekanism.common.block.attribute.Attribute;
import mekanism.common.block.attribute.AttributeSideConfig;
import mekanism.common.content.transporter.SorterFilter;
import mekanism.common.content.transporter.SorterItemStackFilter;
import mekanism.common.inventory.container.MekanismContainer;
import mekanism.common.inventory.container.slot.ContainerSlotType;
import mekanism.common.inventory.slot.FluidInventorySlot;
import mekanism.common.inventory.container.slot.IVirtualSlot;
import mekanism.common.inventory.container.slot.InventoryContainerSlot;
import mekanism.common.inventory.container.sync.ISyncableData;
import mekanism.common.inventory.container.sync.SyncableBoolean;
import mekanism.common.inventory.container.tile.MekanismTileContainer;
import mekanism.common.item.ItemConfigurator;
import mekanism.common.item.interfaces.IModeItem;
import mekanism.common.item.interfaces.IModeItem.DisplayChange;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.network.PacketUtils;
import mekanism.common.network.to_server.PacketGuiInteract;
import mekanism.common.network.to_server.PacketGuiInteract.GuiInteraction;
import mekanism.common.network.to_server.PacketModeChange;
import mekanism.common.network.to_server.configuration_update.PacketEjectConfiguration;
import mekanism.common.network.to_server.filter.PacketEditFilter;
import mekanism.common.network.to_server.filter.PacketNewFilter;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.tile.TileEntityFluidTank;
import mekanism.common.tile.TileEntityLogisticalSorter;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.interfaces.ISideConfiguration;
import mekanism.common.tile.transmitter.TileEntityTransmitter;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.compat.mekanism.MekanismReads;

/**
 * 通用机械的双端读写实现：侧面配置、固定进出面、管道连接与化学品转化配方均直接按 {@link Level} 读取；
 * 涉及角色当前打开界面与写操作（换配置器模式、开关分拣器自动弹出、修改分拣器过滤规则）时，
 * 服务端角色直接经 Mekanism 公开服务端 API 校验距离与权限后执行权威修改，客户端角色仍按原网络包发送。
 */
public final class MekanismClientReads implements MekanismReads {

    private final Supplier<Player> playerSupplier;
    private final Supplier<Level> levelSupplier;
    /** 记录已经发起过侧面配置同步追踪、且已收到至少一次服务端布尔同步的容器界面。 */
    private final Map<MekanismContainer, AtomicBoolean> trackedSideConfigs =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** 客户端默认构造：经惰性内部类取当前本地玩家与客户端世界，服务端模式不触发该内部类加载。 */
    public MekanismClientReads() {
        this(ClientOnly::player, ClientOnly::level);
    }

    /** 双端/服务端构造：由外部供给当前角色实体，世界从该角色读取，避免触碰任何客户端单例。 */
    public MekanismClientReads(Supplier<Player> playerSupplier) {
        this(playerSupplier, () -> {
            Player current = playerSupplier.get();
            return current == null ? null : current.level();
        });
    }

    /** 显式分别供给角色与世界的构造。 */
    public MekanismClientReads(Supplier<Player> playerSupplier, Supplier<Level> levelSupplier) {
        this.playerSupplier = Objects.requireNonNull(playerSupplier, "playerSupplier");
        this.levelSupplier = Objects.requireNonNull(levelSupplier, "levelSupplier");
    }

    @Override public Optional<SideConfig> sideConfig(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at) || !(level.getBlockEntity(at) instanceof ISideConfiguration machine)) {
            return Optional.empty();
        }
        Direction facing = machine.getDirection();
        Map<String, Map<Direction, String>> sides = new LinkedHashMap<>();
        Map<String, List<String>> choices = new LinkedHashMap<>();
        Set<String> ejectable = new LinkedHashSet<>();
        Map<String, Boolean> ejecting = new LinkedHashMap<>();
        boolean canReadEject = !level.isClientSide() || hasTrackedSideConfig(playerSupplier.get(), at);
        for (TransmissionType type : machine.getConfig().getTransmissions()) {
            ConfigInfo info = machine.getConfig().getConfig(type);
            if (info == null) continue;
            Map<Direction, String> perSide = new EnumMap<>(Direction.class);
            for (Direction side : Direction.values()) {
                DataType data = info.getDataType(RelativeSide.fromDirections(facing, side));
                perSide.put(side, data == null ? "none" : data.getSerializedName());
            }
            String medium = type.name().toLowerCase(Locale.ROOT);
            sides.put(medium, perSide);
            List<String> options = new ArrayList<>();
            for (DataType data : info.getSupportedDataTypes()) options.add(data.getSerializedName());
            choices.put(medium, options);
            if (info.canEject() && isEjectMedium(type)) {
                ejectable.add(medium);
                if (canReadEject) ejecting.put(medium, info.isEjecting());
            }
        }
        return Optional.of(new SideConfig(facing, sides, choices, ejectable, ejecting));
    }

    // 不能配侧面的机器（发电机）：按面问它的物品格、储罐、电量容器挂在哪几面，模组按朝向写死，双端方块实体上都有。
    @Override public Optional<FixedSides> fixedSides(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at) || !(level.getBlockEntity(at) instanceof TileEntityMekanism tile)
                || tile instanceof ISideConfiguration) {
            return Optional.empty();
        }
        Map<String, Set<Direction>> sides = new LinkedHashMap<>();
        for (Direction side : Direction.values()) {
            if (!tile.getEnergyContainers(side).isEmpty()) sides.computeIfAbsent("energy", key -> EnumSet.noneOf(Direction.class)).add(side);
            if (!tile.getInventorySlots(side).isEmpty()) sides.computeIfAbsent("item", key -> EnumSet.noneOf(Direction.class)).add(side);
            if (!tile.getFluidTanks(side).isEmpty()) sides.computeIfAbsent("fluid", key -> EnumSet.noneOf(Direction.class)).add(side);
            if (!tile.getChemicalTanks(side).isEmpty()) sides.computeIfAbsent("chemical", key -> EnumSet.noneOf(Direction.class)).add(side);
        }
        return Optional.of(new FixedSides(tile.getDirection(), sides));
    }

    @Override public boolean configurable(BlockState state) {
        return Attribute.has(state, AttributeSideConfig.class);
    }

    @Override public Optional<Transmitter> transmitter(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        BlockEntity entity = level.getBlockEntity(at);
        if (!(entity instanceof TileEntityTransmitter tile)) return Optional.empty();
        var transmitter = tile.getTransmitter();
        Set<String> media = new LinkedHashSet<>();
        for (TransmissionType type : transmitter.getSupportedTransmissionTypes()) {
            media.add(type.name().toLowerCase(Locale.ROOT));
        }
        return Optional.of(new Transmitter(media,
                sidesOf(transmitter.currentTransmitterConnections),
                sidesOf(transmitter.getAcceptorCache().currentAcceptorConnections)));
    }

    // Mekanism 用一个字节记六个方向：第几位是 1 就是那个方向连着。
    private static Set<Direction> sidesOf(byte bits) {
        Set<Direction> sides = EnumSet.noneOf(Direction.class);
        for (Direction side : Direction.values()) {
            if ((bits & (1 << side.ordinal())) != 0) sides.add(side);
        }
        return sides;
    }

    @Override public Optional<String> configuratorMode(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof ItemConfigurator configurator)) return Optional.empty();
        return Optional.of(configurator.getMode(stack).getSerializedName());
    }

    @Override public void nextConfiguratorMode() {
        nextConfiguratorMode(playerSupplier.get());
    }

    @Override public void nextConfiguratorMode(Player player) {
        // 服务端角色直接走 IModeItem 权威切换主手模式并同步背包物品；客户端仍发模式切换包。
        if (player instanceof ServerPlayer serverPlayer) {
            ItemStack stack = serverPlayer.getItemBySlot(EquipmentSlot.MAINHAND);
            if (!stack.isEmpty() && stack.getItem() instanceof IModeItem modeItem) {
                modeItem.changeMode(serverPlayer, stack, 1, DisplayChange.MAIN_HAND);
            }
            return;
        }
        PacketUtils.sendToServer(new PacketModeChange(EquipmentSlot.MAINHAND, false));
    }

    @Override public Set<Integer> openMachineSlots() {
        return openMachineSlots(playerSupplier.get());
    }

    // 打开着的界面里逐格看：背后是 Mekanism 机器物品格、又不是虚拟格、不是只看不存的格，才算真机器格。
    @Override public Set<Integer> openMachineSlots(Player player) {
        if (player == null) return Set.of();
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return Set.of();
        Set<Integer> found = new LinkedHashSet<>();
        for (int index = 0; index < menu.slots.size(); index++) {
            if (menu.slots.get(index) instanceof InventoryContainerSlot slot && !(slot instanceof IVirtualSlot)
                    && slot.getSlotType() != ContainerSlotType.IGNORED
                    && slot.getSlotType() != ContainerSlotType.VALIDITY) {
                found.add(index);
            }
        }
        return Set.copyOf(found);
    }

    // 升级用的虚拟格会排在机器物品格前面，只有这台机器实际用于输入流体的格子可以接桶。
    @Override public int fluidInputSlot(Player player, BlockPos at) {
        if (player == null || !(player.containerMenu instanceof MekanismTileContainer<?> menu)) return -1;
        TileEntityMekanism tile = menu.getTileEntity();
        if (tile == null || !tile.getBlockPos().equals(at)) return -1;
        for (int index : openMachineSlots(player)) {
            if (menu.slots.get(index) instanceof InventoryContainerSlot slot
                    && slot.getInventorySlot() instanceof FluidInventorySlot
                    // 储罐的流体格是附加格，只画了输入箭头。分离器明确登记为输入格。
                    && (tile instanceof TileEntityFluidTank || slot.getSlotType() == ContainerSlotType.INPUT)) {
                return index;
            }
        }
        return -1;
    }

    @Override public int bucketOutputSlot(Player player, BlockPos at) {
        // 只认眼前这台储罐的真实输出格，避开装备栏和升级格。
        if (player == null || !(player.containerMenu instanceof MekanismTileContainer<?> menu)
                || !(menu.getTileEntity() instanceof TileEntityFluidTank tank) || !tank.getBlockPos().equals(at)) return -1;
        for (int index : openMachineSlots(player)) {
            if (menu.slots.get(index) instanceof InventoryContainerSlot slot
                    && slot.getSlotType() == ContainerSlotType.OUTPUT) return index;
        }
        return -1;
    }

    @Override public Optional<Map<String, Long>> openMachineChemicals(BlockPos at) {
        return openMachineChemicals(playerSupplier.get(), at);
    }

    // 开着的是这台机器的界面才读：同种化学品的几个储罐合在一起算。
    @Override public Optional<Map<String, Long>> openMachineChemicals(Player player, BlockPos at) {
        if (player == null || !(player.containerMenu instanceof MekanismTileContainer<?> container)) {
            return Optional.empty();
        }
        TileEntityMekanism tile = container.getTileEntity();
        if (tile == null || !tile.getBlockPos().equals(at)) return Optional.empty();
        Map<String, Long> held = new LinkedHashMap<>();
        for (IChemicalTank tank : tile.getChemicalTanks(null)) {
            ChemicalStack stack = tank.getStack();
            if (!stack.isEmpty()) held.merge(stack.getChemicalHolder().getRegisteredName(), stack.getAmount(), Long::sum);
        }
        return Optional.of(held);
    }

    @Override public Optional<Map<String, List<SlotContent>>> openMachineSlotContents(Player player, BlockPos at) {
        if (player == null || !(player.containerMenu instanceof MekanismTileContainer<?> container)) {
            return Optional.empty();
        }
        TileEntityMekanism tile = container.getTileEntity();
        if (tile == null || !tile.getBlockPos().equals(at)) return Optional.empty();
        Map<String, List<SlotContent>> groups = new LinkedHashMap<>();
        for (int index = 0; index < container.slots.size(); index++) {
            if (!(container.slots.get(index) instanceof InventoryContainerSlot slot) || slot instanceof IVirtualSlot
                    || slot.getSlotType() == ContainerSlotType.IGNORED
                    || slot.getSlotType() == ContainerSlotType.VALIDITY) {
                continue;
            }
            String kind = switch (slot.getSlotType()) {
                case INPUT -> "input";
                case OUTPUT -> "output";
                case POWER -> "power";
                default -> "extra";
            };
            List<SlotContent> stacks = groups.computeIfAbsent(kind, key -> new ArrayList<>());
            ItemStack held = slot.getItem();
            if (!held.isEmpty()) {
                stacks.add(new SlotContent(BuiltInRegistries.ITEM.getKey(held.getItem()).toString(), held.getCount()));
            }
        }
        return Optional.of(groups);
    }

    @Override public List<Conversion> conversionsTo(String chemicalId) {
        return conversionsTo(levelSupplier.get(), chemicalId);
    }

    // 化学品转化配方从当前世界配方表读取：产出是这种化学品的，每样能放进去的物品按"一件换多少"列出来。
    @Override public List<Conversion> conversionsTo(Level level, String chemicalId) {
        if (level == null) return List.of();
        List<Conversion> found = new ArrayList<>();
        for (RecipeHolder<ItemStackToChemicalRecipe> holder
                : MekanismRecipeType.CHEMICAL_CONVERSION.getRecipeType().getRecipes(level)) {
            ItemStackToChemicalRecipe recipe = holder.value();
            for (ChemicalStack output : recipe.getOutputDefinition()) {
                if (output.isEmpty() || !output.getChemicalHolder().getRegisteredName().equals(chemicalId)) continue;
                for (ItemStack input : recipe.getInput().getRepresentations()) {
                    if (input.isEmpty()) continue;
                    found.add(new Conversion(BuiltInRegistries.ITEM.getKey(input.getItem()).toString(),
                            output.getAmount() / Math.max(1, input.getCount())));
                }
            }
        }
        return List.copyOf(found);
    }

    @Override public Optional<SorterState> openSorter(BlockPos at) {
        return openSorter(playerSupplier.get(), at);
    }

    // 开着的是这台分拣器的界面才读：逐条看是不是精确的单物品规则。
    @Override public Optional<SorterState> openSorter(Player player, BlockPos at) {
        return openSorterTile(player, at).map(sorter -> {
            List<SorterRule> rules = new ArrayList<>();
            for (SorterFilter<?> filter : sorter.getFilterManager().getFilters()) {
                if (filter instanceof SorterItemStackFilter item) {
                    ItemStack stack = item.getItemStack();
                    String id = stack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                    boolean exact = item.isEnabled() && !item.fuzzyMode && !item.allowDefault && !item.sizeMode
                            && item.color == null;
                    rules.add(new SorterRule(true, id, exact));
                } else {
                    rules.add(new SorterRule(false, "", false));
                }
            }
            return new SorterState(sorter.getAutoEject(), rules);
        });
    }

    @Override public void toggleSorterAutoEject(BlockPos at) {
        toggleSorterAutoEject(playerSupplier.get(), at);
    }

    @Override public void toggleSorterAutoEject(Player player, BlockPos at) {
        Optional<TileEntityLogisticalSorter> sorter = openSorterTile(player, at);
        if (sorter.isEmpty()) return;
        // 服务端角色校验交互距离与机器安全权限后直接切换自动弹出并落盘；客户端发界面交互包。
        if (player instanceof ServerPlayer serverPlayer) {
            if (canModifyOnServer(serverPlayer, at, sorter.get())) {
                sorter.get().toggleAutoEject();
            }
            return;
        }
        PacketUtils.sendToServer(new PacketGuiInteract(GuiInteraction.AUTO_EJECT_BUTTON, at));
    }

    @Override public void setSorterItemRule(BlockPos at, String itemId) {
        setSorterItemRule(playerSupplier.get(), at, itemId);
    }

    // 没有规则就新建一条精确的；只有一条同物品规则就把它改成精确的；别的样子不改，冲突由调用方先判。
    @Override public void setSorterItemRule(Player player, BlockPos at, String itemId) {
        Optional<TileEntityLogisticalSorter> sorter = openSorterTile(player, at);
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (sorter.isEmpty() || id == null) return;
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(id);
        if (item.isEmpty()) return;
        SorterItemStackFilter wanted = new SorterItemStackFilter();
        wanted.setItemStack(new ItemStack(item.get()));
        List<SorterFilter<?>> filters = new ArrayList<>(sorter.get().getFilterManager().getFilters());
        if (player instanceof ServerPlayer serverPlayer) {
            if (!canModifyOnServer(serverPlayer, at, sorter.get())) return;
            if (filters.isEmpty()) {
                sorter.get().getFilterManager().tryAddFilter(wanted, true);
            } else if (filters.size() == 1 && filters.getFirst() instanceof SorterItemStackFilter old
                    && old.getItemStack().is(item.get())) {
                sorter.get().getFilterManager().tryEditFilter(old, wanted);
            }
            return;
        }
        if (filters.isEmpty()) {
            PacketUtils.sendToServer(new PacketNewFilter(at, wanted));
        } else if (filters.size() == 1 && filters.getFirst() instanceof SorterItemStackFilter old
                && old.getItemStack().is(item.get())) {
            PacketUtils.sendToServer(new PacketEditFilter<>(at, old, wanted));
        }
    }

    @Override public void startTrackSideConfig(Player player, BlockPos at) {
        if (player == null || player instanceof ServerPlayer) return;
        MekanismTileContainer<?> container = openSideConfigContainer(player, at);
        if (container == null || trackedSideConfigs.containsKey(container)) return;
        TileEntityMekanism tile = container.getTileEntity();
        if (!(tile instanceof ISideConfiguration sideConfig)) return;
        // Mekanism 更新包默认不同步 isEjecting，仅在打开界面后请求侧面配置追踪才通过容器同步项收到服务器布尔值。
        AtomicBoolean synced = new AtomicBoolean(sideConfig.getConfig().getTransmissions().isEmpty());
        trackedSideConfigs.put(container, synced);
        container.startTracking(MekanismContainer.SIDE_CONFIG_WINDOW, () -> {
            List<ISyncableData> list = new ArrayList<>();
            for (TransmissionType transmission : sideConfig.getConfig().getTransmissions()) {
                ConfigInfo info = sideConfig.getConfig().getConfig(transmission);
                list.add(SyncableBoolean.create(info::isEjecting, value -> {
                    info.setEjecting(value);
                    synced.set(true);
                }));
            }
            return list;
        });
        PacketUtils.sendToServer(new PacketGuiInteract(GuiInteraction.CONTAINER_TRACK_SIDE_CONFIG, tile,
                MekanismContainer.SIDE_CONFIG_WINDOW));
    }

    @Override public void stopTrackSideConfig(Player player, BlockPos at) {
        if (player == null || player instanceof ServerPlayer) return;
        MekanismTileContainer<?> container = openSideConfigContainer(player, at);
        if (container == null || trackedSideConfigs.remove(container) == null) return;
        TileEntityMekanism tile = container.getTileEntity();
        PacketUtils.sendToServer(new PacketGuiInteract(GuiInteraction.CONTAINER_STOP_TRACKING, tile,
                MekanismContainer.SIDE_CONFIG_WINDOW));
        container.stopTracking(MekanismContainer.SIDE_CONFIG_WINDOW);
    }

    @Override public Optional<Map<String, Boolean>> openSideConfigEject(Player player, BlockPos at) {
        MekanismTileContainer<?> container = openSideConfigContainer(player, at);
        if (container == null || !(container.getTileEntity() instanceof ISideConfiguration sideConfig)) {
            return Optional.empty();
        }
        if (!(player instanceof ServerPlayer)) {
            AtomicBoolean synced = trackedSideConfigs.get(container);
            if (synced == null || !synced.get()) return Optional.empty();
        }
        Map<String, Boolean> ejects = new LinkedHashMap<>();
        for (TransmissionType type : sideConfig.getConfig().getTransmissions()) {
            ConfigInfo info = sideConfig.getConfig().getConfig(type);
            if (info != null && info.canEject() && isEjectMedium(type)) {
                ejects.put(type.name().toLowerCase(Locale.ROOT), info.isEjecting());
            }
        }
        return Optional.of(Map.copyOf(ejects));
    }

    @Override public void toggleAutoEject(BlockPos at, String medium) {
        toggleAutoEject(playerSupplier.get(), at, medium);
    }

    @Override public void toggleAutoEject(Player player, BlockPos at, String medium) {
        TransmissionType type = parseEjectTransmission(medium);
        if (player == null || type == null) return;
        if (player instanceof ServerPlayer serverPlayer) {
            Level level = serverPlayer.level();
            if (!level.isLoaded(at)) return;
            BlockEntity entity = level.getBlockEntity(at);
            if (!(entity instanceof TileEntityMekanism tile) || !(entity instanceof ISideConfiguration sideConfig)) {
                return;
            }
            if (!canModifyOnServer(serverPlayer, at, tile)) return;
            ConfigInfo info = sideConfig.getConfig().getConfig(type);
            if (info != null && info.canEject()) {
                info.setEjecting(!info.isEjecting());
                tile.markForSave();
            }
            return;
        }
        MekanismTileContainer<?> container = openSideConfigContainer(player, at);
        if (container == null || !(container.getTileEntity() instanceof ISideConfiguration sideConfig)) return;
        ConfigInfo info = sideConfig.getConfig().getConfig(type);
        if (info == null || !info.canEject()) return;
        PacketUtils.sendToServer(new PacketEjectConfiguration(at, type));
    }

    private boolean hasTrackedSideConfig(Player player, BlockPos at) {
        MekanismTileContainer<?> container = openSideConfigContainer(player, at);
        if (container == null) return false;
        AtomicBoolean synced = trackedSideConfigs.get(container);
        return synced != null && synced.get();
    }

    private static MekanismTileContainer<?> openSideConfigContainer(Player player, BlockPos at) {
        if (player == null || !(player.containerMenu instanceof MekanismTileContainer<?> container)) return null;
        TileEntityMekanism tile = container.getTileEntity();
        return tile instanceof ISideConfiguration && tile.getBlockPos().equals(at) ? container : null;
    }

    private static boolean isEjectMedium(TransmissionType type) {
        return type == TransmissionType.ITEM || type == TransmissionType.FLUID || type == TransmissionType.CHEMICAL;
    }

    private static TransmissionType parseEjectTransmission(String medium) {
        if (medium == null) return null;
        return switch (medium.toLowerCase(Locale.ROOT)) {
            case "item" -> TransmissionType.ITEM;
            case "fluid" -> TransmissionType.FLUID;
            case "chemical" -> TransmissionType.CHEMICAL;
            default -> null;
        };
    }

    // 服务端权威修改前复核角色交互距离与通用机械安全权限，避免越距或越权改动他人机器。
    private static boolean canModifyOnServer(ServerPlayer player, BlockPos at, TileEntityMekanism tile) {
        return player.canInteractWithBlock(at, 1.0)
                && IBlockSecurityUtils.INSTANCE.canAccess(player, player.level(), at, tile);
    }

    private static Optional<TileEntityLogisticalSorter> openSorterTile(Player player, BlockPos at) {
        if (player == null || !(player.containerMenu instanceof MekanismTileContainer<?> container)) {
            return Optional.empty();
        }
        return container.getTileEntity() instanceof TileEntityLogisticalSorter sorter && sorter.getBlockPos().equals(at)
                ? Optional.of(sorter) : Optional.empty();
    }

    /** 隔离客户端单例访问的惰性内部类：纯服务端环境不加载该内部类。 */
    private static final class ClientOnly {
        private static Player player() {
            return Minecraft.getInstance().player;
        }

        private static Level level() {
            return Minecraft.getInstance().level;
        }
    }
}
