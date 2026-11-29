// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.baritone.ClearanceWhitelist;
import org.maiwithu.maicraft.behavior.navigation.baritone.NavigationHazards;

/**
 * 专用服务端环境下无 Baritone 类加载泄漏的回归测试：
 * 核对 {@link NavigationHazards}、{@link ClearanceWhitelist} 与 {@link BlockPassability}
 * 自身类字节码不直接引用 {@code baritone.Baritone}，且在无客户端实例环境下可安全调用。
 */
class ServerBaritoneIsolationTest {

    @BeforeAll
    static void bootRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 寻路危险与清障判断可脱离客户端安全调用且类字节码不直接引用Baritone() throws IOException {
        assertFalse(classBytesContain(NavigationHazards.class, "baritone/Baritone"),
                "NavigationHazards 本体字节码不应直接引用 baritone.Baritone，应隔离在惰性内部类中");
        assertFalse(classBytesContain(ClearanceWhitelist.class, "baritone/Baritone"),
                "ClearanceWhitelist 不应引用 baritone.Baritone");
        assertFalse(classBytesContain(BlockPassability.class, "baritone/Baritone"),
                "BlockPassability 不应引用 baritone.Baritone");

        // 静态查询在无 Baritone 初始化时安全工作。
        assertFalse(NavigationHazards.learned(Blocks.STONE.defaultBlockState()));
        assertTrue(ClearanceWhitelist.allows(Blocks.AIR.defaultBlockState()));
        assertFalse(BlockPassability.isHazard(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
        assertFalse(BlockPassability.avoidWalkingInto(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));

        // 即使在无客户端实例环境下调用 install，双端共享已学名单仍正常更新，不因 Baritone 不可用抛错。
        try {
            NavigationHazards.install(Set.of(Blocks.HONEY_BLOCK));
            assertTrue(NavigationHazards.learned(Blocks.HONEY_BLOCK.defaultBlockState()));
        } finally {
            NavigationHazards.install(Set.of());
        }
    }

    private static boolean classBytesContain(Class<?> type, String token) throws IOException {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("找不到类字节码资源：" + resource);
            }
            byte[] bytes = in.readAllBytes();
            String raw = new String(bytes, StandardCharsets.ISO_8859_1);
            return raw.contains(token);
        }
    }
}
