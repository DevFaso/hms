package com.example.hms.repository;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The blind-index entries a record number (MRN) is looked up by when the lookup names no hospital.
 *
 * <p>An entry is made within a hospital ({@code RegistrationMrnIndex}), so « this number, at any
 * hospital » is one entry per hospital. A repository whose lookup by record number is not held to one
 * hospital extends this fragment and binds what it returns; whether a row is then given to the caller
 * is still that query's own scope, exactly as before.
 */
public interface RegistrationMrnEntries {

    /**
     * The entries of this record number at every hospital, one per hospital and index key. Never
     * empty: a text no entry can be when no index key is configured or the number is blank.
     */
    List<String> mrnEntriesAtEveryHospital(String mrn);

    /**
     * The ids of the patients one of whose registrations, at any hospital, holds exactly this record
     * number, as it is written. With an index key only: the registrations are found through the entries
     * of the number (and, until the numbers are stored encrypted, through the column too), and each is
     * then checked against its own decrypted number, since an entry names a number in any letter case.
     * Empty when no index key is configured or the number is blank.
     */
    Set<UUID> patientIdsHoldingRecordNumber(String mrn);

    /**
     * {@link #patientIdsHoldingRecordNumber(String)} held to one registration: the one at this hospital
     * (any hospital when null), and an active one when {@code activeOnly}. A search that found a
     * candidate through such a registration checks the exact number on that same registration, never
     * on another one the patient holds elsewhere or has closed.
     */
    Set<UUID> patientIdsHoldingRecordNumber(String mrn, UUID hospitalId, boolean activeOnly);
}
