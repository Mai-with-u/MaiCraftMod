// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.bootstrap.AbilityCatalog;
import org.maiwithu.maicraft.bootstrap.OfflineCatalog;
import org.maiwithu.maicraft.bootstrap.SurvivalWiring;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 双端拿东西对照测试：客户端模式与纯服务端模式各自走一遍启动登记，
 * 两种执行端建出的拿东西能力必须登记同一批来源途径、按同一顺序——
 * 共用的创建代码少接一条来源、或某个执行端漏注入一份现场服务，这里立刻报出来。
 */
class AcquisitionWiringParityTest {

    /** 玩家行为层自带的来源途径：联动模组的途径离线一份没有，不进这份清单。 */
    private static final Set<String> BUILT_IN_VIAS = Set.of(
            "pickup", "container", "craft", "smelt", "smith", "mine", "harvest", "trade", "hunt", "reclaim");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootMinecraft() {
        // 拿东西的能力说明要查物品注册表，先完成原版注册表引导，单独跑这个类也一样。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 客户端与纯服务端登记的拿东西来源途径一致且齐全() throws Exception {
        // 客户端模式：离线清单走 AbilityCatalog 的现场服务注入，登记全部能力。
        var deps = OfflineCatalog.deps(tempDir);
        AbilityRegistry clientRegistry = AbilityCatalog.create(deps);
        List<String> clientVias = viaChoices(module(clientRegistry.find("maicraft:obtain"), "客户端清单没登记 obtain"));
        // 纯服务端模式：同一份共用创建代码，现场服务换成服务端注入；未装联动模组即可对照。
        AbilityRegistry serverRegistry = AbilityRegistry.forServer(new TaskFactories(), mod -> false);
        try (ServerBotAbilitiesTest.TestFixture fixture =
                     ServerBotAbilitiesTest.buildTestFixture(tempDir,
                             new DocumentStore(tempDir.resolve("parity-" + DocumentStore.FILE_NAME)),
                             new SurvivalWiring())) {
            ServerBotAbilities.registerAll(serverRegistry, fixture.parts(), null);
            assertTrue(fixture.parts().experience().collector().enabled(), "纯服务端启动登记必须接上扩展动作经验收集");
            List<String> serverVias = viaChoices(module(serverRegistry.find("maicraft:obtain"), "纯服务端清单没登记 obtain"));
            // 同一批输入下两种执行端的来源集合与顺序必须逐项一致。
            assertEquals(clientVias, serverVias);
            // 途径清单本身也要齐全：少一条就是来源清单漏接，两边一起漏时上面的相等断言发现不了。
            assertTrue(clientVias.containsAll(BUILT_IN_VIAS), "自带途径缺了：" + clientVias);
        }
    }

    private static AbilityModule module(Optional<AbilityModule> found, String message) {
        return found.orElseThrow(() -> new AssertionError(message));
    }

    /** 从能力说明里取 via 参数的可选值：它就是登记的来源自报途径，按来源顺序去重。 */
    private static List<String> viaChoices(AbilityModule obtain) {
        for (ParamSpec param : obtain.spec().paramSpecs().all()) {
            if ("via".equals(param.name())) {
                return param.choices();
            }
        }
        throw new AssertionError("obtain 能力说明里没有 via 参数");
    }
}
