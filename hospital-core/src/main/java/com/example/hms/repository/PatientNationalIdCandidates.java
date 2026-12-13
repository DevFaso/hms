package com.example.hms.repository;

import java.util.UUID;

/** Unscoped duplicate boundary: only a boolean crosses it, never a foreign patient or identifier. */
public interface PatientNationalIdCandidates {
    boolean existsOtherNationalUniqueIdValue(String input, UUID exclude);
}
