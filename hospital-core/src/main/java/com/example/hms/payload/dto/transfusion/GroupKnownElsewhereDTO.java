package com.example.hms.payload.dto.transfusion;

import java.time.LocalDateTime;

/**
 * QA r125 I-01: the blood group another hospital's laboratory typed, as the blood bank of a hospital that has not
 * typed the patient shows it: information to read, never a grouping of this hospital.
 *
 * <p>It carries text and a flag on purpose, and no {@code AboGroup}, {@code RhFactor} or grouping entity: nothing
 * that decides a release, a crossmatch or a compatibility takes this type
 * ({@code GroupKnownElsewhereGuardTest}).
 *
 * @param group        the group in the chart's notation (« O- »)
 * @param rhdNegative  the other hospital typed the patient RhD negative
 * @param typedAt      when the other hospital typed it; null when it recorded no time
 * @param hospitalName the hospital whose laboratory typed it
 */
public record GroupKnownElsewhereDTO(String group, boolean rhdNegative, LocalDateTime typedAt, String hospitalName) {
}
