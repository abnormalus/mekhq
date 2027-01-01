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

import static mekhq.campaign.enums.DailyReportType.SKILL_CHECKS;
import static mekhq.campaign.personnel.PersonnelOptions.EDGE_ADMIN_APPRAISAL_FAIL;
import static mekhq.campaign.personnel.skills.SkillType.S_APPRAISAL;

import java.util.Objects;
import java.util.Optional;

import jakarta.annotation.Nullable;
import mekhq.campaign.Campaign;
import mekhq.campaign.ForceHumanResources;
import mekhq.campaign.campaignOptions.CampaignOption;
import mekhq.campaign.finances.Money;
import mekhq.campaign.finances.enums.TransactionType;
import mekhq.campaign.market.enums.UnitMarketType;
import mekhq.campaign.parts.missing.MissingPart;
import mekhq.campaign.personnel.Person;
import mekhq.campaign.personnel.skills.ActionCheckResult;
import mekhq.campaign.personnel.skills.Appraisal;
import mekhq.campaign.unit.Unit;

/** Pricing for the sell-side of the existing Mercenary unit market. */
public final class MercenaryAuctionSales {
    private static final double MIDPOINT = 0.95;
    private static final double MIN_APPRAISED = 0.90;
    private static final double MAX_APPRAISED = 1.00;
    private static final double BROKER_COMMISSION = 0.10;

    private MercenaryAuctionSales() {
    }

    /** Reverse the existing purchase appraisal adjustment; keep organic auctions within 90–100%. */
    public static double appraisedMultiplier(int marginOfSuccess) {
        double improvement = 1.0 - Appraisal.getAppraisalCostMultiplier(marginOfSuccess);
        return Math.clamp(MIDPOINT + improvement, MIN_APPRAISED, MAX_APPRAISED);
    }

    /** The existing Merc market price, minus the external seller's commission. */
    public static double brokerMultiplier(int marketPercent) {
        return marketPercent / 100.0 * (1.0 - BROKER_COMMISSION);
    }

    /**
     * A mercenary auction is a sale of an intact unit at a hiring hall, rather than
     * disposal of its components. Units in transit, deployed, or in need of
     * repair continue to use the ordinary sale route.
     */
    public static boolean canSellUnitAtMercenaryAuction(Campaign campaign, Unit unit) {
        return unit != null
              && campaign.getUnit(unit.getId()) == unit
              && campaign.getCampaignOptions().get(CampaignOption.SELL_UNITS)
              && unit.isAvailable()
              && unit.isOnPlanet()
              && unit.getCurrentSystem().isHiringHall(campaign.getLocalDate())
              && unit.isFunctional()
              && !unit.isDamaged()
              && !unit.isUnderRepair()
              && unit.getParts().stream().noneMatch(part -> part instanceof MissingPart || part.needsFixing());
    }

    /** Best available organic administrator with the existing Appraisal skill. */
    @Nullable
    public static Person getMercenaryAuctionAppraiser(Campaign campaign, Unit unit) {
        if (!campaign.getCampaignOptions().get(CampaignOption.USE_FUNCTIONAL_APPRAISAL)) {
            return null;
        }
        var admins = campaign.getPlayerForce().getHumanResources().getAdmins().stream()
              .filter(person -> person.isActive() && !person.isDeployed() && person.isOnPlanet())
              .filter(person -> Objects.equals(person.getCurrentSystem(), unit.getCurrentSystem()))
              .filter(person -> person.hasSkill(S_APPRAISAL))
              .toList();
        Person best = ForceHumanResources.findBestAtSkill(admins, S_APPRAISAL, campaign.getCampaignOptions(),
              campaign.getPlayerForce().isClanForce(), campaign.getLocalDate());
        return best != null ? best : admins.stream().findFirst().orElse(null);
    }

    /**
     * Complete an authorized auction sale. Resolve the price only after confirmation:
     * a cancelled dialog must not roll Appraisal or expose a rerollable quote.
     * The unit is removed using the same path as an ordinary sale.
     */
    public static Optional<Money> sellUnitAtMercenaryAuction(Campaign campaign, Unit unit) {
        if (!canSellUnitAtMercenaryAuction(campaign, unit)) {
            return Optional.empty();
        }

        Person appraiser = getMercenaryAuctionAppraiser(campaign, unit);
        double multiplier;
        String explanation;
        if (appraiser != null) {
            boolean useEdge = campaign.getCampaignOptions().get(CampaignOption.USE_EDGE)
                  && appraiser.getOptions().booleanOption(EDGE_ADMIN_APPRAISAL_FAIL);
            ActionCheckResult result = Appraisal.performAppraisalCheck(appraiser, campaign.getLocalDate(), useEdge);
            campaign.addReport(SKILL_CHECKS, result.getReport());
            multiplier = MercenaryAuctionSales.appraisedMultiplier(result.getMarginOfSuccess());
            explanation = " / organic appraisal";
        } else {
            int marketModifier = campaign.getPlayerForce().getFaction().isMercenary() ? -1 : 0;
            multiplier = MercenaryAuctionSales.brokerMultiplier(UnitMarketType.getPricePercentage(marketModifier));
            explanation = " / 10% brokerage deducted";
        }

        // getPurchaseCost uses the unit's actual fitted entity and the same acquisition
        // modifiers as purchases, not the stock variant or its scrap value.
        Money sellValue = unit.getPurchaseCost().multipliedBy(multiplier);
        if (!campaign.removeUnit(unit.getId())) {
            return Optional.empty();
        }
        campaign.getPlayerForce().getFinances().credit(TransactionType.UNIT_SALE, campaign.getLocalDate(),
              sellValue, "Mercenary auction: " + unit.getName() + explanation);
        return Optional.of(sellValue);
    }

}
