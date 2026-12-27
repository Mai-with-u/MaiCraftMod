// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Camera;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.server.level.ServerPlayer;
import org.joml.Matrix4f;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.kernel.goal.GoalRunState;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.behavior.perception.looking.WhatWasRead;
import org.maiwithu.maicraft.behavior.perception.looking.PointsAt;
import org.maiwithu.maicraft.behavior.perception.looking.IdleLooking;
import org.maiwithu.maicraft.behavior.acquire.mining.VanillaBlockDrops;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.debug.BlueprintOverlay;
import org.maiwithu.maicraft.debug.DebugPanel;
import org.maiwithu.maicraft.debug.PanelSettings;
import org.maiwithu.maicraft.debug.StatusReader;
import org.maiwithu.maicraft.mcp.tool.RecentToolCalls;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.UseKeyHoldProjection;
import org.maiwithu.maicraft.behavior.interaction.UseKeyProjection;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.game.player.RestStatistics;
import org.maiwithu.maicraft.game.player.InputDriver;
import org.maiwithu.maicraft.behavior.reminder.PlayerReminders;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.game.player.EquipmentConfirmations;
import org.maiwithu.maicraft.game.world.SaveIdentity;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.behavior.acquire.LiveCarryReads;
import org.maiwithu.maicraft.behavior.landing.FallRescues;
import org.maiwithu.maicraft.behavior.navigation.DismountsBeforeWalks;
import org.maiwithu.maicraft.behavior.interaction.LiveHoldsSneak;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.baritone.ClearanceWhitelist;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.lighting.LiveLightingWorld;
import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.behavior.perception.DimensionChanges;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.perception.HurtEpisodes;
import org.maiwithu.maicraft.behavior.perception.OthersBlockUseWatch;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.LookBackNeed;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalWatch;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.PokesFelt;
import org.maiwithu.maicraft.behavior.perception.SkyChanges;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.behavior.survival.hunger.EatsCarriedFood;
import org.maiwithu.maicraft.behavior.combat.LiveCombatSenses;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.game.interaction.DefaultInteractionSender;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.ChatLog;
import org.maiwithu.maicraft.game.ClientReceivedChat;
import org.maiwithu.maicraft.game.ClientHooks;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.SubtitleFeed;
import org.maiwithu.maicraft.game.menu.DefaultMenuActions;
import org.maiwithu.maicraft.game.menu.RenderedScreens;
import org.maiwithu.maicraft.game.player.DeathFacts;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerControlBoundary;
import org.maiwithu.maicraft.game.player.ReadsFoodValues;
import org.maiwithu.maicraft.game.player.UseKeyHold;
import org.maiwithu.maicraft.game.serverlink.ClientOperation;
import org.maiwithu.maicraft.game.serverlink.LinkTransport;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.ClientLightLevels;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;
import org.maiwithu.maicraft.behavior.combat.CombatMemory;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.interrupt.DeathDecisionHost;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.EventPublishingGoalRunStore;
import org.maiwithu.maicraft.kernel.event.ReadsSelfBrief;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.InMemoryGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.RemembersPlaces;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.mcp.tool.LookupTool;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.skill.SkillLibrary;
import org.maiwithu.maicraft.mcp.transport.McpConfig;
import org.maiwithu.maicraft.server.OwnershipQuery;
import org.maiwithu.maicraft.server.ServerConfirmations;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.SupportedMod;

/**
 * 公共启动入口。两个加载器的入口类只调用这里，再把加载器事件转给返回的接收端。
 *
 * <p>启动顺序：通用部分（独立服务器与客户端都会执行）→ 客户端部分（只在客户端执行）。
 * 能力与联动模组在这里按一份明确的清单创建和登记，不做类路径扫描，新增时在清单里加一行。
 * <p>服务端一侧已接好：方块归属记录、交互确认通道与只读的归属查询，服务端链路只对角色账号开放（服主用 /mai 管名单）。
 * 客户端一侧已接好游戏接口层的每刻服务、和服务端 MaiCraft 的会话、七项生存需求与控制循环、
 * 进世界时的世界记忆与感知场景，以及目标执行与四个 MCP 工具（lookup、execute、goal、events）。
 */
public final class Bootstrap {
    private static final Logger LOG = LoggerFactory.getLogger(Bootstrap.class);

    private Bootstrap() {}

    /** 本刻的控制循环上下文：游戏刻号来自所在世界，角色来自控制权边界发出的当刻上下文。 */
    private record ClientTickContext(long gameTick, PlayerContext player) implements TickContext {}

    /** 通用部分：两端都执行，只创建服务端一侧与纯服务端角色，不引用客户端类。 */
    public static ServerLifecycle startOnBothSides(LoaderEnvironment loader, ServerConfirmations.Push push,
                                                   List<SupportedMod<ServerCompatModule>> compatCatalog) {
        return startOnBothSides(loader, push, compatCatalog, ignored -> List.of());
    }

    /** 通用部分扩展入口：额外接收纯服务端角色专用的安全联动清单工厂。 */
    public static ServerLifecycle startOnBothSides(LoaderEnvironment loader, ServerConfirmations.Push push,
                                                   List<SupportedMod<ServerCompatModule>> compatCatalog,
                                                   Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        return ServerStartup.start(loader, push, compatCatalog, botCompatFactory);
    }

    /**
     * 客户端部分：只在客户端执行。创建游戏接口层的每刻服务、和服务端的会话、控制循环与生存需求、
     * 目标执行与 MCP 工具；进世界时再创建世界记忆、感知场景与能力清单（见 WorldScope）。
     *
     * @param compatCatalog 这个加载器客户端一侧的联动清单；没有联动的加载器传空列表。
     *                      清单在客户端启动完成时才逐行检查，那时所有模组都构造完了
     */
    public static ClientLifecycle startClient(LoaderEnvironment loader, LinkTransport transport,
                                              List<SupportedMod<CompatModule>> compatCatalog) {
        LOG.info("{} 客户端部分启动（加载器：{}，开发环境：{}）",
                ModIdentity.NAME, loader.loaderName(), loader.isDevelopment());
        ClientEntry entry = new ClientEntry(loader, compatCatalog);
        entry.createSharedServices(loader);
        entry.connectSession(transport);
        return entry;
    }

    /** 客户端共享服务与每刻入口：进世界的现场（WorldScope）在这里建与丢。 */
    private static final class ClientEntry implements ClientLifecycle {
        private final PlayerControlBoundary playerControl = new PlayerControlBoundary();
        private final BlockScanService blockScans = new BlockScanService();
        // 正要用的东西一份：上一个目标拿到的、拿东西的引擎正在拿的。
        private final ItemsInUse itemsInUse = new ItemsInUse(LiveCarryReads.itemTags());
        // 预留一份：调用方用 reserve 写下的"身上这几样各留够几件"，进世界换成那个世界存着的，退世界清空；
        // 身上件数读当刻的主背包与副手，标签按合计留。
        private final ReservedItems reserved = new ReservedItems(LiveCarryReads.itemTags(), this::carriedNow);
        // 要留的东西：预留加上正要用的，角色自己做主花东西时全仓只过这一道；走路垫脚按它留够数，只垫多出来的。
        private final ItemsToKeep kept = reserved.plus(itemsInUse);
        // 挑工具一份：挖楼梯、清障、采掘、换气挖顶、走路挖路都照它换手；预留的工具不挑，掉落敏感按原版对照认。
        private final LiveDigToolRule digTools = new LiveDigToolRule(reserved, VanillaBlockDrops::dropSensitive);
        // 客户端寻路实现（支持 -Dmaicraft.nav=native|baritone 切换）与先下车再走的入口，在共享服务初始化时建成。
        private ClientWalkChoice walks;
        private final NavigationObstacles navigationObstacles = new NavigationObstacles(); // 全程一份：进世界装来源，两条管线与乘坐排除共用
        private WalkTo walksOnFoot;
        // 掉落物与装备耐久的事实确认：网络包经 Mixin 喂进来，捡掉落物、战斗拾荒、提醒都按它认事实。
        private final DropConfirmations dropConfirmations = new DropConfirmations();
        private EquipmentConfirmations equipmentConfirmations;
        /** 伤害证据的记忆：自卫与提醒共用；服务器的伤害包经 Mixin 喂进来。 */
        private CombatMemory combatMemory;
        // 身上每种东西几件：只在客户端线程、一刻之内读得到当刻的角色；读不到给 null，预留按"不知道"处理、不扣账。
        private Map<String, Integer> carriedNow() {
            Optional<PlayerContext> now;
            try {
                now = playerControl.activeContext();
            } catch (IllegalStateException offClientThread) {
                return null;
            }
            if (now.isEmpty()) return null;
            return CarriedItems.byItem(PlayerViews.backpack(now::get), LiveCarryReads.offhand(now::get));
        }

        /** 角色身上的八条提醒：事件进任务事件流，证据经 observe(self) 交出去。 */
        private PlayerReminders reminders;
        private final RestStatistics restStatistics = new RestStatistics();
        private final UseKeyHold useKeyHold = new UseKeyHold();
        private final SubtitleFeed subtitles = new SubtitleFeed();
        // 能力注册表客户端全程一份：进世界时按清单把各能力登记进来，退世界清掉，不跨世界残留；能力需要的模组装没装由加载器回答，没装的能力不登记。
        private final AbilityRegistry abilities;
        // sequence 做完一步时看后面哪几步此刻不用走路就能做，附在步骤结束的事件上。
        private final ReadySequenceSteps readySteps;
        /** 这个加载器的联动清单；客户端启动完成时逐行检查成登记表。 */
        private final List<SupportedMod<CompatModule>> compatCatalog;
        /** 联动登记表：启动完成前是空的，之后是按清单检查过的那份；进世界建能力清单时把登记的来源交进去。 */
        private CompatRegistry compat = CompatRegistry.empty();
        /** 挨打的片段：每刻看一眼，到点发事件。 */
        private HurtEpisodes hurtEpisodes;
        /** 别的玩家冲角色做的肢体动作：每刻采样，按人归段发事件。 */
        private NonverbalWatch nonverbal;
        /** 别的玩家对机器与机关的操作：每刻读服务端推来的通知，按人与方块合并发事件。 */
        private OthersBlockUseWatch othersBlockUse;
        private LookBackNeed lookBack;
        /** 正在和谁切磋：fight 开打时登记，拍一下的账、挨打片段与自卫都看它。 */
        private final SparPartner sparPartner = new SparPartner();
        // MCP 请求线程排工作、游戏主线程每刻排空：下达、暂停、回答与控制循环推进在同一个线程上。
        private final GameTickWork clientWork = new GameTickWork();
        /** 取画面的观察口：客户端全程一份，渲染的 Mixin 与 observe(picture) 共用。 */
        private final CameraPictures cameraPictures = new CameraPictures();
        // 任务事件流一份：目标处境变化与生存需求的事件都进它，events 工具从这里读。
        private final TaskEventLog taskEvents = new TaskEventLog();
        // 换维度与天色变化（天黑天亮、下雨雨停）：每刻看一眼，变了发事件，LLM 靠后者安排睡觉和户外的活。
        private final DimensionChanges dimensionChanges = new DimensionChanges(taskEvents);
        private final SkyChanges skyChanges = new SkyChanges(taskEvents);
        // LLM 用 timer 挂的计时：每刻看一眼游戏时间，到点往任务事件流发 timer_due；离开世界清空。
        private final Timers timers = new Timers(taskEvents);
        // 聊天事件流一份：聊天栏收到的消息进它，events(topic=chat) 从这里读；和任务事件分开，刷屏挤不掉目标的事件。
        private final ChatEventLog chatEvents = new ChatEventLog();
        private final WorldScope[] worldScope = new WorldScope[1];
        // 目标结束时附的一行自身摘要读当前世界的现场；不在世界里时不附，事件照发。
        private final ReadsSelfBrief selfBriefs = () -> worldScope[0] == null ? Optional.empty() : worldScope[0].selfBrief();
        /** 寻路与吃饭是客户端全程一份：寻死出路每次问当前世界那一份，不在世界里不提。 */
        private final SuicideWayOut wayOutInWorld = () -> worldScope[0] == null ? Optional.empty()
                : worldScope[0].suicideWayOut().line();
        // 内嵌 MCP 服务的生命周期单独一份：启动、搬移端口、停服关闭都在它身上，字段改完面板下一刻就显示。
        private final ClientMcpService mcp = new ClientMcpService();
        // MCP 入口最近收到的工具调用：调用分发处记，调试面板读它看 LLM 发了什么、成没成。
        private final RecentToolCalls recentCalls = new RecentToolCalls();
        /** F9 调试面板：启动完成后建，只读各层现状。 */
        private DebugPanel debugPanel;
        /** 施工预览：design 投影的蓝图留在这里，面板画它；进世界建能力清单时把它交给 design。 */
        private final BlueprintOverlay blueprintOverlay = new BlueprintOverlay();
        /** 启动时拿到的加载器环境：调试面板的设置文件放在它的 config 目录下。 */
        private LoaderEnvironment loader;
        private ServerLinkSession session;
        /** 所有者的实例配置：启动时读一次，之后只读；不经任何工具参数暴露。 */
        private InstanceConfig instanceConfig;
        /** 熔炉燃料由加载器回答：进世界建能力清单时交给配方与燃料的读取接口。 */
        private FurnaceFuels furnaceFuels;
        private ControlLoop controlLoop;
        private DefaultMenuActions menuActions;
        private DefaultInteractionSender interactionSender;
        private CombatSenses combatSenses;
        // 只读亮度读取一份：感知、太暗生存需求与照明量的是同一条游戏事实。
        private final ReadsLightLevels lightLevels = new ClientLightLevels(() -> playerControl.activeContext().orElse(null));
        private final LightingWorld lightingWorld = new LiveLightingWorld(() -> playerControl.activeContext().orElse(null));
        /** 随行补光的会话设置：太暗生存需求与 light 能力共用一份，进世界重置为默认。 */
        private final FollowLighting followLighting = new FollowLighting();
        /** 夜晚生存需求与睡觉能力之间的晚接：能力进世界登记后接上真实现。 */
        private final SurvivalWiring survivalWiring = new SurvivalWiring();
        private Interactions interactions;
        private GoalRunTable goals;
        /** 当期会发事件的目标存储：停滞提醒每刻在这里查（离开世界时摘下）。 */
        private EventPublishingGoalRunStore publishingGoalRuns;
        // 启动自动接管开关：maicraft.automation.on_join 开启时，进世界逐刻请求控制权直到拿到（默认关）。
        // 它只管"进世界就接管"这一段：拿到之后开关就不再管，之后由目标下达的时机决定何时再请求，人类按 F8 抢回不会被开关立刻夺回；重新进世界（现场重建）时重新生效。
        private final boolean automationOnJoin = Boolean.getBoolean("maicraft.automation.on_join");
        // 联网查 Wiki 的开关：maicraft.lookup.wiki 默认开，启动时写 -Dmaicraft.lookup.wiki=false 关掉，关着时 lookup(topic=wiki) 照实说关着。
        private final boolean wikiOnline = Boolean.parseBoolean(System.getProperty("maicraft.lookup.wiki", "true"));
        private boolean startupAutomationPending;
        /** 上一刻自动化是否拿着角色；变了就记一行日志，排查"下了目标却不动"时先看这里。 */
        private boolean automationOwned;
        // 每刻推进的各子系统各包一层：哪个抛了异常只跳过它这一刻，不把整个客户端带崩。
        private final TickGuard tickGuard = new TickGuard();
        // 每刻记一笔"还活着"：客户端卡死或被强杀时没有退出记录，靠这行看出它停在哪一刻。
        private final ClientPulse clientPulse = new ClientPulse();
        private static final long SLOW_TICK_NANOS = 30_000_000L, SLOW_LOG_GAP_NANOS = 30_000_000_000L;
        private long lastSlowTickLogNanos = Long.MIN_VALUE, lastObserveNanos, lastControlLoopNanos, lastPanelNanos;

        ClientEntry(LoaderEnvironment loader, List<SupportedMod<CompatModule>> compatCatalog) {
            this.abilities = new AbilityRegistry(new TaskFactories(), loader::isModLoaded);
            this.readySteps = new ReadySequenceSteps(abilities, () -> playerControl.activeContext().orElse(null));
            this.compatCatalog = List.copyOf(compatCatalog);
        }

        /** 创建客户端全程共用的服务，并把 Mixin 需要的实例登记到静态登记点。 */
        void createSharedServices(LoaderEnvironment loader) {
            // 实例配置启动时读一次：所有者在 config/maicraft.json 里放的开关，全进程只认这份文件。
            this.loader = loader;
            instanceConfig = InstanceConfig.read(loader.configDirectory());
            // 端口取值顺序：启动参数 -Dmaicraft.mcp.port 优先，其次配置文件的 port 项，都缺省 8766。
            mcp.configure(McpConfig.localForProcess(instanceConfig.socketNumber()));
            // 实例额外允许路上挖的方块（config/maicraft-clearance.json）也在启动时读一次；读不出来就关掉自动清障。
            ClearanceWhitelist.initialize(loader.gameDirectory());
            furnaceFuels = loader.furnaceFuels();
            if (instanceConfig.allowGameCommands()) {
                LOG.info("{} 本实例连管理员命令也允许角色执行（配置文件放开）", ModIdentity.NAME);
            }
            // 交互提交与容器界面操作共用角色上下文里同一份每刻一次的交互机会；两边建好后互相接上，再挂进角色上下文。
            // 行为层的生存需求要靠这条轨道挖掘与放水，所以在这里创建并互相接好。
            // 界面真正画出来的记录：渲染从 Mixin 进来记帧，容器界面点击前要等改变后的界面画过一帧。
            RenderedScreens renderedScreens = new RenderedScreens();
            ClientHooks.registerRenderedScreens(renderedScreens);
            menuActions = new DefaultMenuActions(playerControl.input(), renderedScreens);
            interactionSender = new DefaultInteractionSender(menuActions,
                    () -> session == null ? 1.0 : session.serverReachPadding());
            menuActions.attachSender(interactionSender);
            playerControl.attachInteractionEntries(interactionSender, menuActions);
            // 按住使用键的投影：持续使用的提交方接入前没有任务占用，投影读到的始终是真实键值。
            UseKeyProjection useKeyProjection = new UseKeyHoldProjection(useKeyHold);
            // 生存需求与战斗感观：控制循环在这里建好，目标运行表把主任务挂上去。
            buildSurvival(useKeyProjection, deathDecisions());
            // Mixin 钩子拿不到构造注入，只能在这里登记；服务本体仍以实例传递。
            ClientHooks.registerPlayerControl(playerControl);
            ClientHooks.registerBlockScans(blockScans);
            ClientHooks.registerUseKeyHold(useKeyHold);
            ClientHooks.registerSubtitleFeed(subtitles);
            ClientHooks.registerChatLog(new ChatLog());
            ClientHooks.registerDropConfirmations(dropConfirmations);
            // 装备用坏了：发一条事件告诉 LLM 坏的是哪一件；不替它决定换不换。
            equipmentConfirmations = new EquipmentConfirmations(broken -> taskEvents.publish(TaskEvent.Kind.GEAR_BROKEN,
                    "装备用坏了：" + broken.slot() + " 的 " + broken.itemId() + " 耐久打空消灭了（满耐久 "
                            + broken.maxDurability() + "，最后看到剩 " + broken.durabilityLastSeen() + "）"));
            ClientHooks.registerEquipmentConfirmations(equipmentConfirmations);
            reminders = new PlayerReminders(taskEvents,
                    PlayerViews.foods(() -> playerControl.activeContext().orElse(null)), restStatistics);
            ClientHooks.registerRestStatistics(restStatistics);
            // 取画面：渲染的 Mixin 每一帧在取图点叫它，observe(picture) 经它要一幅画面。
            ClientHooks.registerCameraPictures(cameraPictures);
            wireDamageObservers();
            // 记地点交给当前世界的世界记忆；不在世界里时如实以程序错误收场，不悄悄丢掉。
            RemembersPlaces places = (name, position) -> {
                WorldScope scope = worldScope[0];
                if (scope == null) {
                    throw new IllegalStateException("角色不在世界里，记不住地点 " + name);
                }
                scope.memory().remember(name, position);
            };
            // 确认当前角色前只留内存占位，目标交接完成后才把本人的存档和事件接上。
            goals = GoalRunTableWiring.build(abilities, new InMemoryGoalRunStore(), places, controlLoop, playerControl,
                    this::sendNativeRespawn, taskEvents);
            taskEvents.track(goals::playId, goals::revision);
        }

        /**
         * 伤害包交给谁：自卫的伤害证据、吃过亏的方块、提醒、挨打片段，与别的玩家冲角色做的肢体动作；
         * 被玩家打中的那一下由肢体动作那边分拍一下还是连打，连打再交回挨打片段与战斗证据。
         */
        private void wireDamageObservers() {
            // 一次伤害包两处要：自卫的伤害证据，与提醒（黑暗里挨打、战斗压力）。
            CombatMemory memory = combatMemory;
            PlayerReminders playerReminders = reminders;
            // 挨打的片段：亲眼在视野里看见凶手才带观察编号与身份；碰着方块扎的先由吃过亏的方块认出、记下，那一句才说得出是它。
            hurtEpisodes = new HurtEpisodes(taskEvents, entityId -> worldScope[0] == null ? Optional.empty()
                    : worldScope[0].scene().seen().idOfEntity(entityId),
                    PlayerViews.canSeeEntity(() -> playerControl.activeContext().orElse(null)),
                    type -> worldScope[0] == null ? Optional.empty() : worldScope[0].pains().culpritOf(type));
            HurtEpisodes hurts = hurtEpisodes;
            // 别的玩家冲角色做的肢体动作：看得见的带观察编号；发出一段就让闲时看先看他。
            // 被玩家连打的那一下交给挨打片段与战斗证据（自卫据此退开举盾）；拍一下只在肢体动作事件里说。
            nonverbal = new NonverbalWatch(taskEvents, entityId -> worldScope[0] == null ? Optional.empty()
                    : worldScope[0].scene().seen().idOfEntity(entityId), who -> {
                        if (worldScope[0] != null) worldScope[0].idleLooking().someoneMotioned(who);
                    }, sparPartner, beating -> {
                        hurts.beaten(beating.called(), beating.entityId(), beating.damageType(), beating.lost(),
                                beating.tick());
                        memory.beaten(beating.who(), beating.tick(), beating.damageType());
                    }, () -> worldScope[0] == null ? null : worldScope[0].entityVisibility());
            // 别的玩家对机器与机关的操作：服务端推来的通知，进世界接上链路才有，构造时只给供给者。
            othersBlockUse = new OthersBlockUseWatch(taskEvents, entityId -> worldScope[0] == null ? Optional.empty()
                    : worldScope[0].scene().seen().idOfEntity(entityId),
                    () -> session == null ? null : session.receivedInteractions());
            NonverbalWatch others = nonverbal;
            ClientHooks.registerOthersSeen(nonverbal, nonverbal, nonverbal);
            ClientHooks.registerDamageObserver((player, source, tick) -> {
                memory.hurt(player, source, tick);
                if (worldScope[0] != null) worldScope[0].pains().hurt(player, source, tick);
                playerReminders.hurt(player, source, tick);
                hurts.hurt(player, source, tick);
                others.hurt(player, source, tick);
            });
        }

        /** 死亡决策的挂载口转发到目标运行表：表在控制循环之后建，转发到那时才有着落。 */
        private DeathDecisionHost deathDecisions() {
            return new DeathDecisionHost() {
                @Override public void characterDied(DeathFacts facts, boolean connectionAlive) {
                    if (goals != null) goals.characterDied(facts, connectionAlive);
                }
                @Override public void characterAliveAgain() { if (goals != null) goals.characterAliveAgain(); }
                @Override public void stillDead(long gameTick) { if (goals != null) goals.stillDead(gameTick); }
            };
        }

        // 生存需求一套：吃随身食物、战斗感观、交互入口与换气挖顶，按急迫程度登记进控制循环。
        private void buildSurvival(UseKeyProjection useKeyProjection, DeathDecisionHost deathDecisions) {
            // 吃随身食物：挑一件能直接吃的，换到主手后原生按住吃完一口。
            // 食物数值一份：饿了挑吃的、数口粮都按游戏的食物组件认。
            ReadsFoodValues foods = PlayerViews.foods(() -> playerControl.activeContext().orElse(null));
            // 换手一份：吃饭换手与随行插火把换手共用同一套界面搬运。
            ClientMovesToMainhand hands = new ClientMovesToMainhand(() -> playerControl.activeContext().orElse(null));
            // 饿了身上没吃的：经进世界后接上的拿东西引擎去弄口粮（网络、箱子、做、打猎）；
            // 饿急了从不是自己放的箱子里拿到吃的，通报带上事实由吃饭任务发事件。
            EatsCarriedFood foodMoves = new EatsCarriedFood(
                    PlayerViews.backpack(() -> playerControl.activeContext().orElse(null)),
                    foods,
                    hands,
                    useKeyProjection, kept, survivalWiring::food, wayOutInWorld);
            // 战斗感观一份：生存需求的自卫与战斗能力看的是同一份伤害证据。
            combatMemory = new CombatMemory();
            // 联动的远程武器（土豆加农炮）：登记表在启动完成时才定，这里给取表的办法；口粮不当弹药按同一份食物数值认。
            ModRangedWeapons ranged = new ModRangedWeapons(() -> compat.rangedWeapons(), foods);
            // 当前世界的保护判断：打龙射水晶前看爆炸范围、换气挖开头顶都问同一份。
            Supplier<Protection> protection = () -> worldScope[0] == null ? null : worldScope[0].protection();
            combatSenses = new LiveCombatSenses(combatMemory, foods, ranged, protection,
                    () -> worldScope[0] == null ? null : worldScope[0].entityVisibility());
            // 控制循环按急迫程度登记生存需求：必须立刻处理的先登记，同样急时它先插进来；
            // 生存需求的事件从同一条任务事件流出去。主任务由目标运行表挂上：LLM 用 execute 派了活，目标就成为主任务。
            // 交互动作入口与按住使用键投影：生存需求的落地放水、能力清单在进世界时都用它们。
            interactions = new Interactions(useKeyProjection);
            Supplier<PlayerContext> now = () -> playerControl.activeContext().orElse(null);
            // 交互与换手就绪后建客户端寻路实现（含先下车再走的包装），供生存需求与出行共用。
            walks = ClientWalkChoice.create(ClientNavigationMode.current(), now, interactions, hands, digTools, protection,
                    () -> goals == null || goals.mainGoal().isEmpty() ? Set.of() : goals.mainGoal().orElseThrow().goal().permissions().protectedLandmarks(),
                    kept, navigationObstacles, () -> worldScope[0] == null ? Set.of() : worldScope[0].painfulBlockSet());
            walksOnFoot = new DismountsBeforeWalks(walks, new LiveHoldsSneak(new InputDriver(playerControl), now));
            Supplier<BlockBreaking> diggings = () -> new NativeBlockBreaking(interactionSender, menuActions, digTools);
            // 被拍了回头看：看肢体动作的那一份在伤害包接好时才建，用的时候再取。
            lookBack = new LookBackNeed(PokesFelt.later(() -> nonverbal));
            controlLoop = SurvivalNeedCatalog.controlLoop(taskEvents, deathDecisions,
                    new SurvivalHands(interactions, diggings, hands),
                    new SurvivalBattle(combatSenses, walksOnFoot, ranged,
                            // 回去捡尸体用和采集、打猎同一套捡掉落物；自卫撤离往当前世界记忆里记过的"家"那一侧跑。
                            new ClientDropPickup(now, walksOnFoot, dropConfirmations),
                            () -> worldScope[0] == null ? null : worldScope[0].memory(),
                            // 自家人按进世界时读的实例配置认；还没进世界时谁都不算。
                            uuid -> worldScope[0] != null && worldScope[0].trustedPlayers().includes(uuid.toString())),
                    new SurvivalReads(foods, lightLevels, protection,
                            // 岩浆里垫不垫落脚看主目标许可的方块档位；手上没有目标时按默认许可。
                            () -> goals == null || goals.mainGoal().isEmpty() ? Permissions.DEFAULT.changeBlocks()
                                    : goals.mainGoal().orElseThrow().goal().permissions().changeBlocks()),
                    foodMoves,
                    // 意外往下掉：先问联动的刹车（穿着有气的喷气背包开悬停）刹不住再就地接住；身上没带货时从随身无线终端现取一件（AE2）。
                    FallRescues.withBrakes(() -> compat.fallBrakes()), () -> compat.landingMaterials(), kept, survivalWiring, followLighting, lookBack, walks::handlesFall,
                    () -> worldScope[0] == null ? AttemptCollector.disabled()
                            : worldScope[0].experienceCollector());
        }

        /**
         * 发原版重生请求：和人在死亡界面上点「重生」是同一个入口（角色本体自己发的那个包），
         * 服务器按它的规则结算——普通重生或切到旁观都走这里。角色上下文不在（没进世界、
         * 上下文过期）时发不出去，返回 false；发包出错同样如实返回 false，结果由下一刻的观察说话。
         */
        private boolean sendNativeRespawn() {
            return playerControl.activeContext().map(context -> {
                try {
                    context.localPlayer().respawn();
                    return true;
                } catch (RuntimeException failure) {
                    LOG.warn("原版重生请求发不出去", failure);
                    return false;
                }
            }).orElse(false);
        }

        // 查资料与查配方：来源与配方查看器按联动登记表拼，读游戏现场都按当刻的角色。
        // 候选做法清单也读同一份配方表与背包：topic=recipe 时附在配方页后，obtain 点名配方从这里挑 ID。
        private LookupTool lookupTool() {
            return LookupSources.lookupTool(abilities, compat, () -> playerControl.activeContext().orElse(null), clientWork,
                    wikiOnline, loader.modVersion("minecraft").orElse("unknown"), McpTools.looksInWorld(() -> worldScope[0]),
                    LookupSources.craftableCandidates(() -> playerControl.activeContext().orElse(null), furnaceFuels));
        }

        /** 建与服务端的会话，并在入服前登记客户端知道的操作清单。 */
        void connectSession(LinkTransport transport) {
            session = new ServerLinkSession(transport);
            // 按区块查方块归属是第一个只读操作；版本和服务端一致，回答分页的版本两边对上才协商得到。
            session.router().register(new ClientOperation(OwnershipQuery.OPERATION, OwnershipQuery.VERSION, false));
        }

        @Override public void started() {
            // 联动清单到这里才逐行检查：所有模组都构造完了，装没装、什么版本都已确定。
            // 登记上来的物品来源进能力清单（进世界时建），知识来源现在就接进知识库。
            compat = CompatRegistry.load(compatCatalog, loader);
            // 联动模组要向服务端问的只读操作（ME 网络读数这类）入服前登记进请求路由，进世界后才问得了。
            compat.serverReads().forEach(session.router()::register);
            // 走路前要收起来的东西（误开的喷气背包）交给寻路：每次问都读当时的登记表。
            walks.stowBeforeWalking(() -> compat.stowsBeforeWalking());
            // 能直接飞上高处的装备（喷气背包）交给寻路：算路时拿它和垫方块往上搭比哪个省事。
            walks.flyUpGear(() -> compat.flyUpGears());
            // 能刹住往下跳的装备（穿着有气的喷气背包）也交给寻路：计划内的往下跳用它刹住，不翻背包找水桶。
            walks.fallBrakes(() -> compat.fallBrakes());
            // 被别人的方块封死、挖开出来时当场报一条任务事件：宿主不等走路结束就知道挖了谁的。
            walks.reportTo(taskEvents);
            // 卡在坑里出不去、水下从这里到不了时，走不通的建议末尾接寻死出路。
            walks.offerSuicideWith(wayOutInWorld);
            ToolDispatcher tools = McpTools.dispatcher(abilities, goals, clientWork, taskEvents, chatEvents,
                    () -> worldScope[0], recentCalls,
                    lookupTool(), () -> reminders == null ? List.of() : reminders.snapshot(), reserved, cameraPictures,
                    // 服务端 MaiCraft 把这个号挡在白名单外时，execute 下达控制目标当场如实回 not_whitelisted。
                    () -> session.capabilities().whitelistDenied());
            // 随包的玩法技能按联动登记表筛：需要的模组都真的接上了才发布，没接上的不进目录。
            // 每次问登记表此刻的样子：运行中某个联动因版本对不上停用时，靠它的技能也跟着消失。
            mcp.start(tools, new SkillLibrary(modId -> compat.installedModIds().contains(modId)));
            startDebugPanel();
            if (mcp.current() != null) {
                LOG.info("{} 客户端启动完成；生存需求、控制循环、目标执行与能力清单已接入", ModIdentity.NAME);
            }
        }

        /** 把内嵌 MCP 服务搬到新端口：机制在服务生命周期那份里，这里只按需把最终端口写回配置文件。 */
        @Override
        public ListeningSocketSwitchResult switchListeningSocket(int socketNumber, boolean persist) {
            ListeningSocketSwitchResult result = mcp.switchTo(socketNumber);
            // 没搬成功的现场不写配置，写了会把文件改成没生效的值。
            if (persist && result.failure() == null && result.listeningSocketNumber() >= 0) {
                if (instanceConfig.withSocketNumber(result.listeningSocketNumber()).save(loader.configDirectory())) {
                    result = result.withPersisted();
                } else {
                    result = result.withPersistFailure("端口搬了，但写不回 config/maicraft.json，重启游戏后会丢；看日志");
                }
            }
            return result;
        }

        // 调试面板：只拿各层的只读现状和正在走的路线；MCP 没起来也照样建，面板上要说清 MCP 没在监听。
        private void startDebugPanel() {
            StatusReader reader = new PanelStatusReader(mcp::current, mcp::startFailure, recentCalls, session,
                    playerControl, goals, controlLoop, taskEvents);
            debugPanel = new DebugPanel(reader, walks::currentPath, blueprintOverlay, new PanelSettings(loader.configDirectory()));
        }

        @Override public void renderDebugPanel(GuiGraphics graphics) {
            if (debugPanel != null) debugPanel.renderHud(graphics);
        }

        @Override public void renderWorldOverlay(Camera camera, Matrix4f view, Matrix4f projection) {
            if (debugPanel != null) debugPanel.renderWorld(camera, view, projection);
        }

        @Override public void tickEnd(Minecraft minecraft) {
            long tickStart = System.nanoTime();
            lastObserveNanos = 0L; lastControlLoopNanos = 0L; lastPanelNanos = 0L;
            // 先核对这一刻谁能操作角色，再推进世界扫描与控制循环，最后把本刻输入写进玩家。
            var context = playerControl.beginTick();
            boolean offlineReplay = ServerLinkSession.isOfflineReplay(minecraft);
            // 离线回放期间不扫描回放世界，避免旧回放方块残留到客户端扫描索引里。
            if (minecraft.level != null && !offlineReplay) tickGuard.run("方块扫描", () -> blockScans.tick(minecraft.level));
            tickGuard.run("进出世界", () -> keepWorldScopeFresh(minecraft, context));
            // 握手和本人目标交接都完成后才开放操作，避免新角色看到本机留存的旧目标。
            if (context.isEmpty() || publishingGoalRuns == null) clientWork.drain(null);
            context.ifPresent(current -> {
                if (publishingGoalRuns != null) tickInWorld(minecraft, current);
                else playerControl.endTick(current);
            });
            // 与服务端的会话跟着每个客户端刻推进。
            tickGuard.run("服务端会话", () -> session.tick(minecraft));
            // 调试面板最后取现状：这一刻控制循环与会话都推进完了，读到的是这一刻的结果。
            if (debugPanel != null) tickGuard.run("调试面板", () -> { long t = System.nanoTime(); debugPanel.tick(minecraft); lastPanelNanos = System.nanoTime() - t; });
            // 最后记一笔"还活着"：这一行之间隔太久没出现，就是客户端停在了这一刻。
            tickGuard.run("客户端推进记录", () -> clientPulse.tick());
            long elapsedNanos = System.nanoTime() - tickStart;
            if (elapsedNanos >= SLOW_TICK_NANOS && (lastSlowTickLogNanos == Long.MIN_VALUE || tickStart - lastSlowTickLogNanos >= SLOW_LOG_GAP_NANOS)) {
                lastSlowTickLogNanos = tickStart;
                LOG.warn("客户端单刻耗时偏高：总计 {}ms（世界扫描={}ms [{}]，控制循环={}ms，调试面板={}ms）", elapsedNanos / 1_000_000L, lastObserveNanos / 1_000_000L, worldScope[0] == null ? "" : worldScope[0].lastSceneRefreshBreakdown(), lastControlLoopNanos / 1_000_000L, lastPanelNanos / 1_000_000L);
            }
        }

        /** 进世界建现场、退世界丢现场：世界记忆按世界身份分开，感知场景不跨世界残留。
         *  目标运行表的记地点入口跟着换：进世界指到当期的记忆，退世界摘掉。
         *  现场等握手认出是哪个世界再建：世界编号要等服务器在欢迎包里报，先按别的编号建了再换，记忆就分到两处。 */
        private void keepWorldScopeFresh(Minecraft minecraft, Optional<PlayerContext> context) {
            if (minecraft.level != null && worldScope[0] == null && context.isPresent()) {
                Optional<SaveIdentity> save = SaveIdentity.current(minecraft, session.capabilities());
                if (save.isEmpty()) return;
                UseKeyProjection useKeyProjection = new UseKeyHoldProjection(useKeyHold);
                WorldScope scope = new WorldScope(minecraft, save.get(), playerControl, session, abilities,
                        // 看世界与量光的读取接口原料：现场与登记物品读取接口都从这里拿。
                        new ObservationSources(blockScans, subtitles, lightLevels, lightingWorld, cameraPictures),
                        // 出手的入口与挑工具：Hands 与生存需求共用的挖掘都从这里造。
                        new InteractionEntries(interactions, useKeyProjection, interactionSender, menuActions, digTools),
                        // 走到与寻路：靠近记得的"从这里到不了"共用同一份。
                        new WalkSources(walksOnFoot, walks, new UnreachableFromHere(this::mainGoalRun)),
                        // 事件出口、计时表与聊天事件流：目标处境与生存需求的事件都从这里出去。
                        new EventFeeds(ActionScopedEventSink.of(taskEvents, () -> goals), timers, chatEvents),
                        combatSenses, NonverbalExchange.live(() -> nonverbal, lookBack), sparPartner, instanceConfig,
                        loader.configDirectory(), compat, survivalWiring, followLighting, blueprintOverlay,
                        itemsInUse, reserved, dropConfirmations, furnaceFuels, navigationObstacles);
                worldScope[0] = scope;
                // 随行补光的会话设置回默认：开关与阈值不跨世界残留，仍暗的路线格作废。
                followLighting.reset();
                // 夜里自动去睡回默认（开）：上个世界里有人说"晚上别睡"，不带到这个世界。
                survivalWiring.autoSleep().reset();
                // 换世界立即作废旧游标。确认属于本人的目标后再发暂停事件。
                taskEvents.restart();
                // 开关开启时，这次进世界要逐刻请求控制权直到拿到；还没有目标时也守得住角色。
                startupAutomationPending = automationOnJoin;
            } else if (minecraft.level == null || ServerLinkSession.isOfflineReplay(minecraft)) {
                leaveWorld();
            }
            if (worldScope[0] != null) updateGoalHandover(worldScope[0]);
        }

        private void updateGoalHandover(WorldScope scope) {
            if (!scope.goalsReady()) {
                // 交接期间不能把上一端已经做完的事拿出来继续做。
                if (publishingGoalRuns != null) {
                    goals.leaveWorld();
                    publishingGoalRuns = null;
                    taskEvents.restart();
                }
                return;
            }
            if (publishingGoalRuns != null) return;
            var publishing = new EventPublishingGoalRunStore(
                    new SettlesReservations(new NotesGoalGains(ActionScopedEventSink.flushing(scope, scope.goalRuns()),
                            itemsInUse), reserved), taskEvents, selfBriefs, readySteps);
            goals.enterWorld(scope.memory(), publishing);
            publishingGoalRuns = publishing;
            chatEvents.wakeReaders();
        }

        // 离开世界：没做完的目标停手存成暂停（下次进这个世界时恢复），再把世界记忆里还没存盘的改动写下去，最后丢掉现场；
        // 不让目标跟进下一个世界接着跑。方块扫描索引按维度名分开，不清空的话下一个世界的同名维度会读到上一个世界的命中。
        private void leaveWorld() {
            // 换世界、断线：没发出的挨打片段丢掉，维度与天色基准重来。
            if (hurtEpisodes != null) hurtEpisodes.forget();
            if (nonverbal != null) nonverbal.forget();
            if (othersBlockUse != null) othersBlockUse.forget();
            dimensionChanges.forget();
            skyChanges.forget();
            // 没到点的计时属于刚离开的那个世界，不跟到下一个；预留与正要用的东西一并清掉，不跨世界残留。
            timers.clear();
            reserved.detach();
            itemsInUse.clear();
            publishingGoalRuns = null;
            if (worldScope[0] != null) {
                WorldScope leaving = worldScope[0];
                goals.leaveWorld();
                // leave 内部先同步冲刷并停掉世界记忆与目标运行写盘线程，再推送同步并释放文档库长连接。
                leaving.leave();
                blockScans.dropAll();
                // 先摘掉现场再叫醒读事件的一方：被叫醒的那一页读到的已经是"不在世界里"。
                worldScope[0] = null;
                // 聊天流在离开时换新：下一个世界登录后最早几条消息（谁进来了）可能比现场建好还早到，进世界时再换会把它们冲掉。
                chatEvents.restart();
                // 任务事件流不在离开时换新（离开前停手的暂停事件还没读）：只叫醒挂着等的，让它当场看到退出了世界。
                taskEvents.wakeReaders();
            }
            // 预览的蓝图属于刚离开的那个世界，不跟到下一个。
            blueprintOverlay.hide();
            worldScope[0] = null;
        }

        // 此刻主目标运行的编号：靠近记得的"从这里到不了"按它分开，换了目标就失效。
        private OptionalLong mainGoalRun() {
            return goals == null ? OptionalLong.empty()
                    : goals.mainGoal().map(run -> OptionalLong.of(run.id())).orElse(OptionalLong.empty());
        }

        // 主目标在推进：在跑或在等 LLM 回答（sequence 跑到哪一步都算）；被暂停的不算，暂停可能一停很久。
        private boolean goalUnderway() {
            return goals != null && goals.mainGoal().filter(run -> run.state() != GoalRunState.PAUSED).isPresent();
        }

        // beginTick 与 endTick 之间：先扫描感知与收发任务队列，再在拿到控制权时推进控制循环并落盘本刻输入。
        private void tickInWorld(Minecraft minecraft, PlayerContext current) {
            // 启动接管开关还欠着控制权时每刻请求一次；人按了 F8 就不再追着要。
            if (startupAutomationPending && playerControl.input().humanTookOver()) startupAutomationPending = false;
            if (startupAutomationPending) {
                playerControl.requestAutomationControl(current.localPlayer());
                if (playerControl.input().automationOwnsControls()) startupAutomationPending = false;
            }
            // 世界扫描：感知各读取接口读当刻的观察事实，整理进场景；顺序在控制循环之前。
            WorldScope scope = worldScope[0];
            if (scope != null) tickGuard.run("世界扫描", () -> { long t = System.nanoTime(); scope.observe(current, minecraft.level.getGameTime(), goalUnderway()); lastObserveNanos = System.nanoTime() - t; });
            long gameTick = minecraft.level.getGameTime();
            // 装备耐久的基准每刻扫一遍：打空事件到了才说得出坏的是哪一件。
            if (equipmentConfirmations != null) tickGuard.run("装备耐久基准", () -> equipmentConfirmations.observe(current.localPlayer()));
            // 提醒每刻看一遍角色：人自己玩的时候也照样看，LLM 该知道的事不因控制权换手断掉。
            if (reminders != null) tickGuard.run("提醒", () -> reminders.tick(current));
            // 挨打的片段到点发、维度变了发、天黑天亮下雨雨停发：人自己玩的时候也照样发。
            if (hurtEpisodes != null) tickGuard.run("挨打片段", () -> hurtEpisodes.tick(current));
            if (nonverbal != null) tickGuard.run("别人的肢体动作", () -> nonverbal.tick(current));
            if (othersBlockUse != null) tickGuard.run("别人操作机器", () -> othersBlockUse.tick(current));
            tickGuard.run("换维度", () -> dimensionChanges.tick(current));
            tickGuard.run("天色变化", () -> skyChanges.tick(current));
            tickGuard.run("自动睡觉期限", () -> survivalWiring.tick(gameTick, taskEvents));
            // 计时到点照样叫：人按 F8 接过角色时也发，计时是 LLM 自己的事。
            tickGuard.run("计时", () -> timers.tick(current));
            // 目标停滞每刻看一眼：太久没有任何事件、又没有终态的目标发一条提醒，受理方不用自己干等。
            if (publishingGoalRuns != null) tickGuard.run("目标停滞", publishingGoalRuns::tick);
            ClientTickContext tickContext = new ClientTickContext(gameTick, current);
            clientWork.drain(tickContext);
            // 每真实游戏刻推进跨刻等待的旁路只读目标（如等服务端 ME 网汇总的机器查看），不抢角色控制权。
            if (goals != null) tickGuard.run("旁路目标", () -> goals.tickAside(tickContext));
            boolean owned = playerControl.input().automationOwnsControls();
            if (owned != automationOwned) {
                // 控制权换手记一行：目标挂着不动时，先分清是没交给自动化，还是交了却没推进。
                LOG.info(owned ? "自动化拿到角色控制权，控制循环开始推进" : "角色控制权回到玩家手上，控制循环停下");
                automationOwned = owned;
                // 人收回角色：正在走的路线立刻撤掉，引擎不再改走路朝向，人按 W 就朝视角方向走；交回后接着走。
                if (!owned) walks.humanTookPlayer();
                else walks.automationTookPlayer();
            }
            // 闲时看在控制循环之前推进：新目标或临时任务这一刻要用角色，它先收手，任务这一刻照常开始。
            if (scope != null) {
                tickGuard.run("闲时看", () -> scope.idleLooking().tick(new ClientTickContext(gameTick, current),
                        lookingAvailability(owned)));
                tickGuard.run("死亡不掉落", scope::readKeepInventory);
            }
            if (owned) {
                // 主任务被临时任务带离原地、回不去：目标挂成暂停并发事件，LLM 才知道身体停着。
                // 控制循环外面也兜一层：任务里的异常内核自己收，需求判断这类出错只跳过这一刻。
                tickGuard.run("控制循环", () -> { long t = System.nanoTime();
                    ControlLoop.Decision decision = controlLoop.tick(new ClientTickContext(gameTick, current));
                    if (decision instanceof ControlLoop.Decision.Parked parked && goals != null) {
                        goals.mainParked(parked.where());
                    }
                    if (scope != null) pointAtFinished(scope, decision);
                    lastControlLoopNanos = System.nanoTime() - t;
                });
            }
            // 本刻输入无论前面谁出错都要写进角色并收尾这一刻的控制边界。
            playerControl.endTick(current);
        }

        // 闲时看此刻能不能用角色：人按了 F8、临时任务占着、主任务在推进都不行；栈空着转头、开界面都行；
        // 主目标在等回答或被暂停时只能转头，手上的任务停在哪就是哪。
        private IdleLooking.Availability lookingAvailability(boolean owned) {
            if (!owned || controlLoop.occupyingTemporaryTask() != null) return IdleLooking.Availability.TAKEN;
            if (controlLoop.currentTask() == null) return IdleLooking.Availability.FREE;
            GoalRunState state = goals == null ? null : goals.mainGoal().map(GoalRun::state).orElse(null);
            return state == GoalRunState.AWAITING_ANSWER || state == GoalRunState.PAUSED
                    ? IdleLooking.Availability.HEAD_ONLY : IdleLooking.Availability.TAKEN;
        }

        // 主目标这一刻做完、结果指着世界里的地方（find 找到的东西）：角色闲下来时顺着看过去。
        private static void pointAtFinished(WorldScope scope, ControlLoop.Decision decision) {
            if (decision instanceof ControlLoop.Decision.Advanced advanced && advanced.interrupting() == null
                    && advanced.finished() != null && advanced.finished().details() instanceof PointsAt points) {
                WhatWasRead pointed = WhatWasRead.pointedAt(points);
                if (pointed != null) scope.idleLooking().justRead(pointed);
            }
        }

        @Override public void stopping() {
            playerControl.shutdown();
            blockScans.dropAll();
            leaveWorld();
            if (walks != null) walks.close();
            mcp.stop();
            LOG.info("{} 客户端即将退出", ModIdentity.NAME);
        }

        @Override public void serverLinkReceived(Minecraft minecraft, String json) { session.received(minecraft, json); }

        @Override public void serverLinkDisconnected(Minecraft minecraft) {
            // 直接重连可能在两次客户端刻之间完成，不能等下一刻看到空世界才撤下前一角色。
            try {
                if (worldScope[0] != null) leaveWorld();
            } finally {
                session.disconnected(minecraft);
            }
        }

        // 聊天栏收到玩家说的话：认出发言人、私聊与自己的回显后记进聊天流；不在世界里时没有角色，不记。
        @Override public void playerChatReceived(Minecraft minecraft, Component line, Component content, UUID senderId,
                                                 String sender, ChatType.Bound chatType) {
            // 离线回放播放的历史聊天不录入事件流，避免退出回放后残留到下一趟真实游戏。
            if (minecraft.player == null || ServerLinkSession.isOfflineReplay(minecraft)) return;
            ClientReceivedChat.player(minecraft, line, content, senderId, sender, chatType).ifPresent(chatEvents::append);
            // 有人在聊天里说话：角色闲着时转过去看他；自己说的回显不算。
            if (worldScope[0] != null && senderId != null && !senderId.equals(minecraft.player.getUUID())) {
                worldScope[0].idleLooking().someoneSpoke(senderId);
            }
        }

        // 服务器的系统消息全收（进出、死亡播报、公告、命令反馈），动作栏提示不算聊天；
        // 没有签名的服务器转来的公屏聊天读成那个玩家说的话，角色自己说话的回显不记。
        @Override public void systemMessageReceived(Minecraft minecraft, Component message, boolean actionBar) {
            if (minecraft.player == null || ServerLinkSession.isOfflineReplay(minecraft)) return;
            ClientReceivedChat.system(minecraft, message, actionBar).ifPresent(chatEvents::append);
        }
    }
}
