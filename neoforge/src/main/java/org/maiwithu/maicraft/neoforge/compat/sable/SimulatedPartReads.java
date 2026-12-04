// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.sable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.simibubi.create.content.redstone.link.LinkBehaviour;
import com.simibubi.create.content.redstone.link.RedstoneLinkBlock;
import com.simibubi.create.content.redstone.link.RedstoneLinkNetworkHandler;
import com.simibubi.create.content.redstone.link.controller.LecternControllerBlockEntity;
import com.simibubi.create.content.redstone.link.controller.LinkedControllerClientHandler;
import com.simibubi.create.content.redstone.link.controller.LinkedControllerInputPacket;
import com.simibubi.create.content.redstone.link.controller.LinkedControllerItem;
import com.simibubi.create.content.redstone.link.controller.LinkedControllerStopLecternPacket;
import com.simibubi.create.content.contraptions.glue.SuperGlueEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.ValueSettingsPacket;
import dev.simulated_team.simulated.content.entities.honey_glue.HoneyGlueEntity;
import dev.simulated_team.simulated.content.blocks.redstone.linked_typewriter.LinkedTypewriterBlockEntity;
import dev.simulated_team.simulated.content.blocks.redstone.linked_typewriter.LinkedTypewriterEntries;
import dev.simulated_team.simulated.content.blocks.steering_wheel.SteeringWheelBlock;
import dev.simulated_team.simulated.content.blocks.steering_wheel.SteeringWheelBlockEntity;
import dev.simulated_team.simulated.content.blocks.throttle_lever.ThrottleLeverBlock;
import dev.simulated_team.simulated.content.blocks.throttle_lever.ThrottleLeverBlockEntity;
import dev.simulated_team.simulated.network.packets.AssemblePacket;
import dev.simulated_team.simulated.network.packets.SteeringWheelPacket;
import dev.simulated_team.simulated.network.packets.ThrottleLeverSignalPacket;
import dev.simulated_team.simulated.network.packets.honey_glue.HoneyGlueSpawnPacket;
import dev.simulated_team.simulated.network.packets.linked_typewriter.TypewriterDisconnectUser;
import dev.simulated_team.simulated.network.packets.linked_typewriter.TypewriterKeyInteractionPacket;
import dev.simulated_team.simulated.network.packets.linked_typewriter.TypewriterKeySavePacket;
import net.createmod.catnip.data.Couple;
import net.createmod.catnip.platform.CatnipServices;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import org.maiwithu.maicraft.compat.sable.SimulatedParts;

/**
 * Simulated 载具部件的读写实现：拉物理组装器的杆发 Simulated 自己的组装包（和玩家把杆拉到底松手时发的一样）；
 * 无线红石打字机读结构地块里的方块实体（绑了哪些键、谁在用），按键、松键、交还发它自己的包——
 * 和真人接管无线红石打字机后按键盘、按 Esc 时发的一样。只翻译，不判断。
 */
public final class SimulatedPartReads implements SimulatedParts {

    // 胶都是实体，客户端看得到：强力胶的框是它的包围盒，蜂蜜胶的框同步到客户端后也是包围盒。
    @Override public List<AABB> glueBoxes(ClientLevel level, AABB area) {
        List<AABB> boxes = new ArrayList<>(honeyGlueBoxes(level, area));
        level.getEntitiesOfClass(SuperGlueEntity.class, area).forEach(glue -> boxes.add(glue.getBoundingBox()));
        return boxes;
    }

    @Override public List<AABB> honeyGlueBoxes(ClientLevel level, AABB area) {
        return level.getEntitiesOfClass(HoneyGlueEntity.class, area).stream().map(HoneyGlueEntity::getBoundingBox).toList();
    }

    // 玩家点完蜂蜜胶的两个角时，客户端发的就是这一包（HoneyGlueClientHandler.selectPos）。
    @Override public void honeyGlue(BlockPos from, BlockPos to) {
        PacketDistributor.sendToServer(new HoneyGlueSpawnPacket(from, to));
    }

    @Override public void pullAssembler(BlockPos at) {
        PacketDistributor.sendToServer(new AssemblePacket(at));
    }

    @Override public Set<Integer> typewriterKeys(ClientLevel level, String structureId, BlockPos local) {
        LinkedTypewriterBlockEntity typewriter = typewriter(level, structureId, local);
        return typewriter == null ? null : Set.copyOf(typewriter.getTypewriterEntries().getKeyMap().keySet());
    }

    @Override public List<KeyLink> typewriterLinks(ClientLevel level, String structureId, BlockPos local,
            List<BlockPos> receivers) {
        LinkedTypewriterBlockEntity typewriter = typewriter(level, structureId, local);
        if (typewriter == null) return null;
        Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening = listeningReceivers(level, structureId, receivers);
        List<KeyLink> links = new ArrayList<>();
        for (Map.Entry<Integer, LinkedTypewriterEntries.KeyboardEntry> entry
                : typewriter.getTypewriterEntries().getKeyMap().entrySet()) {
            Couple<RedstoneLinkNetworkHandler.Frequency> key = entry.getValue().getNetworkKey();
            links.add(new KeyLink(entry.getKey(), id(key.getFirst()), id(key.getSecond()), matching(listening, key)));
        }
        return links;
    }

    @Override public Integer throttleState(ClientLevel level, String structureId, BlockPos local) {
        ThrottleLeverBlockEntity lever = throttle(level, structureId, local);
        return lever == null ? null : lever.getState();
    }

    @Override public void throttleSet(ClientLevel level, String structureId, BlockPos local, int outputSignal) {
        // 服务端不做范围钳制，并且按 INVERTED 把收到的值翻转后写进 state；客户端先钳制到 0～15 再按反转属性换算后发包。
        int clamped = Math.max(0, Math.min(15, outputSignal));
        BlockState state = blockState(level, structureId, local);
        boolean inverted = state != null && state.hasProperty(ThrottleLeverBlock.INVERTED)
                && state.getValue(ThrottleLeverBlock.INVERTED);
        int packetSignal = inverted ? 15 - clamped : clamped;
        PacketDistributor.sendToServer(new ThrottleLeverSignalPacket(local, packetSignal));
    }

    @Override public LinkMatch redstoneLinkReceivers(ClientLevel level, String structureId, BlockPos transmitter,
            List<BlockPos> receivers) {
        // 只有切在发射模式（RECEIVER 为 false）的机械动力红石链路才会把拉杆红石信号发往同频收端。
        BlockState state = blockState(level, structureId, transmitter);
        if (state == null || !(state.getBlock() instanceof RedstoneLinkBlock)) return null;
        if (!state.hasProperty(RedstoneLinkBlock.RECEIVER) || state.getValue(RedstoneLinkBlock.RECEIVER)) return null;
        BlockEntity entity = blockEntity(level, structureId, transmitter);
        LinkBehaviour link = entity == null ? null : BlockEntityBehaviour.get(entity, LinkBehaviour.TYPE);
        if (link == null) return null;
        Couple<RedstoneLinkNetworkHandler.Frequency> key = link.getNetworkKey();
        Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening = listeningReceivers(level, structureId, receivers);
        return new LinkMatch(id(key.getFirst()), id(key.getSecond()), matching(listening, key));
    }

    // 收端候选各自听哪一对频率：机械动力的链路切到发送的不算收端。
    private static Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listeningReceivers(
            ClientLevel level, String structureId, List<BlockPos> receivers) {
        Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening = new LinkedHashMap<>();
        for (BlockPos at : receivers) {
            LevelChunk chunk = SableStructureReads.plotChunk(level, structureId, at);
            BlockEntity entity = chunk == null ? null : chunk.getBlockEntity(at);
            LinkBehaviour link = entity == null ? null : BlockEntityBehaviour.get(entity, LinkBehaviour.TYPE);
            if (link == null) continue;
            BlockState state = chunk.getBlockState(at);
            if (state.hasProperty(RedstoneLinkBlock.RECEIVER) && !state.getValue(RedstoneLinkBlock.RECEIVER)) continue;
            listening.put(at.immutable(), link.getNetworkKey());
        }
        return listening;
    }

    private static List<BlockPos> matching(Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening,
            Couple<RedstoneLinkNetworkHandler.Frequency> key) {
        return listening.entrySet().stream()
                .filter(heard -> heard.getValue().getFirst().equals(key.getFirst())
                        && heard.getValue().getSecond().equals(key.getSecond()))
                .map(Map.Entry::getKey).toList();
    }

    @Override public Map<Integer, List<String>> typewriterBindings(ClientLevel level, String structureId, BlockPos local) {
        LinkedTypewriterBlockEntity typewriter = typewriter(level, structureId, local);
        if (typewriter == null) return null;
        Map<Integer, List<String>> bindings = new LinkedHashMap<>();
        for (Map.Entry<Integer, LinkedTypewriterEntries.KeyboardEntry> entry
                : typewriter.getTypewriterEntries().getKeyMap().entrySet()) {
            Couple<RedstoneLinkNetworkHandler.Frequency> key = entry.getValue().getNetworkKey();
            bindings.put(entry.getKey(), List.of(id(key.getFirst()), id(key.getSecond())));
        }
        return bindings;
    }

    @Override public void typewriterBind(ClientLevel level, String structureId, BlockPos local,
            Map<Integer, List<String>> bindings) {
        // 整张表一起存：和绑键界面保存时一样，服务端先清空再换上这一张。
        Map<Integer, LinkedTypewriterEntries.KeyboardEntry> entries = new HashMap<>();
        for (Map.Entry<Integer, List<String>> binding : bindings.entrySet()) {
            entries.put(binding.getKey(), LinkedTypewriterEntries.KeyboardEntry.createFromCodec(stack(binding.getValue().get(0)),
                    stack(binding.getValue().get(1)), binding.getKey()));
        }
        PacketDistributor.sendToServer(new TypewriterKeySavePacket(entries, local, entries.isEmpty()));
    }

    private static ItemStack stack(String itemId) {
        ResourceLocation key = ResourceLocation.tryParse(itemId);
        return key == null ? ItemStack.EMPTY : new ItemStack(BuiltInRegistries.ITEM.get(key));
    }

    @Override public boolean typewriterUsedBy(ClientLevel level, String structureId, BlockPos local, UUID player) {
        LinkedTypewriterBlockEntity typewriter = typewriter(level, structureId, local);
        return typewriter != null && typewriter.checkUser(player);
    }

    @Override public void typewriterKey(BlockPos local, int key, boolean press) {
        // 真人按键时扫描码只给本地按键映射用，服务器按键码找频率；这里给 0。
        PacketDistributor.sendToServer(new TypewriterKeyInteractionPacket(local, key, 0,
                press ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE));
    }

    @Override public void typewriterDisconnect(ClientLevel level, String structureId, BlockPos local) {
        // 和按 Esc 一样：客户端先放下（不再拦本机的按键），再告诉服务器断开。
        LinkedTypewriterBlockEntity typewriter = typewriter(level, structureId, local);
        if (typewriter != null) typewriter.disconnectUser();
        PacketDistributor.sendToServer(new TypewriterDisconnectUser(local));
    }

    private static String id(RedstoneLinkNetworkHandler.Frequency frequency) {
        return BuiltInRegistries.ITEM.getKey(frequency.getStack().getItem()).toString();
    }

    // 结构上的读地块里那一块；在世界里（还没组装）直接读那一格。
    private static LinkedTypewriterBlockEntity typewriter(ClientLevel level, String structureId, BlockPos local) {
        return blockEntity(level, structureId, local) instanceof LinkedTypewriterBlockEntity typewriter
                ? typewriter : null;
    }

    @Override public WheelState steeringWheelState(ClientLevel level, String structureId, BlockPos local) {
        SteeringWheelBlockEntity wheel = steeringWheel(level, structureId, local);
        BlockState state = blockState(level, structureId, local);
        if (wheel == null || state == null || wheel.angleInput == null) return null;
        Direction facing = state.hasProperty(SteeringWheelBlock.FACING)
                ? state.getValue(SteeringWheelBlock.FACING) : Direction.NORTH;
        boolean onFloor = !state.hasProperty(SteeringWheelBlock.ON_FLOOR)
                || state.getValue(SteeringWheelBlock.ON_FLOOR);
        return new WheelState(wheel.targetAngleToUpdate, wheel.getAngle(), wheel.angleInput.getValue(),
                wheel.held, facing, onFloor);
    }

    @Override public void steeringWheelSet(ClientLevel level, String structureId, BlockPos local,
            float targetAngle, boolean shouldStop) {
        // 发包前按当前角度上限钳制目标角；shouldStop 为真时服务端停在目标角并释放握持，为假时保持握持。
        SteeringWheelBlockEntity wheel = steeringWheel(level, structureId, local);
        float limit = wheel != null && wheel.angleInput != null ? wheel.angleInput.getValue() : 360f;
        float clamped = Math.max(-limit, Math.min(limit, targetAngle));
        PacketDistributor.sendToServer(new SteeringWheelPacket(shouldStop, clamped, local));
    }

    @Override public void steeringWheelLimit(ClientLevel level, String structureId, BlockPos local, int limit) {
        // 舵轮角度上限挂在机械动力的 ScrollValueBehaviour 上，地面和 Sable 结构上都通过 ValueSettingsPacket 修改。
        SteeringWheelBlockEntity wheel = steeringWheel(level, structureId, local);
        BlockState state = blockState(level, structureId, local);
        if (wheel == null || state == null || wheel.angleInput == null) return;
        int clamped = Math.max(1, Math.min(360, limit));
        boolean onFloor = !state.hasProperty(SteeringWheelBlock.ON_FLOOR)
                || state.getValue(SteeringWheelBlock.ON_FLOOR);
        Direction side = onFloor ? Direction.UP : Direction.DOWN;
        CatnipServices.NETWORK.sendToServer(
                new ValueSettingsPacket(local, 0, clamped, null, null, side, false, wheel.angleInput.netId()));
    }

    @Override public List<KeyLink> lecternLinks(ClientLevel level, String structureId, BlockPos local,
            List<BlockPos> receivers) {
        LecternControllerBlockEntity lectern = lectern(level, structureId, local);
        if (lectern == null) return null;
        ItemStack controller = lectern.getController();
        Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening = listeningReceivers(level, structureId, receivers);
        List<KeyLink> links = new ArrayList<>();
        for (int button = 0; button < 6; button++) {
            Couple<RedstoneLinkNetworkHandler.Frequency> key = LinkedControllerItem.toFrequency(controller, button);
            if (isEmptyFrequency(key)) continue;
            links.add(new KeyLink(button, id(key.getFirst()), id(key.getSecond()), matching(listening, key)));
        }
        return links;
    }

    @Override public Optional<RemoteMatch> matchingRemote(ClientLevel level, String structureId, Player player,
            List<BlockPos> receivers, Set<String> extraFrequencies) {
        if (player == null) return Optional.empty();
        Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening = listeningReceivers(level, structureId, receivers);
        Set<String> extra = extraFrequencies == null ? Set.of() : extraFrequencies;
        int selected = player.getInventory().selected;
        boolean mainIsController = !player.getMainHandItem().isEmpty()
                && player.getMainHandItem().getItem() instanceof LinkedControllerItem;
        // 严格按主手 -> 副手 -> 快捷栏与背包扫描每把遥控器，独立统计命中键数后只选最佳单把，绝不跨把拼键。
        List<RemoteCandidate> candidates = new ArrayList<>();
        collectRemoteCandidate(selected, player.getMainHandItem(), listening, extra, candidates);
        collectRemoteCandidate(OFFHAND_SLOT, player.getOffhandItem(), listening, extra, candidates);
        for (int slot = 0; slot < player.getInventory().items.size(); slot++) {
            if (slot == selected) continue;
            collectRemoteCandidate(slot, player.getInventory().items.get(slot), listening, extra, candidates);
        }
        return SimulatedParts.selectBestRemote(selected, mainIsController, candidates);
    }

    @Override public List<KeyLink> linkedControllerLinks(ClientLevel level, String structureId, Player player,
            List<BlockPos> receivers, Set<String> extraFrequencies) {
        return matchingRemote(level, structureId, player, receivers, extraFrequencies)
                .map(RemoteMatch::links).orElse(List.of());
    }

    private static void collectRemoteCandidate(int slot, ItemStack stack,
            Map<BlockPos, Couple<RedstoneLinkNetworkHandler.Frequency>> listening,
            Set<String> extra, List<RemoteCandidate> into) {
        if (stack.isEmpty() || !(stack.getItem() instanceof LinkedControllerItem)) return;
        List<KeyLink> links = new ArrayList<>();
        for (int button = 0; button < 6; button++) {
            Couple<RedstoneLinkNetworkHandler.Frequency> key = LinkedControllerItem.toFrequency(stack, button);
            if (isEmptyFrequency(key)) continue;
            String first = id(key.getFirst());
            String second = id(key.getSecond());
            List<BlockPos> matched = matching(listening, key);
            if (!matched.isEmpty() || extra.contains(first + " + " + second)) {
                links.add(new KeyLink(button, first, second, matched));
            }
        }
        if (!links.isEmpty()) into.add(new RemoteCandidate(slot, links));
    }

    @Override public boolean lecternUsedBy(ClientLevel level, String structureId, BlockPos local, Player player) {
        if (player == null) return false;
        LecternControllerBlockEntity lectern = lectern(level, structureId, local);
        return lectern != null && lectern.isUsedBy(player);
    }

    @Override public boolean lecternHasUser(ClientLevel level, String structureId, BlockPos local) {
        LecternControllerBlockEntity lectern = lectern(level, structureId, local);
        return lectern != null && lectern.hasUser();
    }

    @Override public void lecternKey(BlockPos local, Collection<Integer> buttons, boolean press) {
        if (buttons == null || buttons.isEmpty()) return;
        CatnipServices.NETWORK.sendToServer(new LinkedControllerInputPacket(buttons, press, local));
    }

    @Override public void remoteKey(Collection<Integer> buttons, boolean press) {
        if (buttons == null || buttons.isEmpty()) return;
        CatnipServices.NETWORK.sendToServer(new LinkedControllerInputPacket(buttons, press));
    }

    @Override public void lecternStop(ClientLevel level, String structureId, BlockPos local, Player player) {
        // 客户端正处于讲台控制态时，deactivateInLectern() 内部 onReset() 会发送停止包并清理本地状态，不得重复乱发；
        // 仅当客户端已退出讲台态但方块实体仍显示由本机占用时，补发一次停止包确保服务端解除占用。
        if (LinkedControllerClientHandler.inLectern()) {
            LinkedControllerClientHandler.deactivateInLectern();
            return;
        }
        if (level != null && player != null && lecternUsedBy(level, structureId, local, player)) {
            CatnipServices.NETWORK.sendToServer(new LinkedControllerStopLecternPacket(local));
        }
    }

    private static boolean isEmptyFrequency(Couple<RedstoneLinkNetworkHandler.Frequency> key) {
        return key.getFirst().getStack().isEmpty() && key.getSecond().getStack().isEmpty();
    }

    private static LecternControllerBlockEntity lectern(ClientLevel level, String structureId, BlockPos local) {
        return blockEntity(level, structureId, local) instanceof LecternControllerBlockEntity found ? found : null;
    }

    private static ThrottleLeverBlockEntity throttle(ClientLevel level, String structureId, BlockPos local) {
        return blockEntity(level, structureId, local) instanceof ThrottleLeverBlockEntity lever ? lever : null;
    }

    private static SteeringWheelBlockEntity steeringWheel(ClientLevel level, String structureId, BlockPos local) {
        return blockEntity(level, structureId, local) instanceof SteeringWheelBlockEntity wheel ? wheel : null;
    }

    private static BlockEntity blockEntity(ClientLevel level, String structureId, BlockPos local) {
        if (structureId == null) {
            return level.isLoaded(local) ? level.getBlockEntity(local) : null;
        }
        LevelChunk chunk = SableStructureReads.plotChunk(level, structureId, local);
        return chunk == null ? null : chunk.getBlockEntity(local);
    }

    private static BlockState blockState(ClientLevel level, String structureId, BlockPos local) {
        if (structureId == null) {
            return level.isLoaded(local) ? level.getBlockState(local) : null;
        }
        LevelChunk chunk = SableStructureReads.plotChunk(level, structureId, local);
        return chunk == null ? null : chunk.getBlockState(local);
    }
}
