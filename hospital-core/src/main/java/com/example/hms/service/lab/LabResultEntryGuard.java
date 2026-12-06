package com.example.hms.service.lab;

import com.example.hms.exception.UnauthorizedAccessException;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Decides whether the current caller may enter or amend a result for one
 * specific test.
 *
 * <p>This cannot live in {@code @PreAuthorize}: the annotation runs before the
 * test definition is loaded, and the whole point is that the answer depends on
 * the test. The annotation keeps its broad role check; this makes the real
 * call once the row is in hand.
 */
@Component
@ProvisionalRule(ClinicalRuleSetKey.LAB_RESULT_ENTRY_POINT_OF_CARE)
public class LabResultEntryGuard {

    /**
     * Blood-bank tests that carry no catalogue flag of their own: crossmatch /
     * compatibility, antibody screen (RAI), Coombs, and a grouping whose
     * blood_grouping flag was not set. Matched on the accent-folded code and name.
     */
    private static final Pattern IMMUNOHAEMATOLOGY = Pattern.compile(
        "compatib|cross[- ]?match|coombs|\\brai\\b|agglutinin|groupage|groupe sanguin|blood group");

    /**
     * Whether to restrict bedside roles to point-of-care tests.
     *
     * <p><b>On by default</b> (QA D6501). Off, a nurse or a doctor could type
     * in a CRP, a culture or a blood group they never ran, because no test was
     * marked point-of-care and the restriction waited for a flag nobody had
     * set. The bedside tests are now marked (V550) and an administrator marks
     * new ones in the catalogue, so the ward keeps its rapid tests.
     *
     * <p>Kept only as an emergency switch: {@code false} lets bedside roles
     * enter any ordinary test again. It never reopens cultures or blood
     * grouping and compatibility, which are the laboratory's whatever it says.
     */
    @Value("${hms.lab.point-of-care-enforcement.enabled:true}")
    private boolean pointOfCareEnforcementEnabled = true;

    /**
     * Throw unless the caller may record a result for {@code test}.
     *
     * <p>Every path that writes a result value calls this (POST and PUT
     * {@code /lab-results}, the HL7 inbound adapter through the same create);
     * {@code LabResultEntryPathsGuardTest} keeps it that way.
     *
     * @param test the test the result belongs to; a null test is treated as
     *             laboratory-only, because a result that cannot name its test
     *             is not something a bedside device produced
     */
    public void requireMayEnterResult(LabTestDefinition test) {
        Set<String> authorities = currentAuthorities();

        // Laboratory staff enter anything. They are the ones who ran it.
        if (containsAny(authorities, LabResultAuthority.LABORATORY_ROLES)) {
            return;
        }
        // A real super-admin is unscoped by design across this product.
        if (authorities.contains("ROLE_SUPER_ADMIN")) {
            return;
        }

        boolean bedsideRole = containsAny(authorities, LabResultAuthority.POINT_OF_CARE_ROLES);
        if (!bedsideRole) {
            throw new UnauthorizedAccessException("lab.result.entryForbidden");
        }
        // Cultures and blood grouping / compatibility are never bedside tests,
        // whatever the catalogue flag or the emergency switch says (QA D3902,
        // D6501): checked first, so neither can let them through.
        if (test == null || isAlwaysLaboratory(test)) {
            // A culture, a grouping or a compatibility test is never marked point-of-care: nobody to ask.
            throw new UnauthorizedAccessException("lab.result.entryLaboratoryOnly",
                test != null && test.getName() != null ? test.getName() : "-");
        }
        if (test.isPointOfCare() || !pointOfCareEnforcementEnabled) {
            return;
        }
        throw laboratoryOnly(test);
    }

    /**
     * The refusal names the test and the laboratory director, because the fix
     * for an ordinary bedside test is the director marking it point-of-care,
     * not a permission change.
     */
    private static UnauthorizedAccessException laboratoryOnly(LabTestDefinition test) {
        return new UnauthorizedAccessException("lab.result.entryLabStaffOnly",
            test != null && test.getName() != null ? test.getName() : "-");
    }

    /**
     * True for a test only the laboratory may result: a culture, a blood
     * grouping, or an immuno-haematology test (crossmatch / compatibility,
     * antibody screen, Coombs) that has no flag of its own and is recognised
     * by its code or name. A null test is the laboratory's too.
     */
    public static boolean isAlwaysLaboratory(LabTestDefinition test) {
        if (test == null) {
            return true;
        }
        if (test.isCulture() || test.isBloodGrouping()) {
            return true;
        }
        String text = normalise(test.getTestCode()) + " " + normalise(test.getName());
        return IMMUNOHAEMATOLOGY.matcher(text).find();
    }

    private static String normalise(String value) {
        if (value == null) {
            return "";
        }
        String folded = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return folded.toLowerCase(Locale.ROOT);
    }

    private Set<String> currentAuthorities() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities() == null) {
            return Set.of();
        }
        return auth.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .collect(Collectors.toSet());
    }

    private boolean containsAny(Set<String> held, Set<String> wanted) {
        return held.stream().anyMatch(wanted::contains);
    }
}
