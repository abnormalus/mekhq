/*
 * Copyright (C) 2019-2026 The MegaMek Team. All Rights Reserved.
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
package mekhq.campaign.digitalGM.stratCon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import mekhq.campaign.mission.contract.ChaosContract;
import mekhq.campaign.mission.contract.contractData.ContractScheduleData;
import org.junit.jupiter.api.Test;

class StratConEssentialScheduleTest {
    private static final LocalDate START = LocalDate.of(3063, 11, 6);
    private static final LocalDate END = START.plusMonths(5);

    @Test
    void reserveOpportunitiesDoNotIncreasePaymentQuota() {
        assertEquals(7, StratConEssentialSchedule.targetCount(5, 10));
        assertEquals(22, StratConEssentialSchedule.targetCount(20, 10));
        assertEquals(5, StratConEssentialSchedule.targetCount(5, 0));
        assertEquals(0, StratConEssentialSchedule.targetCount(0, 10));

        ChaosContract contract = contract();
        StratConCampaignState state = new StratConCampaignState();
        for (int i = 0; i < 5; i++) {
            assertTrue(StratConEssentialSchedule.claimVictoryPayment(contract, state));
        }
        assertFalse(StratConEssentialSchedule.claimVictoryPayment(contract, state));
        assertEquals(5, state.getEssentialVictoriesPaid());
    }

    @Test
    void migrationDoesNotRerollEveryDay() {
        ChaosContract contract = contract();
        StratConCampaignState state = new StratConCampaignState();
        state.addStrategicScenarioSpawnDate(START.plusDays(8));
        StratConEssentialSchedule.reconcile(contract, state, START, 10);
        assertEquals(7, state.getStrategicScenarioSpawnDates().size());
        List<LocalDate> dates = List.copyOf(state.getStrategicScenarioSpawnDates());
        StratConEssentialSchedule.reconcile(contract, state, START.plusDays(1), 10);
        assertEquals(dates, state.getStrategicScenarioSpawnDates());
    }

    @Test
    void dueDatesRetainedUntilPlacementAndCatchupNotSameDay() {
        ChaosContract contract = contract();
        StratConCampaignState state = new StratConCampaignState();
        List<LocalDate> dates = new ArrayList<>(List.of(START.plusDays(3), START.plusDays(6)));
        assertNull(StratConEssentialSchedule.firstDue(dates, START));
        assertEquals(START.plusDays(3), StratConEssentialSchedule.firstDue(dates, START.plusDays(7)));
        assertEquals(2, dates.size());
        state.setLastEssentialOfferDate(START);
        assertFalse(StratConEssentialSchedule.canOfferToday(contract, state, START));
        assertTrue(StratConEssentialSchedule.canOfferToday(contract, state, START.plusDays(2)));
    }

    @Test
    void reserveDatesDisperseCluster() {
        List<LocalDate> dates = new ArrayList<>(List.of(START.plusDays(4), START.plusDays(4),
              START.plusDays(5), START.plusDays(61), START.plusDays(100)));
        StratConEssentialSchedule.paceDates(dates, START, END, 7, 7);
        assertEquals(7, dates.size());
        for (int i = 1; i < dates.size(); i++) {
            assertFalse(dates.get(i).isBefore(dates.get(i - 1).plusDays(7)));
        }
    }

    private ChaosContract contract() {
        ChaosContract contract = new ChaosContract();
        contract.setScheduleData(new ContractScheduleData(START, END, 5));
        contract.setScenarioSchedule(List.of(1, 1, 1, 1, 1));
        return contract;
    }
}
