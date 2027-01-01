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
package mekhq.campaign.multiplayer;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.swing.SwingUtilities;

import mekhq.campaign.Campaign;
import mekhq.campaign.market.unitMarket.UnitMarketOffer;

/**
 * The only boundary between the guest session and live campaign data.
 * Never export a Campaign, Entity, or save file; the browser receives just these scoped read models.
 * UnitMarketOffer has no persistent ID, so its opaque ID is valid only for that offer object in this session.
 */
public final class MekHQCampaignAccess implements CampaignSession.CampaignAccess {
    private final Campaign campaign;
    private final Map<UnitMarketOffer, UUID> offerIds = new IdentityHashMap<>();

    public MekHQCampaignAccess(Campaign campaign) {
        this.campaign = campaign;
    }

    private static void requireCampaignThread() {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Shared campaign access must run on the Swing event thread.");
        }
    }

    private List<UnitMarketOffer> currentOffers() {
        List<UnitMarketOffer> offers = List.copyOf(campaign.getUnitMarket().getOffers());
        offerIds.keySet().removeIf(previous -> offers.stream().noneMatch(current -> current == previous));
        return offers;
    }

    private CampaignSession.Offer view(UnitMarketOffer offer) {
        UUID id = offerIds.computeIfAbsent(offer, ignored -> UUID.randomUUID());
        return new CampaignSession.Offer(id, offer.getUnit().getName(), offer.getMarketType().toString(),
              offer.getPurchasePrice(campaign).toXmlString(), offer.getTransitDuration());
    }

    @Override
    public CampaignSession.Snapshot snapshot() {
        requireCampaignThread();
        return new CampaignSession.Snapshot(campaign.getPlayerForce().getName(), campaign.getLocalDate().toString(),
              campaign.getPlayerForce().getFunds().toAmountAndSymbolString(),
              campaign.getUnits().stream().map(unit ->
                    new CampaignSession.UnitView(unit.getName(), unit.isAvailable())).toList(),
              currentOffers().stream().filter(offer -> offer.getUnit() != null).map(this::view).toList());
    }

    @Override
    public boolean purchase(CampaignSession.Offer expected, String expectedDate) {
        requireCampaignThread();
        if (!campaign.getLocalDate().toString().equals(expectedDate)) {
            return false;
        }
        for (UnitMarketOffer offer : currentOffers()) {
            if (offer.getUnit() != null && view(offer).equals(expected)) {
                // Delegate all purchase rules, affordability checks, payment, delivery, and swindles.
                campaign.getUnitMarket().purchaseOffers(campaign, List.of(offer));
                // A consumed black-market offer can be a swindle; "approved" means processed, not delivered.
                return campaign.getUnitMarket().getOffers().stream().noneMatch(current -> current == offer);
            }
        }
        return false;
    }
}
