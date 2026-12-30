/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MekHQ.
 *
 * MekHQ is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MekHQ is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MekHQ was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package mekhq.campaign.digitalGM.stratCon.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import megamek.common.bays.MekBay;
import megamek.common.units.AeroSpaceFighter;
import megamek.common.units.Mek;
import megamek.common.units.Tank;
import mekhq.campaign.Campaign;
import mekhq.campaign.force.Formation;
import mekhq.campaign.force.PlayerForce;
import mekhq.campaign.unit.Unit;
import org.junit.jupiter.api.Test;

class OrganicLiftTest {
    @Test
    void twelveMekBaysCarryThreeLancesButNotAFourth() {
        Unit ship = mock(Unit.class);
        OrganicLift.Slot slot = new OrganicLift.Slot(ship, "ship:0", new MekBay(12, 1, 1));
        Map<String, Double> used = new HashMap<>();
        for (int index = 0; index < 3; index++) {
            assertEquals(4, OrganicLift.allocate(lance(), List.of(slot), used).size());
        }
        assertEquals(12.0, used.get("ship:0"));
        assertTrue(OrganicLift.allocate(lance(), List.of(slot), used).isEmpty());
        assertEquals(12.0, used.get("ship:0"));
    }

    @Test
    void incompleteOrIncompatibleLoadDoesNotReserveCapacity() {
        OrganicLift.Slot slot = new OrganicLift.Slot(mock(Unit.class), "ship:0", new MekBay(4, 1, 1));
        Map<String, Double> used = new HashMap<>();
        List<Unit> mixed = new ArrayList<>(lance());
        Unit tank = mock(Unit.class);
        when(tank.getEntity()).thenReturn(mock(Tank.class));
        mixed.add(tank);
        assertTrue(OrganicLift.allocate(mixed, List.of(slot), used).isEmpty());
        assertTrue(used.isEmpty());
        assertEquals(4, OrganicLift.allocate(lance(), List.of(slot), used).size());
    }

    @Test
    void flightRollControlsArrivalAndBotch() {
        var success = OrganicLift.flightResult(2, 3, 5, 7);
        assertEquals(2, success.arrivalTurn());
        assertFalse(success.failed());
        var failed = OrganicLift.flightResult(2, 3, 5, 4);
        assertEquals(5, failed.arrivalTurn());
        assertTrue(failed.failed());
        assertFalse(failed.botched());
        var botch = OrganicLift.flightResult(1, 3, 2, 2);
        assertEquals(4, botch.arrivalTurn());
        assertTrue(botch.botched());
        assertTrue(botch.failed());
    }

    @Test
    void aerospaceHasIndependentFastArrival() {
        assertEquals(1, OrganicLift.aerospaceFlightResult(3, 4, 6).arrivalTurn());
        assertEquals(4, OrganicLift.aerospaceFlightResult(3, 4, 3).arrivalTurn());
    }

    @Test
    void attachedEscortsMustBeReadyAndFueled() {
        Campaign campaign = mock(Campaign.class);
        PlayerForce force = mock(PlayerForce.class);
        when(campaign.getPlayerForce()).thenReturn(force);
        Unit ship = mock(Unit.class);
        when(ship.getFormationId()).thenReturn(1);
        Formation formation = new Formation("DropShip and escorts");
        formation.setId(1);
        formation.setParentFormation(new Formation("Company"));
        when(force.getFormation(1)).thenReturn(formation);
        Unit fueled = fighter(100);
        Unit empty = fighter(0);
        Unit separate = fighter(100);
        for (Unit fighter : List.of(fueled, empty, separate)) {
            when(campaign.getUnit(fighter.getId())).thenReturn(fighter);
        }
        formation.addUnit(fueled.getId());
        formation.addUnit(empty.getId());

        assertEquals(List.of(ship, fueled), OrganicLift.escorts(campaign, ship));
    }

    private static Unit fighter(int fuel) {
        AeroSpaceFighter entity = new AeroSpaceFighter();
        entity.setFuel(fuel);
        Unit unit = mock(Unit.class);
        when(unit.getId()).thenReturn(UUID.randomUUID());
        when(unit.getEntity()).thenReturn(entity);
        when(unit.isAvailable()).thenReturn(true);
        when(unit.isFunctional()).thenReturn(true);
        when(unit.isFullyCrewed()).thenReturn(true);
        return unit;
    }

    private static List<Unit> lance() {
        List<Unit> units = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            Unit unit = mock(Unit.class);
            when(unit.getId()).thenReturn(UUID.randomUUID());
            when(unit.getEntity()).thenReturn(mock(Mek.class));
            units.add(unit);
        }
        return units;
    }
}
