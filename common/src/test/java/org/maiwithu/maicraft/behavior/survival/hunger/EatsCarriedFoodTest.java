// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.hunger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.ReadsFoodValues;

/** 饿了挑身上哪件吃：正要用的那几件只在趁空当垫一口时绕开，伤得重、饿到不能疾跑就照吃。 */
class EatsCarriedFoodTest {

    /** 身上只有一块生羊肉，而且它是正要用的（上一个目标刚拿到、手上这件事要交）。 */
    private final BackpackView backpack = new BackpackView() {
        @Override public List<BackpackStack> stacks() {
            return List.of(new BackpackStack("minecraft:mutton", 1, 64, false, true, false, false));
        }

        @Override public int usedSlots() { return 1; }

        @Override public int totalSlots() { return 36; }
    };
    private final ReadsFoodValues foods = id -> id.equals("minecraft:mutton")
            ? Optional.of(new ReadsFoodValues.FoodValue(id, 2, 1.2f, 1.6f, false, List.of()))
            : Optional.empty();
    private final ItemsToKeep keeps = id -> id.equals("minecraft:mutton") ? 1 : 0;
    private final EatsCarriedFood moves = new EatsCarriedFood(backpack, foods, item -> Optional.empty(), null, keeps);

    @Test
    void 正要用的口粮_趁空当垫一口时不吃() {
        // 掉了几颗心、饱食度 14：只是趁空当垫一口，不动目标正要用的那块。
        assertFalse(moves.carriesBite(new HungerNeed.Facts(14, false, 0, true, false, 0)));
    }

    @Test
    void 正要用的口粮_伤得重或饿到不能疾跑时照吃() {
        // 10-15 直播 21:25:43：三颗心、饱食度 12，上一个目标拿到的那块生羊肉被留着，去烤熟肉又被怪打断。
        assertTrue(moves.carriesBite(new HungerNeed.Facts(12, false, 0, true, true, 0)), "血不到一半先顾身体");
        assertTrue(moves.carriesBite(new HungerNeed.Facts(HungerNeed.SPRINT_FLOOR, false, 0)), "饿到不能疾跑照吃");
    }
    @Test
    void 伤得重又只有腐肉_吃了不到回血线也先吃_会中毒的不吃() {
        // 实机 11-03：八点血、饱食度 8，身上只有腐肉、生鸡肉和蜘蛛眼，一口不吃跑去抓鱼，下水淹死。
        // 腐肉加 4 到不了回血线 18 也先吃；蜘蛛眼会中毒，不算。
        BackpackView junkOnly = new BackpackView() {
            @Override public List<BackpackStack> stacks() {
                return List.of(new BackpackStack("minecraft:spider_eye", 2, 64, false, true, false, false),
                        new BackpackStack("minecraft:rotten_flesh", 3, 64, false, true, false, false));
            }

            @Override public int usedSlots() { return 2; }

            @Override public int totalSlots() { return 36; }
        };
        ReadsFoodValues values = id -> switch (id) {
            case "minecraft:rotten_flesh" -> Optional.of(new ReadsFoodValues.FoodValue(id, 4, 0.8f, 1.6f, false,
                    List.of(new ReadsFoodValues.FoodEffect("minecraft:hunger", false))));
            case "minecraft:spider_eye" -> Optional.of(new ReadsFoodValues.FoodValue(id, 2, 3.2f, 1.6f, false,
                    List.of(new ReadsFoodValues.FoodEffect("minecraft:poison", false))));
            default -> Optional.empty();
        };
        EatsCarriedFood hurtMoves = new EatsCarriedFood(junkOnly, values, item -> Optional.empty(), null, id -> 0);

        HungerNeed.Facts badlyHurt = new HungerNeed.Facts(8, false, 0, true, true, 4);
        assertTrue(hurtMoves.carriesBite(badlyHurt));
        // 腐肉和蜘蛛眼混着带：挑腐肉，有毒的轮不到。
        assertEquals(Optional.of("minecraft:rotten_flesh"),
                FoodPicker.autoPick(FoodPicker.everything(junkOnly.stacks(), values)));
        assertFalse(hurtMoves.carriesBite(new HungerNeed.Facts(8, false, 0, true, false, 4)), "只是掉了点血不吃腐肉");
        BackpackView poisonOnly = new BackpackView() {
            @Override public List<BackpackStack> stacks() {
                return List.of(new BackpackStack("minecraft:spider_eye", 2, 64, false, true, false, false));
            }

            @Override public int usedSlots() { return 1; }

            @Override public int totalSlots() { return 36; }
        };
        EatsCarriedFood poisonMoves = new EatsCarriedFood(poisonOnly, values, item -> Optional.empty(), null, id -> 0);
        assertFalse(poisonMoves.carriesBite(new HungerNeed.Facts(8, false, 0, true, true, 0)), "会中毒的不吃");
    }

    @Test
    void 预留压着的土豆不当零食_有别的吃的就吃别的() {
        // 场次 100：预留"土豆留 10"留着引猪，身上还有面包——不管饿到哪一档，
        // 有不受预留约束的替代食物时反射都吃替代的，不动预留的土豆。
        BackpackView reservedAndSpare = new BackpackView() {
            @Override public List<BackpackStack> stacks() {
                return List.of(new BackpackStack("minecraft:potato", 10, 64, false, true, false, false),
                        new BackpackStack("minecraft:bread", 2, 64, false, true, false, false));
            }

            @Override public int usedSlots() { return 2; }

            @Override public int totalSlots() { return 36; }
        };
        ReadsFoodValues values = id -> switch (id) {
            case "minecraft:potato" -> Optional.of(new ReadsFoodValues.FoodValue(id, 1, 0.6f, 1.6f, false, List.of()));
            case "minecraft:bread" -> Optional.of(new ReadsFoodValues.FoodValue(id, 5, 6.0f, 1.6f, false, List.of()));
            default -> Optional.empty();
        };
        ItemsToKeep potatoReserved = id -> id.equals("minecraft:potato") ? 10 : 0;
        EatsCarriedFood reflex = new EatsCarriedFood(reservedAndSpare, values, item -> Optional.empty(), null,
                potatoReserved);

        // 趁空当垫一口（饱食 14）：预留的不算口粮，面包还在，该吃。
        assertTrue(reflex.carriesBite(new HungerNeed.Facts(14, false, 0)));
        // 饿到不能疾跑（SOON）：先吃不留的，挑中的还是面包，不碰预留的土豆。
        assertEquals(Optional.of("minecraft:bread"), FoodPicker.keptLast(reservedAndSpare.stacks(), values,
                potatoReserved, carried -> FoodPicker.forHunger(carried, HungerNeed.SPRINT_FLOOR, false)));
    }

    @Test
    void 口粮全被预留压着_非紧急不吃_饿到不能疾跑按保命动预留的() {
        // 场次 100 20:15:32：预留"土豆留 10"、身上正好 10 个、没有别的吃的——
        // 非紧急时预留的不算口粮，反射不插，由吃饭任务去弄吃的；饱食度掉到疾跑线才按保命例外动预留的，
        // 动的那口在目标结算时带 from_reserved 如实记账。
        BackpackView potatoOnly = new BackpackView() {
            @Override public List<BackpackStack> stacks() {
                return List.of(new BackpackStack("minecraft:potato", 10, 64, false, true, false, false));
            }

            @Override public int usedSlots() { return 1; }

            @Override public int totalSlots() { return 36; }
        };
        ReadsFoodValues values = id -> "minecraft:potato".equals(id)
                ? Optional.of(new ReadsFoodValues.FoodValue(id, 1, 0.6f, 1.6f, false, List.of()))
                : Optional.empty();
        ItemsToKeep potatoReserved = id -> id.equals("minecraft:potato") ? 10 : 0;
        EatsCarriedFood reflex = new EatsCarriedFood(potatoOnly, values, item -> Optional.empty(), null,
                potatoReserved);

        // 只是没吃饱（饱食 7，还在疾跑线上）：预留的一个不动。
        assertFalse(reflex.carriesBite(new HungerNeed.Facts(7, false, 0)));
        // 饿到不能疾跑：先顾身体，动预留的土豆。
        assertTrue(reflex.carriesBite(new HungerNeed.Facts(HungerNeed.SPRINT_FLOOR, false, 0)));
    }

    @Test
    void 身上只有可烹饪生鱼_平时不生吃_真正挨饿或重伤回血才应急吃() {
        BackpackView rawFishOnly = new BackpackView() {
            @Override public List<BackpackStack> stacks() {
                return List.of(new BackpackStack("minecraft:cod", 2, 64, false, true, false, false));
            }

            @Override public int usedSlots() { return 1; }
            @Override public int totalSlots() { return 36; }
        };
        ReadsFoodValues values = id -> "minecraft:cod".equals(id)
                ? Optional.of(new ReadsFoodValues.FoodValue(id, 2, 0.4f, 1.6f, false, List.of(), true))
                : Optional.empty();
        EatsCarriedFood fishMoves = new EatsCarriedFood(rawFishOnly, values, item -> Optional.empty(), null, id -> 0);

        // 非紧急状态（饱食 18、饱食 11 且未重伤）：不生啃生鱼。
        assertFalse(fishMoves.carriesBite(new HungerNeed.Facts(18, false, 0)));
        assertFalse(fishMoves.carriesBite(new HungerNeed.Facts(11, false, 0, true, false, 0)));
        // 真正挨饿（SOON / NOW）或重伤急需回血且无熟食：允许应急生吃生鱼。
        assertTrue(fishMoves.carriesBite(new HungerNeed.Facts(HungerNeed.SPRINT_FLOOR, false, 0)));
        assertTrue(fishMoves.carriesBite(new HungerNeed.Facts(0, true, 0)));
        assertTrue(fishMoves.carriesBite(new HungerNeed.Facts(11, false, 0, true, true, 0)));
    }
}
