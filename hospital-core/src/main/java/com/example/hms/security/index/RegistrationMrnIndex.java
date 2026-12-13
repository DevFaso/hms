package com.example.hms.security.index;

import com.example.hms.model.Hospital;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.IdentifierEncryptionSwitch;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What is indexed of a patient's registration at a hospital: the blind-index entry of its record number
 * (MRN), made within that hospital. One definition, used by the write path ({@link #stamp}, called from
 * the entity's own callback), by the rebuild run and by every lookup, so a row indexed on save and a
 * row indexed by the run carry the same entry, and a lookup asks for exactly that entry.
 *
 * <h2>How a record number is compared</h2>
 * The entry is made from the number without surrounding blanks, in upper case
 * ({@link #normalised}). It only <em>finds</em> the rows: each lookup then keeps the rows whose stored
 * number is the one asked for by its own rule, the one it had when it compared the column
 * ({@link #exactly} where the column was compared as it is, {@link #inAnyCase} where it was compared
 * in any letter case). So a lookup answers the same with and without an index key.
 *
 * <h2>The column, while it can still be compared</h2>
 * Until the numbers are stored encrypted ({@link #columnReadable()}), a lookup also compares the
 * column, as it always did: a row written before the index key was set has no entry yet, and is found
 * that way. Once they are encrypted the entry alone answers, so the rebuild run must have indexed every
 * row before the encryption is turned on.
 *
 * <p>Nothing here logs, and no message carries a number or an entry.
 */
public final class RegistrationMrnIndex {

    private RegistrationMrnIndex() {
    }

    /**
     * The entry to store for a record number at a hospital, under the active index key.
     *
     * @return the entry, or {@code null} when there is nothing to index (a blank number, no hospital)
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when no index key is configured
     */
    public static String entry(UUID hospitalId, String mrn) {
        return hospitalId == null ? null : BlindIndex.of(Label.REGISTRATION_MRN, hospitalId.toString(), mrn);
    }

    /**
     * The entries a lookup at one hospital compares against: one per index key. Never empty: a text no
     * entry can be ({@link UserSearchIndex#NO_ENTRY}) when no index key is configured, the hospital is
     * unknown or the number is blank.
     */
    public static List<String> candidates(UUID hospitalId, String mrn) {
        return hospitalId == null ? UserSearchIndex.NO_ENTRY : candidates(List.of(hospitalId), mrn);
    }

    /**
     * The entries a lookup over several hospitals compares against: one per hospital and index key
     * (the entry is made within a hospital, so there is no single entry for « this number anywhere »).
     * Never empty, as {@link #candidates(UUID, String)}.
     */
    public static List<String> candidates(Collection<UUID> hospitalIds, String mrn) {
        if (!BlindIndex.isConfigured() || hospitalIds == null || mrn == null || mrn.isBlank()) {
            return UserSearchIndex.NO_ENTRY;
        }
        List<String> entries = new ArrayList<>();
        for (UUID hospitalId : hospitalIds) {
            if (hospitalId != null) {
                entries.addAll(BlindIndex.candidates(Label.REGISTRATION_MRN, hospitalId.toString(), mrn));
            }
        }
        return entries.isEmpty() ? UserSearchIndex.NO_ENTRY : List.copyOf(entries);
    }

    /** The number as it is indexed: without surrounding blanks, in upper case; {@code null} when blank. */
    public static String normalised(String mrn) {
        return BlindIndex.normalise(Label.REGISTRATION_MRN, mrn);
    }

    /** Whether a stored number is the one looked up, compared as the column was: as it is written. */
    public static boolean exactly(String stored, String lookedUp) {
        return stored != null && stored.equals(lookedUp);
    }

    /**
     * Whether a stored number is the one looked up, in any letter case and whatever the blanks around
     * it: two numbers the index gives the same entry.
     */
    public static boolean inAnyCase(String stored, String lookedUp) {
        String wanted = normalised(lookedUp);
        return wanted != null && wanted.equals(normalised(stored));
    }

    /**
     * Whether the record number column can still be compared by the database: {@code true} until the
     * identifiers are stored encrypted.
     */
    public static boolean columnReadable() {
        return !IdentifierEncryptionSwitch.isOn();
    }

    /**
     * Brings a registration's entry in line with its record number and its hospital, before it is
     * written.
     *
     * <ul>
     *   <li>An index key is configured: the entry is made again under the active key.</li>
     *   <li>No index key: nothing is indexed. A row that was indexed before loses its entry (it could no
     *       longer follow the number), so it is plainly a row to index again.</li>
     * </ul>
     * The hospital's id is read from the reference: it never loads the hospital.
     */
    public static void stamp(PatientHospitalRegistration registration) {
        Hospital hospital = registration.getHospital();
        String entry = BlindIndex.isConfigured() && hospital != null
            ? entry(hospital.getId(), registration.getMrn()) : null;
        if (!Objects.equals(entry, registration.getMrnBidx())) {
            registration.setMrnBidx(entry);
        }
    }
}
