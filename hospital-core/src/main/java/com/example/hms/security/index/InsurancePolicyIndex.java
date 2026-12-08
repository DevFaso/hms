package com.example.hms.security.index;

import com.example.hms.model.PatientInsurance;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;

import java.util.Locale;
import java.util.Objects;

/**
 * What is indexed of a patient's coverage: the blind-index entry of its policy number. One definition,
 * used by the write path ({@link #stamp}, called from the entity's own callback) and by the rebuild run,
 * so a row indexed on save and a row indexed by the run carry the same entry.
 *
 * <h2>The stored number decides</h2>
 * The entry is made from the number without its separators, in upper case. It is kept up to date for a
 * later use; the policy lookups of {@code PatientInsuranceRepository} do not read it. They take the
 * patient's rows in their scope and keep those whose stored number {@linkplain #same is the one looked
 * up}, compared as it always was: the whole number, whatever its case. So a lookup answers the same with
 * and without an index key, whatever the state of the entries.
 *
 * <p>Nothing here logs, and no message carries a number or an entry.
 */
public final class InsurancePolicyIndex {

    private InsurancePolicyIndex() {
    }

    /**
     * The entry to store for a policy number, under the active index key.
     *
     * @return the entry, or {@code null} when there is nothing to index
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when no index key is configured
     */
    public static String entry(String policyNumber) {
        return BlindIndex.of(Label.INSURANCE_POLICY_NUMBER, policyNumber);
    }

    /**
     * Whether a stored policy number is the one looked up: the whole number, whatever its case. This is
     * the comparison the lookups made in SQL before the number could be stored encrypted.
     */
    public static boolean same(String stored, String lookedUp) {
        return stored != null && lookedUp != null
            && stored.toUpperCase(Locale.ROOT).equals(lookedUp.toUpperCase(Locale.ROOT));
    }

    /**
     * Brings a coverage row's entry in line with its policy number, before it is written.
     *
     * <ul>
     *   <li>An index key is configured: the entry is made again under the active key.</li>
     *   <li>No index key: nothing is indexed. A row that was indexed before loses its entry (it could no
     *       longer follow the number), so it is plainly a row to index again.</li>
     * </ul>
     */
    public static void stamp(PatientInsurance insurance) {
        String entry = BlindIndex.isConfigured() ? entry(insurance.getPolicyNumber()) : null;
        if (!Objects.equals(entry, insurance.getPolicyNumberBidx())) {
            insurance.setPolicyNumberBidx(entry);
        }
    }
}
