// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 读配方原料时认出会返还容器的原料（牛奶桶合成后还给空桶），不返还的原料留空。 */
class RecipeContainerReturnTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 牛奶桶这类原料读得出返还的空桶_不返还的原料为空() {
        assertEquals("minecraft:bucket", RegistryRecipeReads.returnedBy(Ingredient.of(Items.MILK_BUCKET)));
        assertNull(RegistryRecipeReads.returnedBy(Ingredient.of(Items.OAK_PLANKS)));
    }
}
