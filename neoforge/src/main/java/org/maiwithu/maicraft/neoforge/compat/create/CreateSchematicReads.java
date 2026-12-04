// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import com.simibubi.create.AllDataComponents;
import com.simibubi.create.content.schematics.cannon.ConfigureSchematicannonPacket;
import com.simibubi.create.content.schematics.cannon.SchematicannonBlockEntity;
import com.simibubi.create.content.schematics.packet.SchematicSyncPacket;
import com.simibubi.create.content.schematics.table.SchematicTableBlockEntity;
import com.simibubi.create.foundation.utility.CreatePaths;
import com.simibubi.create.infrastructure.config.AllConfigs;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.neoforged.fml.loading.FMLEnvironment;

import org.maiwithu.maicraft.compat.create.CreateSchematics;

/**
 * 读写机械动力蓝图桌与蓝图加农炮的读写实现：文件检查照蓝图桌规矩（schematics 目录下、gzip 魔数、
 * 不超过服务器的 maxTotalSchematicSize），开传仅在客户端经隔离类调上传器，摆蓝图与加农炮按钮经双端派发器处理，
 * 读数读方块实体的公开字段。只翻译，不判断。
 */
public final class CreateSchematicReads implements CreateSchematics {

    private static final int GZIP_HEADER_FIRST = 0x1F;
    private static final int GZIP_HEADER_SECOND = 0x8B;

    @Override public Optional<String> uploadProblem(String file) {
        Path base = CreatePaths.SCHEMATICS_DIR.normalize();
        Path path = base.resolve(file).normalize();
        if (!path.startsWith(base) || !file.endsWith(".nbt")) return Optional.of("蓝图文件要写 schematics 目录下的 .nbt 文件名");
        if (!Files.isRegularFile(path)) return Optional.of("schematics 目录下没有 " + file);
        if (!isGzipEncoded(path)) {
            return Optional.of(file + " 不是压缩过的结构文件：蓝图桌只收 gzip 压缩的 .nbt");
        }
        // 单人世界不限大小；连服务器或专用服务端照 Create 的上限（KB）。
        boolean singleplayer = FMLEnvironment.dist.isClient() && CreateClientOnly.hasSingleplayerServer();
        if (!singleplayer) {
            try {
                long limit = AllConfigs.server().schematics.maxTotalSchematicSize.get() * 1000L;
                if (Files.size(path) > limit) return Optional.of(file + " 超过服务器允许的蓝图大小 " + limit / 1000 + " KB");
            } catch (Exception unreadable) {
                // 读不到大小或配置时不拦，交给服务器判
            }
        }
        return Optional.empty();
    }

    @Override public void startUpload(String file) {
        startUpload(null, file);
    }

    // 蓝图上传器属于纯客户端分片发送组件：仅物理客户端且当前处于客户端侧时触发，专用服务端安全跳过。
    @Override public void startUpload(Player player, String file) {
        if (!FMLEnvironment.dist.isClient()) return;
        if (player != null && !player.level().isClientSide) return;
        CreateClientOnly.startNewUpload(file);
    }

    @Override public Optional<String> schematicFile(ItemStack stack) {
        if (!schematic(stack)) return Optional.empty();
        return Optional.ofNullable(stack.get(AllDataComponents.SCHEMATIC_FILE));
    }

    @Override public Optional<Placement> placement(ItemStack stack) {
        if (!schematic(stack) || !Boolean.TRUE.equals(stack.get(AllDataComponents.SCHEMATIC_DEPLOYED))) {
            return Optional.empty();
        }
        BlockPos anchor = stack.get(AllDataComponents.SCHEMATIC_ANCHOR);
        Rotation rotation = stack.getOrDefault(AllDataComponents.SCHEMATIC_ROTATION, Rotation.NONE);
        return anchor == null ? Optional.empty() : Optional.of(new Placement(anchor, degrees(rotation)));
    }

    @Override public void deploy(int slot, BlockPos anchor, int rotation) {
        deploy(null, slot, anchor, rotation);
    }

    @Override public void deploy(Player player, int slot, BlockPos anchor, int rotation) {
        CreatePackets.dispatch(player,
                new SchematicSyncPacket(slot, true, anchor, rotationOf(rotation), Mirror.NONE));
    }

    @Override public Optional<CannonReading> cannon(Level level, BlockPos at) {
        if (!(level.getBlockEntity(at) instanceof SchematicannonBlockEntity cannon)) return Optional.empty();
        Optional<String> missing = cannon.missingItem == null || cannon.missingItem.isEmpty() ? Optional.empty()
                : Optional.of(BuiltInRegistries.ITEM.getKey(cannon.missingItem.getItem()).toString());
        return Optional.of(new CannonReading(cannon.state == SchematicannonBlockEntity.State.RUNNING,
                cannon.state == SchematicannonBlockEntity.State.PAUSED,
                cannon.statusMsg == null ? "" : cannon.statusMsg, cannon.blocksPlaced, cannon.blocksToPlace,
                missing, cannon.remainingFuel));
    }

    @Override public void pressCannon(String button) {
        pressCannon(null, button);
    }

    @Override public void pressCannon(Player player, String button) {
        ConfigureSchematicannonPacket.Option option = switch (button) {
            case "play" -> ConfigureSchematicannonPacket.Option.PLAY;
            case "pause" -> ConfigureSchematicannonPacket.Option.PAUSE;
            default -> ConfigureSchematicannonPacket.Option.STOP;
        };
        CreatePackets.dispatch(player, new ConfigureSchematicannonPacket(option, true));
    }

    @Override public Optional<Float> uploading(Level level, BlockPos at) {
        if (!(level.getBlockEntity(at) instanceof SchematicTableBlockEntity table)) return Optional.empty();
        return table.isUploading ? Optional.of(table.uploadingProgress) : Optional.empty();
    }

    // 直接检查文件前两字节的 gzip 魔数（0x1F 0x8B），避免在服务端依赖客户端蓝图加载器。
    private static boolean isGzipEncoded(Path path) {
        try (InputStream input = Files.newInputStream(path)) {
            return input.read() == GZIP_HEADER_FIRST && input.read() == GZIP_HEADER_SECOND;
        } catch (IOException unreadable) {
            return false;
        }
    }

    // 写好的蓝图按注册 ID 认（Create 的物品表在 Registrate 里，读写实现不碰它）。
    private static boolean schematic(ItemStack stack) {
        return !stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals("create:schematic");
    }

    private static int degrees(Rotation rotation) {
        return switch (rotation) {
            case CLOCKWISE_90 -> 90;
            case CLOCKWISE_180 -> 180;
            case COUNTERCLOCKWISE_90 -> 270;
            default -> 0;
        };
    }

    private static Rotation rotationOf(int degrees) {
        return switch (degrees) {
            case 90 -> Rotation.CLOCKWISE_90;
            case 180 -> Rotation.CLOCKWISE_180;
            case 270 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }
}
