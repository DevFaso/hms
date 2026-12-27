package com.example.hms.payload.dto.insurance;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Whether a coverage / prior-authorisation check can be run at all, so a
 * client offers the action only when something can answer it.
 *
 * @param available a provider is registered: a new check is accepted
 * @param simulated no insurer is connected; when {@code available} is also
 *                  true, the answers come from the simulation and are not an
 *                  insurer's
 */
@Schema(description = "Whether insurance eligibility checks can be run, and whether an insurer answers them.")
public record EligibilityAvailabilityDTO(boolean available, boolean simulated) {
}
