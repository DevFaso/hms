package com.example.hms.repository;

import com.example.hms.model.Patient;

import java.util.List;

/**
 * The patients a matcher scores against a name, and whether there were more than it was given.
 *
 * @param patients the block, the closest by name first
 * @param capped   more patients shared the names than the block holds: some were not given, and are
 *                 not scored
 */
public record PatientNameBlock(List<Patient> patients, boolean capped) {

    /** Counts only: a patient is never printed. */
    @Override
    public String toString() {
        return "PatientNameBlock[" + patients.size() + (capped ? ", capped]" : "]");
    }
}
