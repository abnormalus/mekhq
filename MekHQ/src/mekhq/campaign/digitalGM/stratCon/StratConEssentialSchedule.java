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

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import jakarta.annotation.Nullable;
import megamek.common.compute.Compute;
import mekhq.campaign.Campaign;
import mekhq.campaign.campaignOptions.CampaignOption;
import mekhq.campaign.mission.contract.AbstractContract;
import mekhq.campaign.digitalGM.stratCon.StratConContractDefinition.StrategicObjectiveType;

/** Reconciles paying scenario opportunities without rerolling a running contract's hidden dates. */
public final class StratConEssentialSchedule {
    private StratConEssentialSchedule() {
    }

    public static int targetCount(int baseline, @Nullable Integer percent) {
        int buffer = percent == null ? 10 : Math.max(0, Math.min(100, percent));
        if (baseline <= 0 || buffer == 0) {
            return Math.max(0, baseline);
        }
        return baseline + Math.max(2, (int) Math.ceil(baseline * buffer / 100.0));
    }

    public static @Nullable LocalDate firstDue(List<LocalDate> dates, LocalDate today) {
        return dates.stream().filter(date -> !date.isAfter(today)).min(LocalDate::compareTo).orElse(null);
    }

    public static int baselineCount(AbstractContract contract) {
        return contract.getScenarioSchedule().stream().mapToInt(Integer::intValue).sum();
    }

    /** Older saves have objectives but no ledger; count actual offers and completed objectives exactly once. */
    public static void seedLedger(StratConCampaignState state) {
        if (state.getEssentialScenariosOffered() != null && state.getEssentialVictoriesPaid() != null) {
            return;
        }
        int offered = 0;
        int paid = 0;
        for (StratConTrackState track : state.getTracks()) {
            for (StratConStrategicObjective objective : track.getStrategicObjectives()) {
                if (objective.getObjectiveType() == StrategicObjectiveType.SpecificScenarioVictory) {
                    offered++;
                    if (objective.getCurrentObjectiveCount() >= objective.getDesiredObjectiveCount()) {
                        paid++;
                    }
                }
            }
        }
        if (state.getEssentialScenariosOffered() == null) {
            state.setEssentialScenariosOffered(offered);
        }
        if (state.getEssentialVictoriesPaid() == null) {
            state.setEssentialVictoriesPaid(paid);
        }
    }

    public static boolean claimVictoryPayment(AbstractContract contract, StratConCampaignState state) {
        seedLedger(state);
        if (state.getEssentialVictoriesPaid() >= baselineCount(contract)) {
            return false;
        }
        state.setEssentialVictoriesPaid(state.getEssentialVictoriesPaid() + 1);
        return true;
    }

    public static void reconcile(Campaign campaign, AbstractContract contract, StratConCampaignState state,
          LocalDate today) {
        reconcile(contract, state, today, campaign.getCampaignOptions().get(
              CampaignOption.ESSENTIAL_SCENARIO_BUFFER_PERCENT));
    }

    static void reconcile(AbstractContract contract, StratConCampaignState state, LocalDate today,
          @Nullable Integer bufferPercent) {
        LocalDate start = contract.getStartDate();
        LocalDate end = contract.getEndingDate();
        if (start == null || end == null || !today.isBefore(end)) {
            return;
        }

        seedLedger(state);
        int baseline = baselineCount(contract);
        if (state.getEssentialVictoriesPaid() >= baseline) {
            state.getStrategicScenarioSpawnDates().clear();
            return;
        }

        int target = targetCount(baseline, bufferPercent);
        List<LocalDate> dates = state.getStrategicScenarioSpawnDates();
        int remaining = Math.max(0, target - state.getEssentialScenariosOffered());
        if (Objects.equals(state.getPacedEssentialTarget(), target) && dates.size() == remaining) {
            return;
        }

        LocalDate first = today.isBefore(start) ? start : today;
        paceDates(dates, first, end, remaining, minimumSpacing(start, end, target));
        state.setPacedEssentialTarget(target);
    }

    /** A preference for a few days between paying battles; scale it down for high-tempo contracts. */
    public static int minimumSpacing(LocalDate start, LocalDate end, int target) {
        long days = ChronoUnit.DAYS.between(start, end);
        return (int) Math.max(1, Math.min(7, days / Math.max(1, target) / 3));
    }

    public static boolean canOfferToday(AbstractContract contract, StratConCampaignState state, LocalDate today) {
        LocalDate last = state.getLastEssentialOfferDate();
        if (last == null) {
            return true;
        }
        int target = state.getPacedEssentialTarget() == null ? baselineCount(contract) : state.getPacedEssentialTarget();
        int spacing = Math.min(2, minimumSpacing(contract.getStartDate(), contract.getEndingDate(), target));
        long daysLeft = ChronoUnit.DAYS.between(today, contract.getEndingDate());
        spacing = (int) Math.max(1, Math.min(spacing,
              daysLeft / Math.max(1, state.getStrategicScenarioSpawnDates().size())));
        return !today.isBefore(last.plusDays(spacing));
    }

    /**
     * Preserve existing dates unless they are clustered. Insert reserve dates into the widest available gaps with
     * jitter, rather than making a perfectly regular timetable. Due/overdue dates are never moved.
     */
    public static void paceDates(List<LocalDate> dates, LocalDate first, LocalDate end, int remaining, int spacing) {
        if (!first.isBefore(end)) {
            return;
        }
        dates.removeIf(date -> !date.isBefore(end));
        Collections.sort(dates);
        while (dates.size() > remaining) {
            dates.removeLast();
        }
        while (dates.size() < remaining) {
            dates.add(dateInLargestGap(dates, first, end));
            Collections.sort(dates);
        }
        // Each pass moves at most one future date. Never churn a due date or repeatedly reroll the calendar.
        for (int pass = 0; pass < remaining; pass++) {
            boolean moved = false;
            for (int i = 1; i < dates.size(); i++) {
                LocalDate earlier = dates.get(i - 1);
                LocalDate later = dates.get(i);
                if (!later.isAfter(first) || ChronoUnit.DAYS.between(earlier, later) >= spacing) {
                    continue;
                }
                List<LocalDate> otherDates = new ArrayList<>(dates);
                otherDates.remove(i);
                LocalDate replacement = dateInLargestGap(otherDates, first, end);
                long oldGap = ChronoUnit.DAYS.between(earlier, later);
                long newGap = otherDates.stream().mapToLong(date ->
                      Math.abs(ChronoUnit.DAYS.between(date, replacement))).min().orElse(Long.MAX_VALUE);
                if (newGap > oldGap) {
                    dates.set(i, replacement);
                    Collections.sort(dates);
                    moved = true;
                    break;
                }
            }
            if (!moved) {
                break;
            }
        }
    }

    private static LocalDate dateInLargestGap(List<LocalDate> dates, LocalDate first, LocalDate end) {
        LocalDate left = first;
        LocalDate bestLeft = first;
        long bestGap = 0;
        for (LocalDate date : dates) {
            if (date.isBefore(first)) {
                continue;
            }
            long gap = ChronoUnit.DAYS.between(left, date);
            if (gap > bestGap) {
                bestGap = gap;
                bestLeft = left;
            }
            left = date;
        }
        long tail = ChronoUnit.DAYS.between(left, end);
        if (tail > bestGap) {
            bestGap = tail;
            bestLeft = left;
        }
        // Middle 40% of the widest gap; still unpredictable, but not next to its neighbors.
        long offset = bestGap * 3 / 10 + Compute.randomInt((int) Math.max(1, bestGap * 4 / 10 + 1));
        LocalDate result = bestLeft.plusDays(offset);
        return result.isBefore(end) ? result : end.minusDays(1);
    }
}
