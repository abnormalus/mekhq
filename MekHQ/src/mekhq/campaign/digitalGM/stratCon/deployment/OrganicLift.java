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

import static megamek.common.compute.Compute.d6;
import static mekhq.campaign.enums.DailyReportType.BATTLE;
import static mekhq.utilities.MHQInternationalization.getFormattedTextAt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import megamek.common.bays.Bay;
import megamek.common.bays.BattleArmorBay;
import megamek.common.bays.HeavyVehicleBay;
import megamek.common.bays.InfantryBay;
import megamek.common.bays.LightVehicleBay;
import megamek.common.bays.MekBay;
import megamek.common.bays.ProtoMekBay;
import megamek.common.bays.SuperHeavyVehicleBay;
import megamek.common.units.Aero;
import megamek.common.units.Dropship;
import megamek.common.units.Entity;
import mekhq.campaign.Campaign;
import mekhq.campaign.campaignOptions.CampaignOption;
import mekhq.campaign.campaignOptions.CampaignOptions;
import mekhq.campaign.force.Formation;
import mekhq.campaign.location.LocationUtils;
import mekhq.campaign.mission.scenarios.AtBDynamicScenario;
import mekhq.campaign.mission.scenarios.AtBDynamicScenario.OrganicLiftFlight;
import mekhq.campaign.mission.scenarios.Scenario;
import mekhq.campaign.mission.scenarios.ScenarioMapParameters.MapLocation;
import mekhq.campaign.unit.Unit;
import mekhq.campaign.universe.commandGeneration.SupportCarrierDeployment;

/**
 * A capacity-limited planetary transport sortie. Only complete formations qualify, and a formation travels on one
 * hull so an intercepted flight can be resolved as a coherent encounter. Several formations may share one ship.
 * Planning is pure: no rolls, fees, bay mutations or reservations are made until the player commits.
 */
public final class OrganicLift {
    private static final String RESOURCE_BUNDLE = "mekhq.resources.AtBStratCon";

    private OrganicLift() {
    }

    record Slot(Unit ship, String key, Bay bay) {
    }

    record Cargo(UUID unitId, Slot slot, double space) {
    }

    public record Load(Unit ship, List<Cargo> cargo) {
    }

    public record Plan(Map<Integer, Load> loads, Map<Integer, List<Unit>> airSorties) {
        public static Plan empty() {
            return new Plan(Map.of(), Map.of());
        }

        public boolean covers(Formation formation) {
            return loads.containsKey(formation.getId()) || airSorties.containsKey(formation.getId());
        }

        public int coveredCount() {
            return loads.size() + airSorties.size();
        }
    }

    public static Plan plan(Campaign campaign, AtBDynamicScenario scenario,
          Collection<Formation> formations) {
        if (!campaign.getCampaignOptions().get(CampaignOption.USE_ORGANIC_LIFT) || scenario.getTemplate() == null) {
            return Plan.empty();
        }
        MapLocation location = scenario.getTemplate().mapParameters.getMapLocation();
        if (location != MapLocation.AllGroundTerrain && location != MapLocation.SpecificGroundTerrain) {
            return Plan.empty();
        }

        Set<UUID> unavailableShips = new HashSet<>();
        for (Scenario other : campaign.getActiveScenarios()) {
            if (other != scenario && other instanceof AtBDynamicScenario dynamic) {
                unavailableShips.addAll(dynamic.getOrganicLiftFlights().keySet());
            }
        }

        List<Unit> ships = campaign.getPlayerForce().getHangar().getUnits().stream()
              .filter(unit -> unit.getEntity() instanceof Dropship ship && ship.getCurrentFuel() > 0)
              .filter(unit -> isReady(unit, campaign))
              .filter(unit -> !unavailableShips.contains(unit.getId()))
              .sorted(Comparator.comparing(Unit::getId))
              .toList();
        List<Slot> slots = new ArrayList<>();
        for (Unit ship : ships) {
            int index = 0;
            for (Bay bay : ship.getEntity().getTransportBays()) {
                if (isGroundBay(bay)) {
                    slots.add(new Slot(ship, ship.getId() + ":" + index, bay));
                }
                index++;
            }
        }

        Map<String, Double> used = new HashMap<>(scenario.getOrganicLiftBayReservations());
        Map<Integer, Load> loads = new LinkedHashMap<>();
        Map<Integer, List<Unit>> airSorties = new LinkedHashMap<>();
        Set<UUID> stagedCargo = new HashSet<>();
        for (Formation formation : formations) {
            List<Unit> air = readyAerospace(campaign, formation);
            if (!air.isEmpty() && air.stream().noneMatch(unit -> stagedCargo.contains(unit.getId()))) {
                airSorties.put(formation.getId(), air);
                air.forEach(unit -> stagedCargo.add(unit.getId()));
                continue;
            }
            List<Unit> units = new ArrayList<>();
            boolean valid = true;
            for (UUID id : formation.getAllUnits(true)) {
                Unit unit = campaign.getUnit(id);
                if (unit == null || unit.getEntity() == null) {
                    valid = false;
                    break;
                }
                if (!SupportCarrierDeployment.staysHome(unit, scenario)) {
                    if (unit.getEntity().isAerospace() || stagedCargo.contains(id)) {
                        valid = false;
                        break;
                    }
                    units.add(unit);
                }
            }
            if (!valid || units.isEmpty()) {
                continue;
            }
            for (Unit ship : ships) {
                List<Slot> shipSlots = slots.stream().filter(slot -> slot.ship() == ship).toList();
                List<Cargo> cargo = allocate(units, shipSlots, used);
                if (!cargo.isEmpty()) {
                    loads.put(formation.getId(), new Load(ship, cargo));
                    for (Cargo item : cargo) {
                        stagedCargo.add(item.unitId());
                    }
                    break;
                }
            }
        }
        return new Plan(Map.copyOf(loads), Map.copyOf(airSorties));
    }

    /** Independent planetary aerospace reinforcement, with no bay or Employer Support requirement. */
    private static List<Unit> readyAerospace(Campaign campaign, Formation formation) {
        List<Unit> fighters = new ArrayList<>();
        for (UUID id : formation.getAllUnits(true)) {
            Unit unit = campaign.getUnit(id);
            if (!isReadyAerospace(unit, campaign)) {
                return List.of();
            }
            fighters.add(unit);
        }
        return List.copyOf(fighters);
    }

    static OrganicLiftFlight aerospaceFlightResult(int failureDelay, int pilotTarget, int roll) {
        return flightResult(1, failureDelay, pilotTarget, roll);
    }

    static void commitAerospace(Campaign campaign, AtBDynamicScenario scenario, List<Unit> fighters) {
        for (Unit fighter : fighters) {
            int delay = campaign.getCampaignOptions().get(CampaignOption.ORGANIC_LIFT_FAILURE_DELAY);
            OrganicLiftFlight flight = scenario.getOrganicLiftFlights().computeIfAbsent(fighter.getId(), id -> {
                OrganicLiftFlight result = aerospaceFlightResult(delay, pilotTarget(fighter), d6(2));
                campaign.addReport(BATTLE, getFormattedTextAt(RESOURCE_BUNDLE, "organicLift.aerospaceFlight",
                      fighter.getName(), result.roll(), result.targetNumber(), result.arrivalTurn()));
                return result;
            });
            scenario.getOrganicLiftArrivalTurns().put(fighter.getId(), flight.arrivalTurn());
        }
    }

    private static boolean isReadyAerospace(Unit unit, Campaign campaign) {
        return unit != null && unit.getEntity() instanceof Aero aero
                     && aero.isAerospaceFighter() && !aero.doomedOnGround() && aero.getCurrentFuel() > 0
                     && isReady(unit, campaign);
    }

    private static boolean isReady(Unit unit, Campaign campaign) {
        return unit.isAvailable() && unit.isFunctional() && unit.isFullyCrewed() && !unit.isSalvage()
                     && !LocationUtils.isAwayFromMainForce(unit, campaign);
    }

    private static boolean isGroundBay(Bay bay) {
        return bay instanceof MekBay || bay instanceof LightVehicleBay || bay instanceof HeavyVehicleBay
                     || bay instanceof SuperHeavyVehicleBay || bay instanceof BattleArmorBay
                     || bay instanceof InfantryBay || bay instanceof ProtoMekBay;
    }

    /**
     * Attempts a full formation in compatible bays on one hull. A failed fit consumes nothing. Units with fewer
     * compatible slots are tried first to avoid needlessly occupying more flexible bays.
     */
    static List<Cargo> allocate(List<Unit> units, List<Slot> slots, Map<String, Double> used) {
        Map<String, Double> trial = new HashMap<>(used);
        List<Cargo> cargo = new ArrayList<>();
        List<Unit> ordered = units.stream().sorted(Comparator.comparingLong(unit -> slots.stream()
              .filter(slot -> slot.bay().canLoad(unit.getEntity())).count())).toList();
        for (Unit unit : ordered) {
            Entity entity = unit.getEntity();
            Slot chosen = null;
            double space = 0;
            for (Slot slot : slots) {
                Bay bay = slot.bay();
                double required = bay.spaceForUnit(entity);
                if (!bay.canLoad(entity) || required <= 0 ||
                          bay.getUnused() - trial.getOrDefault(slot.key(), 0.0) < required) {
                    continue;
                }
                chosen = slot;
                space = required;
                break;
            }
            if (chosen == null) {
                return List.of();
            }
            trial.merge(chosen.key(), space, Double::sum);
            cargo.add(new Cargo(unit.getId(), chosen, space));
        }
        used.putAll(trial);
        return List.copyOf(cargo);
    }

    public static int pilotTarget(Unit ship) {
        // Crew values are synchronized by MekHQ when personnel are assigned or changed; the skill used by
        // DropShips is Piloting/Spacecraft. Use the crew value without a chassis familiarity shift.
        return Math.clamp(ship.getCrewPilotingWithoutFamiliarity(), 2, 12);
    }

    public static OrganicLiftFlight flightResult(int arrivalTurn, int failureDelay, int pilotTarget, int roll) {
        int arrival = Math.max(1, arrivalTurn);
        if (roll == 2 || roll < pilotTarget) {
            arrival += Math.max(0, failureDelay);
        }
        return new OrganicLiftFlight(arrival, roll, pilotTarget);
    }

    static OrganicLiftFlight commitFlight(Campaign campaign, AtBDynamicScenario scenario, Unit ship,
          List<Load> loads) {
        CampaignOptions options = campaign.getCampaignOptions();
        for (Load load : loads) {
            for (Cargo cargo : load.cargo()) {
                scenario.getOrganicLiftBayReservations().merge(cargo.slot().key(), cargo.space(), Double::sum);
            }
        }
        return scenario.getOrganicLiftFlights().computeIfAbsent(ship.getId(), id -> {
            OrganicLiftFlight flight = flightResult(options.get(CampaignOption.ORGANIC_LIFT_ARRIVAL_TURN),
                  options.get(CampaignOption.ORGANIC_LIFT_FAILURE_DELAY), pilotTarget(ship), d6(2));
            campaign.addReport(BATTLE, getFormattedTextAt(RESOURCE_BUNDLE, "organicLift.flight",
                  ship.getName(), flight.roll(), flight.targetNumber(), flight.arrivalTurn()));
            return flight;
        });
    }

    static void applyArrival(AtBDynamicScenario scenario, Load load, int turn) {
        for (Cargo cargo : load.cargo()) {
            scenario.getOrganicLiftArrivalTurns().put(cargo.unitId(), turn);
        }
    }

    /**
     * Use the hull and any ready aerospace fighters in its own non-root TO&E formation for a contested landing.
     * Aerospace assets in other formations remain available to the ordinary reinforcement wizard.
     */
    static List<Unit> escorts(Campaign campaign, Unit ship) {
        List<Unit> escorts = new ArrayList<>();
        escorts.add(ship);
        Formation formation = campaign.getPlayerForce().getFormation(ship.getFormationId());
        if (formation != null && formation.getParentFormation() != null) {
            for (UUID id : formation.getAllUnits(true)) {
                Unit unit = campaign.getUnit(id);
                if (isReadyAerospace(unit, campaign)) {
                    escorts.add(unit);
                }
            }
        }
        return escorts;
    }
}
