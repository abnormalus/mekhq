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

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Host-owned session state. This class knows nothing about Swing, sockets, or Campaign.
 * All calls are serialized by the host application on the campaign mutation thread.
 * The transport authenticates the join password before requesting an enrollment;
 * possession of a join password alone never grants campaign access.
 */
public final class CampaignSession {
    public enum Permission { VIEW, PROPOSE_PURCHASE }
    public enum Status { PENDING, APPROVED, REJECTED, STALE, FAILED }
    public record UnitView(String name, boolean available) { }
    public record Offer(UUID id, String name, String category, String price, int transitDays) { }
    public record Snapshot(String title, String date, String funds, List<UnitView> roster, List<Offer> offers) {
        public Snapshot {
            roster = List.copyOf(roster);
            offers = List.copyOf(offers);
        }
    }
    public record Proposal(UUID id, UUID guestId, String guestName, String date, Offer offer, Status status) {
        Proposal withStatus(Status next) {
            return new Proposal(id, guestId, guestName, date, offer, next);
        }
    }
    public record Guest(UUID id, String name, boolean approved, boolean canSuggest) { }
    public record Enrollment(String token, String csrf) { }
    public record GuestView(Guest guest, String csrf, Snapshot snapshot, List<Proposal> proposals) { }

    /** Only the host adapter may translate approved commands into campaign mutations. */
    public interface CampaignAccess {
        Snapshot snapshot();
        /** Return true if the existing procurement flow consumed the exact offer. */
        boolean purchase(Offer expectedOffer, String expectedDate);
    }

    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);
    private static final int MAX_GUESTS = 16;
    private static final int MAX_PROPOSALS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class Participant {
        final UUID id = UUID.randomUUID();
        final String name;
        final String csrf = randomToken();
        Instant lastSeen;
        EnumSet<Permission> permissions = EnumSet.noneOf(Permission.class);

        Participant(String name, Instant now) {
            this.name = name;
            lastSeen = now;
        }

        Guest view() {
            return new Guest(id, name, permissions.contains(Permission.VIEW),
                  permissions.contains(Permission.PROPOSE_PURCHASE));
        }
    }

    private final CampaignAccess campaign;
    private final Clock clock;
    private final Map<String, Participant> participants = new LinkedHashMap<>();
    private final Map<UUID, Proposal> proposals = new LinkedHashMap<>();

    public CampaignSession(CampaignAccess campaign, Clock clock) {
        this.campaign = Objects.requireNonNull(campaign);
        this.clock = Objects.requireNonNull(clock);
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public Enrollment enroll(String name) {
        expire();
        String displayName = name.strip();
        if (displayName.isEmpty() || displayName.length() > 40 || displayName.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Choose a display name of 1–40 characters.");
        }
        if (participants.size() >= MAX_GUESTS) {
            throw new IllegalStateException("Session is full.");
        }
        if (participants.values().stream().anyMatch(p -> p.name.equalsIgnoreCase(displayName))) {
            throw new IllegalArgumentException("That display name is already connected.");
        }
        var participant = new Participant(displayName, clock.instant());
        String token = randomToken();
        participants.put(token, participant);
        return new Enrollment(token, participant.csrf);
    }

    public List<Guest> guests() {
        expire();
        return participants.values().stream().map(Participant::view).toList();
    }

    public void authorize(UUID id, boolean canSuggest) {
        expire();
        participants.values().stream().filter(p -> p.id.equals(id)).findFirst().ifPresent(p -> {
            p.permissions = EnumSet.of(Permission.VIEW);
            if (canSuggest) {
                p.permissions.add(Permission.PROPOSE_PURCHASE);
            } else {
                rejectPending(p.id);
            }
        });
    }

    public void revoke(UUID id) {
        participants.values().removeIf(p -> p.id.equals(id));
        rejectPending(id);
    }

    private void rejectPending(UUID id) {
        proposals.replaceAll((key, proposal) -> proposal.guestId().equals(id) && proposal.status() == Status.PENDING
              ? proposal.withStatus(Status.REJECTED) : proposal);
    }

    private void expire() {
        Instant threshold = clock.instant().minus(IDLE_TIMEOUT);
        List<UUID> expired = participants.values().stream().filter(p -> !p.lastSeen.isAfter(threshold))
              .map(p -> p.id).toList();
        expired.forEach(this::revoke);
    }

    private Participant authenticate(String token) {
        expire();
        Participant participant = participants.get(token);
        if (participant == null) {
            throw new SecurityException("Session expired or revoked.");
        }
        participant.lastSeen = clock.instant();
        return participant;
    }

    public GuestView view(String token) {
        Participant p = authenticate(token);
        var snapshot = p.permissions.contains(Permission.VIEW) ? campaign.snapshot() : null;
        var ownProposals = proposals.values().stream().filter(proposal -> proposal.guestId().equals(p.id)).toList();
        return new GuestView(p.view(), p.csrf, snapshot, ownProposals);
    }

    /** Browser refreshes/retries cannot create another pending purchase for the same guest and offer. */
    public Proposal suggest(String token, String csrf, UUID offerId, String quotedDate, String quotedPrice) {
        Participant p = authenticate(token);
        if (!p.csrf.equals(csrf) || !p.permissions.contains(Permission.PROPOSE_PURCHASE)) {
            throw new SecurityException("Purchase proposals are not permitted.");
        }
        Snapshot current = campaign.snapshot();
        Offer offer = current.offers().stream().filter(o -> o.id().equals(offerId)).findFirst()
              .orElseThrow(() -> new IllegalArgumentException("Offer is no longer available."));
        if (!current.date().equals(quotedDate) || !offer.price().equals(quotedPrice)) {
            throw new IllegalArgumentException("Offer has changed. Refresh before proposing.");
        }
        for (Proposal existing : proposals.values()) {
            if (existing.guestId().equals(p.id) && existing.offer().equals(offer)
                  && existing.date().equals(current.date()) && existing.status() == Status.PENDING) {
                return existing;
            }
        }
        if (proposals.size() >= MAX_PROPOSALS) {
            throw new IllegalStateException("Proposal limit reached. Restart the session to clear its history.");
        }
        Proposal proposal = new Proposal(UUID.randomUUID(), p.id, p.name, current.date(), offer, Status.PENDING);
        proposals.put(proposal.id(), proposal);
        return proposal;
    }

    public List<Proposal> proposals() {
        expire();
        return List.copyOf(proposals.values());
    }

    public Status decide(UUID id, boolean approve) {
        expire();
        Proposal p = proposals.get(id);
        if (p == null) {
            throw new IllegalArgumentException("Unknown proposal.");
        }
        if (p.status() != Status.PENDING) {
            return p.status();
        }
        Status result = Status.REJECTED;
        if (approve) {
            // Re-read on the same campaign thread immediately before invoking the existing purchase service.
            Snapshot current = campaign.snapshot();
            if (!current.date().equals(p.date()) || !current.offers().contains(p.offer())) {
                result = Status.STALE;
            } else {
                // Mark before the side effect: even an exception must never allow a duplicate purchase.
                proposals.put(id, p.withStatus(Status.FAILED));
                result = campaign.purchase(p.offer(), p.date()) ? Status.APPROVED : Status.FAILED;
            }
        }
        proposals.put(id, p.withStatus(result));
        return result;
    }
}
