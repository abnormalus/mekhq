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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CampaignSessionTest {
    private static final String DATE = "3050-09-30";
    private CampaignSession session;
    private CampaignSession.Enrollment guest;
    private FakeCampaign campaign;

    private static class FakeCampaign implements CampaignSession.CampaignAccess {
        CampaignSession.Offer offer = new CampaignSession.Offer(UUID.randomUUID(), "Vehicle", "Mercenary", "100", 2);
        int purchases;

        @Override
        public CampaignSession.Snapshot snapshot() {
            return new CampaignSession.Snapshot("Test company", DATE, "1000", List.of(),
                  offer == null ? List.of() : List.of(offer));
        }

        @Override
        public boolean purchase(CampaignSession.Offer expected, String date) {
            if (!DATE.equals(date) || !expected.equals(offer)) {
                return false;
            }
            purchases++;
            offer = null;
            return true;
        }
    }

    @BeforeEach
    void initialize() {
        campaign = new FakeCampaign();
        session = new CampaignSession(campaign, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        guest = session.enroll("Guest");
    }

    private UUID guestId() {
        return session.guests().getFirst().id();
    }

    private CampaignSession.Proposal suggest() {
        return session.suggest(guest.token(), guest.csrf(), campaign.offer.id(), DATE, campaign.offer.price());
    }

    @Test
    void passwordEnrollmentDoesNotGrantAccess() {
        assertNull(session.view(guest.token()).snapshot());
        assertThrows(SecurityException.class, this::suggest);
        session.authorize(guestId(), false);
        assertEquals("Test company", session.view(guest.token()).snapshot().title());
        assertThrows(SecurityException.class, this::suggest);
        session.revoke(guestId());
        assertThrows(SecurityException.class, () -> session.view(guest.token()));
    }

    @Test
    void proposalsRequirePermissionAndValidCsrfAndOnlyHostDecisionSpends() {
        session.authorize(guestId(), true);
        assertThrows(SecurityException.class, () -> session.suggest(guest.token(), "wrong", campaign.offer.id(), DATE, "100"));
        var proposal = suggest();
        assertEquals(proposal.id(), suggest().id());
        assertEquals(0, campaign.purchases);
        assertEquals(CampaignSession.Status.APPROVED, session.decide(proposal.id(), true));
        assertEquals(CampaignSession.Status.APPROVED, session.decide(proposal.id(), true));
        assertEquals(1, campaign.purchases);
    }

    @Test
    void changedOfferAndRevokedPermissionCannotBeApproved() {
        session.authorize(guestId(), true);
        var original = suggest();
        campaign.offer = new CampaignSession.Offer(campaign.offer.id(), "Vehicle", "Mercenary", "200", 2);
        assertEquals(CampaignSession.Status.STALE, session.decide(original.id(), true));
        assertThrows(IllegalArgumentException.class, () -> session.suggest(guest.token(), guest.csrf(),
              campaign.offer.id(), DATE, "100"));
        var newProposal = suggest();
        session.authorize(guestId(), false);
        assertEquals(CampaignSession.Status.REJECTED, session.decide(newProposal.id(), true));
        assertEquals(0, campaign.purchases);
    }

    @Test
    void secondGuestCannotPurchaseAlreadyConsumedOffer() {
        session.authorize(guestId(), true);
        var first = suggest();
        var other = session.enroll("Other");
        session.authorize(session.guests().getLast().id(), true);
        var second = session.suggest(other.token(), other.csrf(), campaign.offer.id(), DATE, campaign.offer.price());
        assertEquals(CampaignSession.Status.APPROVED, session.decide(first.id(), true));
        assertEquals(CampaignSession.Status.STALE, session.decide(second.id(), true));
        assertEquals(1, campaign.purchases);
    }
}
