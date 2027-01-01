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
package mekhq.campaign.market.unitMarket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import mekhq.campaign.Campaign;
import mekhq.campaign.campaignOptions.CampaignOption;
import mekhq.campaign.campaignOptions.CampaignOptions;
import mekhq.campaign.parts.Part;
import mekhq.campaign.parts.missing.MissingPart;
import mekhq.campaign.unit.Unit;
import mekhq.campaign.universe.PlanetarySystem;
import org.junit.jupiter.api.Test;

class MercenaryAuctionSalesTest {
    @Test
    void appraisalRewardsSuccessAndBoundsMarketPrice() {
        assertEquals(0.90, MercenaryAuctionSales.appraisedMultiplier(-6), 1e-9);
        assertEquals(0.925, MercenaryAuctionSales.appraisedMultiplier(-1), 1e-9);
        assertEquals(0.95, MercenaryAuctionSales.appraisedMultiplier(0), 1e-9);
        assertEquals(0.975, MercenaryAuctionSales.appraisedMultiplier(1), 1e-9);
        assertEquals(1.00, MercenaryAuctionSales.appraisedMultiplier(6), 1e-9);
    }

    @Test
    void brokerageUsesActualMarketPriceLessCommission() {
        assertEquals(0.81, MercenaryAuctionSales.brokerMultiplier(90), 1e-9);
        assertEquals(0.855, MercenaryAuctionSales.brokerMultiplier(95), 1e-9);
        assertEquals(0.90, MercenaryAuctionSales.brokerMultiplier(100), 1e-9);
    }

    @Test
    void onlyIntactAvailableOwnedUnitsAtHiringHallsQualify() {
        Campaign campaign = mock(Campaign.class);
        CampaignOptions options = new CampaignOptions();
        options.set(CampaignOption.SELL_UNITS, true);
        LocalDate date = LocalDate.of(3050, 9, 30);
        PlanetarySystem system = mock(PlanetarySystem.class);
        Unit unit = mock(Unit.class);
        UUID id = UUID.randomUUID();
        when(campaign.getCampaignOptions()).thenReturn(options);
        when(campaign.getLocalDate()).thenReturn(date);
        when(campaign.getUnit(id)).thenReturn(unit);
        when(unit.getId()).thenReturn(id);
        when(unit.getCurrentSystem()).thenReturn(system);
        when(unit.isAvailable()).thenReturn(true);
        when(unit.isOnPlanet()).thenReturn(true);
        when(unit.isFunctional()).thenReturn(true);
        when(unit.getParts()).thenReturn(List.of());
        when(system.isHiringHall(date)).thenReturn(true);
        assertTrue(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));

        when(unit.isDamaged()).thenReturn(true);
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
        when(unit.isDamaged()).thenReturn(false);

        when(unit.getParts()).thenReturn(List.of(mock(MissingPart.class)));
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
        Part damagedPart = mock(Part.class);
        when(damagedPart.needsFixing()).thenReturn(true);
        when(unit.getParts()).thenReturn(List.of(damagedPart));
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
        when(unit.getParts()).thenReturn(List.of());

        when(unit.isAvailable()).thenReturn(false);
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
        when(unit.isAvailable()).thenReturn(true);
        when(system.isHiringHall(date)).thenReturn(false);
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
        when(system.isHiringHall(date)).thenReturn(true);
        options.set(CampaignOption.SELL_UNITS, false);
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
        options.set(CampaignOption.SELL_UNITS, true);
        when(campaign.getUnit(id)).thenReturn(null);
        assertFalse(MercenaryAuctionSales.canSellUnitAtMercenaryAuction(campaign, unit));
    }
}
