// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 读通用机械（Mekanism）的模组读写接口（双端通用）：机器每一面的侧面配置（哪种介质、进还是出），管道往哪几面连着别的管道、
 * 往哪几面连着机器，手里配置器现在是什么模式；还有写操作：切换主手配置器模式、开关分拣器自动弹出与配置分拣规则。
 * 只用 Minecraft 与 Java 的类型；读写实现在 NeoForge 模块里。
 */
public interface MekanismReads {

    /** 这一格机器的侧面配置；不是能配侧面的 Mekanism 机器、没加载给空。 */
    Optional<SideConfig> sideConfig(Level level, BlockPos at);

    /** 这种方块是不是能配侧面的 Mekanism 机器。 */
    boolean configurable(BlockState state);

    /**
     * 不能配侧面的 Mekanism 机器（发电机这类）每种介质从哪几面进出：模组按朝向写死的那几面，例如发电机只从正面出电、
     * 太阳能发电机从底面出电。能配侧面的机器、管道、没加载、不是 Mekanism 的方块给空。
     */
    Optional<FixedSides> fixedSides(Level level, BlockPos at);

    /** 这一格管道的读数；不是 Mekanism 的管道（线缆、管道、导管）、没加载给空。 */
    Optional<Transmitter> transmitter(Level level, BlockPos at);

    /** 这件物品是配置器时它现在的模式（configurate_items、configurate_energy……）；不是配置器给空。 */
    Optional<String> configuratorMode(ItemStack stack);

    /** 把主手配置器的模式往后拨一格，和按一下换模式键一样；服务器改好后物品上的模式跟着变。 */
    void nextConfiguratorMode();

    /** 带角色上下文把主手配置器模式往后拨一格：服务端角色直接修改并同步，客户端发包请求服务端切换。 */
    default void nextConfiguratorMode(Player player) {
        nextConfiguratorMode();
    }

    /**
     * 此刻打开着的界面里，背后真是 Mekanism 机器物品格的那些格号（输入、输出、电池、附加格）；
     * 升级、配方显示这类虚拟格与只看不存的格不算。没打开界面或不是 Mekanism 的界面给空集。
     */
    Set<Integer> openMachineSlots();

    /** 指定机器实际打开的界面里接满桶的流体输入格号，看不到返回负数。 */
    default int fluidInputSlot(Player player, BlockPos at) { return -1; }

    /** 储罐单独交还空桶的格，读不到就不给格号。 */
    default int bucketOutputSlot(Player player, BlockPos at) { return -1; }

    /** 读取指定角色当前打开着的 Mekanism 机器界面里真实的机器物品格格号。 */
    default Set<Integer> openMachineSlots(Player player) {
        return openMachineSlots();
    }

    /**
     * 此刻打开着的界面是 at 这台机器的界面时，机器储罐里每种化学品（灌注物也是化学品）有多少；
     * 不是它的界面给空。储罐里的量只在开着界面时同步给客户端。
     */
    Optional<Map<String, Long>> openMachineChemicals(BlockPos at);

    /** 读取指定角色当前打开着的 at 机器界面里储罐装载的化学品数量。 */
    default Optional<Map<String, Long>> openMachineChemicals(Player player, BlockPos at) {
        return openMachineChemicals(at);
    }

    /**
     * 此刻打开着的界面是 at 这台机器的界面时，机器那一侧的格按角色分组读出的内容：
     * input 输入格、output 输出格、power 电池格、extra 附加格（发电机的燃料格是这一类）。
     * 界面上有这一类格就有一组，组里全空着列表为空——这说明这组格确实是空的，和"读不到"是两回事；
     * 没打开界面或不是这台机器的界面给空。只读界面此刻同步到的样子，界面关上后不再刷新。
     */
    Optional<Map<String, List<SlotContent>>> openMachineSlotContents(Player player, BlockPos at);

    /** 机器界面里的一叠东西：物品的注册 ID 与件数。 */
    record SlotContent(String itemId, int count) {

        public SlotContent {
            Objects.requireNonNull(itemId, "itemId");
        }
    }

    /**
     * 哪些物品能在机器的附加格里换成这种化学品、一件换多少：通用机械的化学品转化配方（煤换碳、红石换红石灌注物），
     * 读的是配方表。没有能换它的物品给空表。
     */
    List<Conversion> conversionsTo(String chemicalId);

    /** 从指定世界配方表读取能转化成该化学品的物品清单。 */
    default List<Conversion> conversionsTo(Level level, String chemicalId) {
        return conversionsTo(chemicalId);
    }

    /** 一样能换化学品的物品：物品 ID、一件换多少。 */
    record Conversion(String itemId, long amount) {
        public Conversion {
            Objects.requireNonNull(itemId, "itemId");
        }
    }

    /**
     * 此刻打开着的界面是 at 这台物流分拣器的界面时，界面同步过来的样子：没有规则对得上时往不往外送、每条规则；
     * 不是它的界面给空。分拣器的规则只在开着界面时同步给客户端。
     */
    Optional<SorterState> openSorter(BlockPos at);

    /** 读取指定角色当前打开着的 at 物流分拣器状态。 */
    default Optional<SorterState> openSorter(Player player, BlockPos at) {
        return openSorter(at);
    }

    /** 在打开着的 at 这台分拣器界面上按一下"没规则对得上时往外送"的开关（Mekanism 自己的界面交互包）。 */
    void toggleSorterAutoEject(BlockPos at);

    /** 带角色上下文切换分拣器的自动弹出开关：服务端角色校验距离与权限后直接改，客户端发界面交互包。 */
    default void toggleSorterAutoEject(Player player, BlockPos at) {
        toggleSorterAutoEject(at);
    }

    /**
     * 让打开着的 at 这台分拣器只认这一样物品：没有规则时新建一条精确的单物品规则，
     * 只有一条同物品规则时把它改成精确的（Mekanism 自己的新建、修改规则包）；别的情况什么都不发。
     */
    void setSorterItemRule(BlockPos at, String itemId);

    /** 带角色上下文配置分拣器的单物品精确过滤规则：服务端角色直接操作过滤器表，客户端发过滤规则包。 */
    default void setSorterItemRule(Player player, BlockPos at, String itemId) {
        setSorterItemRule(at, itemId);
    }

    /**
     * 在当前打开着的机器界面里向服务器开启侧面配置自动弹出状态同步追踪；
     * 纯服务端读取无需追踪。
     */
    default void startTrackSideConfig(Player player, BlockPos at) {
    }

    /** 关掉这台机器界面时停止侧面配置同步追踪，免得服务端容器继续留着已关闭窗口的追踪项。 */
    default void stopTrackSideConfig(Player player, BlockPos at) {
    }

    /**
     * 读取此刻打开着的机器界面同步过来的各介质自动弹出状态（介质 -> 是否自动弹出）；
     * 客户端尚未收到首帧追踪同步或界面未打开时给空。
     */
    default Optional<Map<String, Boolean>> openSideConfigEject(Player player, BlockPos at) {
        return Optional.empty();
    }

    /** 在打开着的机器界面上切换指定介质（item / fluid / chemical）的自动弹出开关。 */
    default void toggleAutoEject(BlockPos at, String medium) {
    }

    /** 带角色上下文切换指定介质的自动弹出开关：服务端校验距离与权限后直接改并落盘，客户端发包请求服务端切换。 */
    default void toggleAutoEject(Player player, BlockPos at, String medium) {
        toggleAutoEject(at, medium);
    }

    /** 分拣器界面里的样子：没规则对得上时往不往外送，每条规则按界面里的顺序。 */
    record SorterState(boolean autoEject, List<SorterRule> rules) {

        public SorterState {
            rules = List.copyOf(rules);
        }
    }

    /**
     * 一条规则：是不是单物品规则、认的物品（不是单物品规则为空串）、是不是精确的
     * （开着、不模糊匹配、不兼作默认、不按数量、不带颜色）。
     */
    record SorterRule(boolean itemRule, String itemId, boolean exact) {

        public SorterRule {
            Objects.requireNonNull(itemId, "itemId");
        }
    }

    /**
     * 一台机器的侧面配置。
     *
     * @param facing    机器朝向（侧面配置按相对朝向存，这里已经换成世界方向）
     * @param sides     每种介质（item、fluid、chemical、energy、heat）每个世界方向现在是什么（none、input、output……）
     * @param choices   每种介质能选哪几种
     * @param ejectable 支持自动弹出开关的介质集合（item、fluid、chemical 里这台机器允许自动弹出的那几种）
     * @param ejecting  已知每种支持介质当前是否开启自动弹出（服务端权威可读；客户端仅在追踪同步后才已知）
     */
    record SideConfig(Direction facing, Map<String, Map<Direction, String>> sides, Map<String, List<String>> choices,
            Set<String> ejectable, Map<String, Boolean> ejecting) {
        public SideConfig {
            Objects.requireNonNull(facing, "facing");
            sides = Map.copyOf(sides);
            choices = Map.copyOf(choices);
            ejectable = Set.copyOf(ejectable);
            ejecting = Map.copyOf(ejecting);
        }

        /** 不带自动弹出状态的兼容构造：适用于只测侧面方向配置的离线测试。 */
        public SideConfig(Direction facing, Map<String, Map<Direction, String>> sides,
                Map<String, List<String>> choices) {
            this(facing, sides, choices, Set.of(), Map.of());
        }
    }

    /**
     * 一台不能配侧面的机器的进出面。
     *
     * @param facing 机器朝向
     * @param sides  每种介质（item、fluid、chemical、energy）从哪几个世界方向进出；一面都没有的介质不列
     */
    record FixedSides(Direction facing, Map<String, Set<Direction>> sides) {
        public FixedSides {
            Objects.requireNonNull(facing, "facing");
            Map<String, Set<Direction>> copied = new HashMap<>();
            sides.forEach((medium, faces) -> copied.put(medium, Set.copyOf(faces)));
            sides = Map.copyOf(copied);
        }
    }

    /**
     * 一格管道。
     *
     * @param media     传的是什么（energy、fluid、item、chemical、heat，可以不止一种）
     * @param pipes     往哪几面连着别的管道
     * @param machines  往哪几面连着机器（能收能出的那一面）
     */
    record Transmitter(Set<String> media, Set<Direction> pipes, Set<Direction> machines) {
        public Transmitter {
            media = Set.copyOf(media);
            pipes = Set.copyOf(pipes);
            machines = Set.copyOf(machines);
        }
    }
}
