// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;

/**
 * 本刻的角色上下文：这一刻 Mod 控制的角色、所在世界，以及本刻还能不能向游戏提交交互。
 *
 * <p>每刻由游戏接口层重新取得，只在本刻有效，不能留到下一刻使用：重生、换世界之后玩家对象会换掉。
 * 移动输入、交互提交与容器界面三个入口都挂在这里。双端通用调用经 {@link #player()}、
 * {@link #gameLevel()}、{@link #sessionToken()} 与 {@link #gameTick()} 读取角色与世界事实。
 */
public interface PlayerContext {

    /** 本刻的本地玩家，也就是客户端模式 Mod 控制的角色；纯服务端模式默认返回 null。 */
    default LocalPlayer localPlayer() {
        return null;
    }

    /**
     * 角色脚下此刻占的是哪一格：位置停滞这类判断拿它对比前后刻，看人挪没挪步。
     * 经双端角色入口读脚下的方块坐标。测试替身没接、或角色不在世界里时为 null，判断就跳过。
     */
    default BlockPos feetCell() {
        Player current = player();
        return current == null ? null : current.blockPosition();
    }

    /**
     * 本刻的角色实体（双端通用入口）：客户端默认返回本地玩家，服务端角色实现返回对应的服务端玩家。
     * 上层玩家行为与能力优先读这个入口，避免直接依赖仅客户端类型。
     */
    default Player player() {
        // 经 Object 中转再强转，避免专用服加载本接口时字节码校验器解析 LocalPlayer 继承关系。
        Object raw = localPlayer();
        return (Player) raw;
    }

    /** 本刻角色所在的客户端世界；纯服务端模式默认返回 null。 */
    default ClientLevel level() {
        return null;
    }

    /**
     * 本刻角色所在的世界（双端通用入口）：客户端默认返回客户端世界，服务端实现返回服务端世界。
     * 读方块、实体、光照、维度与游戏时间都只需要世界基类。
     */
    default Level gameLevel() {
        // 经 Object 中转再强转，避免专用服加载本接口时字节码校验器解析 ClientLevel 继承关系。
        Object raw = level();
        return (Level) raw;
    }

    /** 本刻角色使用的客户端网络连接；纯服务端模式默认返回 null。 */
    default ClientPacketListener connection() {
        return null;
    }

    /**
     * 本刻角色所属会话的不透明标识（双端通用入口）：客户端默认返回当前网络连接对象，
     * 服务端实现返回对应的会话标识，用来判断换服、重连或换会话后旧确认是否作废。
     */
    default Object sessionToken() {
        // 用当前连接对象作为客户端默认会话标识，换服后对象引用变化即可识别会话切换。
        return connection();
    }

    /** 本刻角色的移动与视角输入入口；只有自动化拥有控制权时指令才会被接受。 */
    PlayerInput input();

    /**
     * 本刻角色的交互提交入口：向游戏提交一次原生交互并逐刻等确认。
     * 世界动作与容器界面点击共享同一份每刻一次的交互机会；启动时接上之前为 {@code null}。
     */
    InteractionSender interactionSender();

    /** 本刻角色的容器界面操作入口：点击、搬运与关闭都经它提交；启动时接上之前为 {@code null}。 */
    MenuActions menuActions();

    /**
     * 本刻角色的背包视图：只读地看背包主格里有什么、还空几格。
     * 每刻随上下文新建，只包住当刻的玩家对象；测试替身没有背包时为 {@code null}。
     */
    default BackpackView backpack() {
        return null;
    }

    /** 客户端刻号；同一刻内重复读取得到相同的值，纯服务端模式默认返回 0。 */
    default long clientTick() {
        return 0L;
    }

    /**
     * 当前游戏刻号（双端通用入口）：客户端默认返回客户端刻号，服务端实现返回服务端刻号；
     * 同一刻内重复读取得到相同的值，用来校验输入与交互请求是否仍属于本刻。
     */
    default long gameTick() {
        // 默认委托给客户端刻号，保持现有客户端调用与测试替身行为不变。
        return clientTick();
    }

    /** 这份上下文是否仍属于本刻；过期的上下文不能再用来操作角色。 */
    boolean isCurrent();

    /**
     * 本刻是否还能向游戏提交一次交互：上下文属于本刻、角色仍归自动化控制（人按 F8 接回后一律不行）、
     * 本刻还没出过手。每刻只准提交一次，所以所有任务都是"每刻做一点"。只读，不占用机会。
     */
    boolean canInteractThisTick();

    /**
     * 占用本刻唯一的一次交互机会；条件同 {@link #canInteractThisTick}，不满足时返回假且不占用。
     * 世界动作、容器界面点击与模组协议共用这一份机会，由交互提交与界面操作在真正发包前调用。
     */
    boolean tryClaimInteraction();

    /**
     * 自动化最近一次真的向游戏出手（占用了交互机会）是哪一刻，与 {@link #clientTick} 同一个钟；还没出过手为 Long.MIN_VALUE。
     * 界面打开记录用它分辨一份界面是任务右键、点开出来的，还是人按键开的。测试替身不接时当作没出过手。
     */
    default long lastInteractionTick() {
        return Long.MIN_VALUE;
    }

    /**
     * 角色此刻朝哪边（偏航，0 朝南、顺时针增大）：观察里的前后左右、方向目标的"往前""往左"都按它算。
     * 只为看东西转了头时是站定朝向（{@link StandingFacing}），否则就是镜头此刻的偏航。测试替身不接时按镜头算。
     */
    default float facingYaw() {
        // 经双端通用角色入口读当前偏航，服务端角色覆写 player() 后也能直接读到真实朝向。
        return player().getYRot();
    }

    /**
     * 这具身体的站定朝向：为看东西转头的动作在开始转头时记下、收手时放开。跨刻由控制边界保管，换身体清掉。
     * 测试替身不接时为 null，转头看东西的动作就不记站定朝向。
     */
    default StandingFacing standingFacing() {
        return null;
    }

    /**
     * 主手此刻这种东西是哪一刻拿上的，与 {@link #clientTick} 同一个钟。控制权边界每刻开头记一次主手，
     * 这一刻里自动化自己刚换了手（按数字键选中）就按这一刻算；换成同一种东西（另一把铁剑）不算换。
     * 原版换了种类就清攻击冷却，近战出手据此隔一刻。测试替身不接时当作早就拿着。
     */
    default long mainHandHeldSince() {
        return Long.MIN_VALUE;
    }

    /**
     * 角色此刻是否正处于"按住使用"中（吃东西、拉弓、刷子刷可疑方块这类持续使用）。
     * 持续使用动作靠它认出按住被原版松开了：视线离开方块、使用到期或按住投影断掉时原版自己松手。
     */
    default boolean usingItem() {
        // 通过双端角色入口检查使用状态，客户端默认走 localPlayer()，服务端角色走自身实体。
        Player current = player();
        return current != null && current.isUsingItem();
    }

    /**
     * 本刻的角色是否已经死了或在死亡流程里（血量见底、死亡界面）。
     * 控制循环每刻推进前先看这里：死了就不再插生存需求的临时任务、不推进任务，等重生。
     */
    default boolean isDeadOrDying() {
        // 通过双端角色入口检查死亡状态，保证服务端角色与客户端角色共用同一条停摆判断。
        Player current = player();
        return current != null && current.isDeadOrDying();
    }

    /**
     * 这个身份死亡重生过几次。服务器开着立即重生时死亡和重生落在两刻之间，一刻都看不到死掉的身体，
     * 控制循环靠这个数变了知道死过一次。测试替身不接为 0。
     */
    default long respawns() {
        return 0;
    }

    /**
     * 这具身体死亡时是否会显示死亡界面（{@code doImmediateRespawn=false} 为真）：
     * 服务器开启立即重生时不弹死亡界面，控制循环停摆等重生但不挂需要人点击重生的决策问题。
     */
    default boolean showsDeathScreen() {
        return true;
    }

    /**
     * 这具身体的背包服务器已经整包发来过一次没有。原版每换一具本地玩家（进世界、死亡重生、过传送门）都从空背包起，
     * 要等服务器把整包内容发到才看得见身上的东西；在那之前读到的空背包不是事实。
     * 控制循环在背包发来之前不判生存需求、不推进任务，免得把包里的剑当没有去备武器、把口粮当没有去弄吃的。
     * 测试替身不接按已发来算。
     */
    default boolean backpackReceived() {
        return true;
    }

    /**
     * 死亡现场的可见事实：死亡那一刻的分数与所在位置。客户端拿不到死因，不在这里编。
     * 没死、或测试替身没接时为 null。
     */
    default DeathFacts deathFacts() {
        return null;
    }
}
