// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.List;
import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;

/** 拿到物品测试（ItemAcquisitionTest）的来源替身：套一层要工具的来源、只答一样东西的来源、嵌套备料的来源，替身行为只在这一处定义。 */
final class ItemAcquisitionTestDoubles {

    static final Permissions PERMISSIONS = Permissions.DEFAULT;

    /**
     * 一层套一层要东西的来源替身：要原木先要一把斧头，要斧头先要木板，要木板那一刻记下做法不吃的外层与整条推进链。
     * asTool 为真时斧头按备工具去要，为假时当普通原料去要。
     */
    static final class ToolChainSource implements ItemSource {
        static final String LOG = "minecraft:oak_log";
        static final String AXE = "minecraft:wooden_axe";
        static final String PLANKS = "minecraft:oak_planks";
        private final ItemAcquisition[] engine;
        private final FakeBackpack backpack;
        private final List<List<String>> outerSeen;
        private final List<List<String>> chainSeen;
        private final boolean asTool;

        ToolChainSource(ItemAcquisition[] engine, FakeBackpack backpack, List<List<String>> outerSeen,
                List<List<String>> chainSeen, boolean asTool) {
            this.engine = engine;
            this.backpack = backpack;
            this.outerSeen = outerSeen;
            this.chainSeen = chainSeen;
            this.asTool = asTool;
        }

        @Override public String describe() {
            return "替身";
        }

        @Override public AcquireVia via() {
            return AcquireVia.CRAFT;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            return new SourceQuote.Offer("替身", request.count(), new AcquisitionCost(1, 1), null);
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            String wanted = request.wanted().itemId();
            ItemRequest inner = switch (wanted) {
                case LOG -> new ItemRequest(WantedItem.ofItem(AXE), 1, "备斧头");
                case AXE -> new ItemRequest(WantedItem.ofItem(PLANKS), 3, "斧头的木板");
                default -> null;
            };
            return Optional.of(new Action() {
                private Action fetching;

                // 先把里层要的弄到，再把自己这一样放进背包；最里层（木板）放进去之前记下此刻看得见的两段。
                @Override public ActionStatus tick(TickContext tick) {
                    if (inner != null) {
                        if (fetching == null) {
                            fetching = asTool && wanted.equals(LOG)
                                    ? engine[0].actionForTool(inner, PERMISSIONS, null)
                                    : engine[0].actionFor(inner, PERMISSIONS);
                        }
                        ActionStatus status = fetching.tick(tick);
                        if (!(status instanceof ActionStatus.Done)) return status;
                    } else {
                        outerSeen.add(engine[0].outerWanted().stream().map(r -> r.wanted().itemId()).toList());
                        chainSeen.add(engine[0].inProgress().stream().map(r -> r.wanted().itemId()).toList());
                    }
                    backpack.add(wanted, request.count());
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "弄" + wanted;
                }
            });
        }
    }

    /** 只答一样东西的来源：别的东西问它一律说没有，好让嵌套的请求落到指定的来源上。 */
    record OnlyFor(String itemId, ItemSource inner) implements ItemSource {
        @Override public String describe() {
            return inner.describe();
        }

        @Override public AcquireVia via() {
            return inner.via();
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            return request.wanted().specifier().equals(itemId) ? inner.quote(request, context)
                    : new SourceQuote.Unavailable(inner.describe(), "只管 " + itemId);
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            return inner.begin(request, offer, context);
        }
    }

    /**
     * 做东西的来源替身：只答一样东西，动手后在推进里回引擎要一样原料（像合成来源备料那样），
     * 把那一下的结局记下来再收场。
     */
    static final class NestingSource implements ItemSource {
        private final String produces;
        private final ItemRequest nested;
        ItemAcquisition engine;
        ActionStatus nestedEnding;

        NestingSource(String produces, ItemRequest nested) {
            this.produces = produces;
            this.nested = nested;
        }

        @Override public String describe() {
            return "自己做";
        }

        @Override public AcquireVia via() {
            return AcquireVia.CRAFT;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            return request.wanted().specifier().equals(produces)
                    ? new SourceQuote.Offer("自己做", request.count(), new AcquisitionCost(1, 1), null)
                    : new SourceQuote.Unavailable("自己做", "只做 " + produces);
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            Action fetching = engine.actionFor(nested, context.permissions());
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext tick) {
                    ActionStatus status = fetching.tick(tick);
                    if (!(status instanceof ActionStatus.Running)) nestedEnding = status;
                    return status instanceof ActionStatus.Running ? status : ActionStatus.done();
                }

                @Override public String describe() {
                    return "备料";
                }
            });
        }
    }
}
