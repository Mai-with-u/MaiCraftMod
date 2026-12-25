// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.ability.sleep.SleepModule;
import org.maiwithu.maicraft.behavior.travel.planning.DestinationResolver;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;

/**
 * 睡觉这一段的登记：选床、放自带床、现做一张、白天备床与夜间自动休息都从这里接。
 */
final class SleepWiring {

    private SleepWiring() {}

    /** 登记睡觉能力，并把夜晚这项生存需求的"今晚有没有床"与"找空当去睡"接上同一份判断与任务。 */
    static void register(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        SleepModule sleepModule = new SleepModule(deps.character().context(), deps.world().blockScans(),
                deps.guards().protection(), deps.character().backpack(), deps.character().offhand(),
                deps.hands().interactions(), shared.bringClose(), shared.collects(), deps.world().memory(),
                new DestinationResolver(deps.travel().travelWorld(), deps.world().memory(),
                        new SceneSeenTargets(deps.world()::scene)),
                shared.innerNeeds(), shared.refusals()::shownMessage, deps.survivalWiring().autoSleep(),
                deps.world().blockSight(), deps.world().respawnPoint()::read, deps.stores().experience().trips(),
                deps.stores().experience().collector());
        registry.register(sleepModule);
        deps.survivalWiring().attach(sleepModule.bedAvailability(), sleepModule, sleepModule, sleepModule::tonightsBed);
    }
}
