// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashLink;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashedCreature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 起步认"我牵着谁"：按拴绳连接挑随行实体，栏结上的单列，多头并牵按最远的一只控速。 */
class LeashCompanionTest {

    private static final UUID PIG = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COW = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SELF = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID KNOT = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    private static LeashedCreature leashed(UUID id, UUID holder, boolean holderIsSelf, boolean knot, double distance) {
        return new LeashedCreature(id, "minecraft:pig", "1, 64, 2",
                holder == null ? null : new LeashLink(holder, knot, distance), holderIsSelf);
    }

    @Test
    void animalsLeashedToSelfAreCompanionsAndOthersAreNot() {
        // 拴绳者是本人的算随行；拴在别人手里的、没被拴着的都不算。
        LeashCompanion.Selection selection = LeashCompanion.scan(List.of(
                leashed(PIG, SELF, true, false, 3),
                leashed(COW, OTHER, false, false, 2),
                leashed(KNOT, null, false, false, 4)));
        assertEquals(1, selection.led().size());
        assertEquals(PIG, selection.led().get(0).entityId());
        assertTrue(selection.onKnot().isEmpty());
    }

    @Test
    void knotTetheredAnimalsAreListedSeparatelyWithoutBecomingCompanions() {
        // 拴在栏结上的动物不随行：单列出来提醒一句，不进控速与终态判断。
        LeashCompanion.Selection selection = LeashCompanion.scan(List.of(
                leashed(PIG, KNOT, false, true, 3),
                leashed(COW, SELF, true, false, 2)));
        assertEquals(1, selection.led().size());
        assertEquals(COW, selection.led().get(0).entityId());
        assertEquals(1, selection.onKnot().size());
        assertEquals(PIG, selection.onKnot().get(0).entityId());
        assertTrue(selection.onKnot().get(0).link().holderIsFenceKnot());
    }

    @Test
    void farthestCompanionWinsForPacingAndFinishing() {
        // 多头并牵：按离得最远的那只控速与判断终态。
        LeashCompanion.Selection selection = LeashCompanion.scan(List.of(
                leashed(PIG, SELF, true, false, 2),
                leashed(COW, SELF, true, false, 5)));
        assertEquals(COW, LeashCompanion.farthest(selection.led()).orElseThrow().entityId());
        assertEquals(5, LeashCompanion.farthest(selection.led()).orElseThrow().distance());
    }
}
