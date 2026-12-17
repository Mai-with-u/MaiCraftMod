// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * Ender IO（EnderIO）的联动入口。交给登记表：合金炉界面的布局证明与合金炉的机器类型
 * （投料、收产物、切模式点开界面，读数经服务端只读操作补）；服务端装了对应的读数时，
 * 声明 enderio.machine 只读操作供服务端一侧登记。每一下读写都经联动入口包一层：
 * 装的版本和编译时用的对不上时停用联动，不让游戏崩。
 */
public final class EnderIOCompat extends CompatModule {

    public static final String MOD_ID = "enderio";
    /** 单格合金炉权威只读操作名：与服务端登记的一致。 */
    public static final String MACHINE_OPERATION = EnderIODeviceReadings.OPERATION;
    /** 单格合金炉只读操作的版本号。 */
    public static final int MACHINE_OPERATION_VERSION = EnderIODeviceReadings.VERSION;

    private final EnderIOReads reads;
    /** 进世界时绑定的角色上下文来源：界面读写要用"眼下开着哪个界面"。 */
    private Supplier<PlayerContext> activeContext = () -> null;

    public EnderIOCompat(EnderIOReads reads) {
        super(MOD_ID, "EnderIO");
        this.reads = Objects.requireNonNull(reads, "reads");
    }

    @Override public void contribute(CompatRegistry registry) {
        // 合金炉界面的布局：机器侧五格（电容、输入三格、只出不进的输出），背包 36 格。
        registry.menuLayout(this, new AlloySmelterLayout());
        // 合金炉的机器类型：machine_run 对它备料、投料、等一个加工周期、收产物。
        registry.machineType(this, services -> {
            if (services != null) {
                activeContext = services.context();
            }
            EnderIODeviceReadings deviceReadings = new EnderIODeviceReadings(
                    services == null ? ServerReads.NONE : services.serverReads());
            return new AlloySmelterMachineType(AlloySmelterMachineCatalog.kinds().getFirst(),
                    this, deviceReadings, services);
        });
        // 客户端会问服务端要合金炉的权威读数：服务端装了联动时按同名操作登记回答。
        registry.serverRead(this, MACHINE_OPERATION, MACHINE_OPERATION_VERSION);
    }

    /** 这一格合金炉站外面能看到的：在不在干活与朝向；经联动入口包层，接口对不上时停用。 */
    public Optional<EnderIOReads.AlloySmelterView> alloySmelterAt(Level level, BlockPos at) {
        return call("读合金炉的方块状态", () -> reads.alloySmelterAt(level, at));
    }

    /** 眼下开着的合金炉界面：模式、进度与电容装没装；没开界面给空。 */
    public Optional<EnderIOReads.AlloySmelterMenuView> openAlloySmelterMenu() {
        Player player = currentPlayer();
        return call("读合金炉界面", () -> reads.openAlloySmelterMenu(player));
    }

    /** 把开着的合金炉界面切到指定模式，经菜单的同步通道回传；切没切成以读回为准。 */
    public boolean sendMode(String mode) {
        Player player = currentPlayer();
        return call("切换合金炉熔炼模式", () -> reads.sendMode(player, mode));
    }

    private Player currentPlayer() {
        PlayerContext context = activeContext.get();
        return context == null ? null : context.player();
    }
}
