package com.example.hms.service.maternity;

import com.example.hms.model.Department;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * QA D4902 (r82), coordinator decision of 2026-11-28: an on-call shift takes over the first notice of an obstetric
 * or newborn alert only when it is in a maternity or obstetric department. A Médecine générale doctor put on call
 * took every partograph, delivery, newborn and postpartum first notice away from the maternity team; the midwife
 * who held a labour was told nothing of it.
 *
 * <p>The model has no department type, so a department is read by its code and its name, accents and case aside:
 * « Maternité », « Gynécologie-obstétrique », « Obstetrics », « Salle d'accouchement », « Labour ward », codes
 * {@code MAT}, {@code OBS}, {@code GYN}. A shift with no department is no department's: it takes no obstetric first
 * notice either, and the maternity team keeps it.
 *
 * <p>PROVISIONAL, part of the rule set URGENT_ALERT_ESCALATION (version 2026-11-28.1).
 */
@ProvisionalRule(ClinicalRuleSetKey.URGENT_ALERT_ESCALATION)
public final class ObstetricDepartments {

    /** A word of the department's name or code that starts so names maternity or obstetrics. */
    private static final List<String> WORD_STARTS = List.of("matern", "obstetr", "gyneco", "gynaeco", "accouch", "midwi");
    /** Whole words that do. */
    private static final Set<String> WORDS = Set.of("labor", "labour", "delivery");
    private static final Set<String> CODES = Set.of("MAT", "MATER", "MATERNITE", "MATERNITY", "OBS", "OB", "OBGYN",
        "OB-GYN", "GYN", "GYO", "GO");

    private ObstetricDepartments() {
    }

    /** Whether the department is a maternity or obstetric one; a missing department is not. */
    public static boolean isObstetric(Department department) {
        if (department == null) {
            return false;
        }
        return isObstetric(department.getCode(), department.getName());
    }

    static boolean isObstetric(String code, String name) {
        if (code != null && CODES.contains(fold(code).trim().toUpperCase(Locale.ROOT))) {
            return true;
        }
        return namesObstetrics(name) || namesObstetrics(code);
    }

    private static boolean namesObstetrics(String text) {
        if (text == null) {
            return false;
        }
        String folded = fold(text);
        if (folded.replace('-', ' ').contains("sage femme") || folded.replace('-', ' ').contains("sages femmes")) {
            return true;
        }
        for (String word : folded.split("[^a-z]+")) {
            if (WORDS.contains(word) || WORD_STARTS.stream().anyMatch(word::startsWith)) {
                return true;
            }
        }
        return false;
    }

    private static String fold(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
