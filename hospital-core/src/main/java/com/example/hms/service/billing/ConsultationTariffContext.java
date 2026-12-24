package com.example.hms.service.billing;

import com.example.hms.enums.EncounterType;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Staff;
import com.example.hms.model.Appointment;
import com.example.hms.enums.JobTitle;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import java.text.Normalizer;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * QA D4221 (round 81): which consultation tariff a visit takes. Every visit used to be billed the hospital's default
 * consultation, so an emergency seen at night, a specialist's visit or a follow-up was billed the general rate
 * unless the cashier corrected the line by hand.
 *
 * <p>The answer is an ordered list of price-list keys, the most specific first, always ending with
 * {@link PriceListSystemKey#CONSULTATION_DEFAULT}: the visit is billed the first one the hospital's own price list
 * holds on the service day. A hospital that links only its general consultation is billed exactly as before. The
 * line stays a draft line the cashier can re-price or replace, with a reason, as any other.
 *
 * <p>Provisional (rule set CONSULTATION_FEE), in this order:
 * <ol>
 *   <li>An emergency visit (its type, or a visit of the emergency department) takes the emergency tariff; the night
 *       tariff when the patient arrived from {@link #NIGHT_FROM} to {@link #NIGHT_UNTIL} or on a Sunday, on the
 *       hospital's clock. Public holidays are not known to the system: the cashier picks that tariff.</li>
 *   <li>A follow-up visit takes the follow-up tariff.</li>
 *   <li>A visit of an antenatal, postnatal, paediatric, gynaecology-obstetrics, surgery or internal medicine
 *       department takes that department's tariff.</li>
 * </ol>
 */
@ProvisionalRule(ClinicalRuleSetKey.CONSULTATION_FEE)
public final class ConsultationTariffContext {
    static final String FALLBACK_LABEL = "billing.consultation.fallback";

    /** The night tariff applies from this time of the evening ... */
    static final LocalTime NIGHT_FROM = LocalTime.of(20, 0);
    /** ... until this time of the morning (excluded). */
    static final LocalTime NIGHT_UNTIL = LocalTime.of(6, 0);

    private static final Pattern EMERGENCY =
        Pattern.compile("\\b(urgence|urgences|emergency|emergencies|urgencias|urg|sau)\\b");
    private static final Pattern POSTNATAL = Pattern.compile("\\b(cpon\\d*|post[- ]?natal\\w*|post[- ]?partum)\\b");
    private static final Pattern PRENATAL = Pattern.compile(
        "\\b(cpn\\d*|pre[- ]?natal\\w*|ante[- ]?natal\\w*|suivi (?:de (?:la )?)?grossesse)\\b");
    private static final Set<PriceListSystemKey> MATERNITY =
        Set.of(PriceListSystemKey.CONSULTATION_PRENATAL, PriceListSystemKey.CONSULTATION_POSTNATAL);
    /** The rank of a visit written before its name, accents folded: "1ere CPN", "2e CPON", "premiere CPN". */
    private static final String VISIT_ORDINAL =
        "^(?:\\d{1,2}\\s?(?:ere|er|re|eme|e|nde|nd)|premiere|deuxieme|seconde|troisieme|quatrieme)\\s+";
    /** Words that say on their own that the visit named just before was not held: "CPN2 annulée". */
    private static final Set<String> CALLED_OFF =
        Set.of("annule", "annulee", "reporte", "reportee", "manque", "manquee");
    private static final Set<String> NEGATIONS = Set.of("non", "pas", "jamais");
    /** Words that may stand between the visit, the negation and the verb: "CPN2 n'a pas encore été réalisée". */
    private static final Set<String> LINKING =
        Set.of("n", "ne", "a", "est", "ete", "eu", "pu", "etre", "encore", "elle", "patiente", "la", "s", "y");
    /** With a negation, these say that the visit was not held; "non compliquée" or "pas de saignement" do not. */
    private static final Set<String> HELD = Set.of("realise", "realisee", "fait", "faite", "effectue", "effectuee",
        "honore", "honoree", "venu", "venue", "lieu", "presentee");
    private static final Pattern NOT_LETTERS = Pattern.compile("[^\\p{L}]+");
    private static final Pattern PAEDIATRICS = Pattern.compile("\\b(pa?ediatr\\w*)\\b");
    private static final Pattern GYNAECOLOGY = Pattern.compile("\\b(gyna?eco\\w*|obstetr\\w*)\\b");
    private static final Pattern SURGERY = Pattern.compile("\\b(chirurg\\w*|surg\\w*|cirug\\w*)\\b");
    private static final Pattern INTERNAL_MEDICINE =
        Pattern.compile("\\b(medecine interne|internal medicine|medicina interna)\\b");

    private ConsultationTariffContext() {
    }

    /** The keys of {@code visit}, seen at {@code arrivedAt} on the hospital's clock (null: the hour is unknown). */
    public static List<PriceListSystemKey> keysFor(Encounter visit, LocalDateTime arrivedAt) {
        return keysFor(visit, arrivedAt, null);
    }

    public static List<PriceListSystemKey> keysFor(Encounter visit, LocalDateTime at, String bookingKind) {
        PriceListSystemKey desk = namedVisit(visit.getDeskChiefComplaint());
        if (desk == null) desk = namedVisit(visit.getChiefComplaint());
        return keysFor(visit, at, bookingKind, desk);
    }

    static List<PriceListSystemKey> keysFor(Encounter visit, LocalDateTime at, String bookingKind,
                                            PriceListSystemKey desk) {
        Appointment booking = visit.getAppointment();
        Department department = visit.getDepartment();
        List<PriceListSystemKey> keys = keysFor(visit.getEncounterType(), department == null ? null : department.getName(),
            department == null ? null : department.getCode(), at);
        if (keys.contains(PriceListSystemKey.CONSULTATION_EMERGENCY)
                || keys.contains(PriceListSystemKey.CONSULTATION_FOLLOW_UP)) {
            return keys;
        }
        // Prefer the schedule's visit type. For walk-ins use a named visit at the beginning of
        // the intake reason, never a mention in the history, diagnosis or free-text notes.
        PriceListSystemKey kind = scheduledKey(bookingKind);
        if (kind == null && booking != null) kind = namedVisit(booking.getReason());
        if (kind == null) kind = desk;
        // A surgery visit keeps its own tariff: free text never turns it into an antenatal or postnatal visit.
        if (visit.getEncounterType() == EncounterType.SURGERY && scheduledKey(bookingKind) == null
                && kind != null && MATERNITY.contains(kind)) {
            return keys;
        }
        if (kind == PriceListSystemKey.CONSULTATION_EMERGENCY) {
            return keysFor(EncounterType.EMERGENCY, null, null, at);
        }
        if (kind == null) {
            if (keys.size() > 1) return keys;
            kind = clinicianKey(visit.getStaff());
        }
        if (kind == PriceListSystemKey.CONSULTATION_DEFAULT) return List.of(kind);
        return kind == null ? keys : List.of(kind, PriceListSystemKey.CONSULTATION_DEFAULT);
    }

    // Standard grid codes also work for an import made after the historical link migration.
    // An explicit grid link always takes precedence, including an explicitly configured custom code.
    static String gridCode(String key) {
        return switch (key) {
            case "CONSULTATION_PRENATAL" -> "CS-CPN";
            case "CONSULTATION_POSTNATAL" -> "CS-CPON";
            case "CONSULTATION_PAEDIATRICS" -> "CS-PED";
            case "CONSULTATION_GYNAECOLOGY" -> "CS-GYN";
            case "CONSULTATION_SURGERY" -> "CS-CHIR";
            case "CONSULTATION_INTERNAL_MEDICINE" -> "CS-MED";
            case "CONSULTATION_FOLLOW_UP" -> "CS-CTRL";
            case "CONSULTATION_EMERGENCY" -> "CS-URG";
            case "CONSULTATION_EMERGENCY_NIGHT" -> "CS-URG-NUIT";
            case "CONSULTATION_SPECIALIST" -> "CS-SPE";
            case "CONSULTATION_MIDWIFE" -> "CS-SF";
            case "CONSULTATION_NURSE" -> "CS-INF";
            case "CONSULTATION_DEFAULT" -> "CS-GEN";
            default -> null;
        };
    }

    static String bookingLabel(String code, String name) {
        return scheduledKey(code) != null ? code : name;
    }

    private static PriceListSystemKey scheduledKey(String kind) {
        if (kind == null || kind.isBlank()) return null;
        String code = kind.strip().toUpperCase(Locale.ROOT);
        for (var key : PriceListSystemKey.values()) {
            String standard = gridCode(key.name());
            if (standard != null && (code.equals(standard) || code.equals(key.name()) || code.equals(standard.substring(3)))) {
                return key;
            }
        }
        return namedVisit(kind);
    }

    private static PriceListSystemKey namedVisit(String raw) {
        String name = fold(raw).strip()
            .replaceFirst(VISIT_ORDINAL, "")
            .replaceFirst("^(?:cs-|consultation |visite |consulta )", "");
        if (EMERGENCY.matcher(name).matches()) return PriceListSystemKey.CONSULTATION_EMERGENCY;
        // Only at the start: a complaint that merely mentions an antenatal visit is not one.
        if (names(POSTNATAL, name)) return PriceListSystemKey.CONSULTATION_POSTNATAL;
        if (names(PRENATAL, name)) return PriceListSystemKey.CONSULTATION_PRENATAL;
        if (name.matches("(?:ctrl|controle|follow[- ]?up|suivi|control)")) return PriceListSystemKey.CONSULTATION_FOLLOW_UP;
        return null;
    }

    private static boolean names(Pattern visit, String reason) {
        var match = visit.matcher(reason);
        return match.lookingAt() && !saysNotHeld(reason.substring(match.end()));
    }

    /** "patiente n'a pas fait ses examens": what was not done is something else than the visit. */
    private static boolean someoneDidNotDo(List<String> before) {
        return before.contains("a") && Stream.of("ete", "etre", "eu").noneMatch(before::contains);
    }

    /** Whether the words right after a visit's name say that it did not take place. */
    private static boolean saysNotHeld(String afterName) {
        List<String> words = NOT_LETTERS.splitAsStream(afterName).filter(word -> !word.isEmpty()).toList();
        boolean negated = false;
        int at = 0;
        while (at < words.size() && (LINKING.contains(words.get(at)) || NEGATIONS.contains(words.get(at)))) {
            negated |= NEGATIONS.contains(words.get(at));
            at++;
        }
        if (at == words.size()) return false;
        String word = words.get(at);
        if (negated) return HELD.contains(word) && !someoneDidNotDo(words.subList(0, at));
        // "CPN2, manque de fer" is a complaint, not a missed visit.
        boolean complaint = at + 1 < words.size() && Set.of("d", "de").contains(words.get(at + 1));
        return CALLED_OFF.contains(word) && !(complaint && word.equals("manque"));
    }

    private static PriceListSystemKey clinicianKey(Staff staff) {
        if (staff == null || staff.getJobTitle() == null) return null;
        JobTitle title = staff.getJobTitle();
        if (title == JobTitle.MIDWIFE) return PriceListSystemKey.CONSULTATION_MIDWIFE;
        if (title == JobTitle.NURSE || title == JobTitle.NURSE_PRACTITIONER) return PriceListSystemKey.CONSULTATION_NURSE;
        if (title == JobTitle.SURGEON) return PriceListSystemKey.CONSULTATION_SURGERY;
        if (title != JobTitle.DOCTOR && title != JobTitle.PHYSICIAN) return null;
        String specialty = fold(staff.getSpecialization()).strip().replace('_', ' ');
        if (specialty.isEmpty() || specialty.equals("general practice") || specialty.equals("other")) return null;
        PriceListSystemKey specific = departmentKey(specialty);
        return specific != null ? specific : PriceListSystemKey.CONSULTATION_SPECIALIST;
    }

    // Exhaustive on purpose. An added encounter type must declare its billing behaviour.
    static PriceListSystemKey baseKey(EncounterType type) {
        if (type == null) return PriceListSystemKey.CONSULTATION_DEFAULT;
        return switch (type) {
            case EMERGENCY -> PriceListSystemKey.CONSULTATION_EMERGENCY;
            case FOLLOW_UP -> PriceListSystemKey.CONSULTATION_FOLLOW_UP;
            case SURGERY -> PriceListSystemKey.CONSULTATION_SURGERY;
            case CONSULTATION, OUTPATIENT, INPATIENT, TELEHEALTH, LAB -> PriceListSystemKey.CONSULTATION_DEFAULT;
        };
    }

    public static List<PriceListSystemKey> keysFor(EncounterType type, String departmentName, String departmentCode,
                                                   LocalDateTime arrivedAt) {
        String department = fold(departmentName) + " | " + fold(departmentCode);
        List<PriceListSystemKey> keys = new ArrayList<>();
        PriceListSystemKey base = baseKey(type);
        if (base == PriceListSystemKey.CONSULTATION_EMERGENCY || EMERGENCY.matcher(department).find()) {
            if (isNightOrSunday(arrivedAt)) {
                keys.add(PriceListSystemKey.CONSULTATION_EMERGENCY_NIGHT);
            }
            keys.add(PriceListSystemKey.CONSULTATION_EMERGENCY);
        } else {
            if (base != PriceListSystemKey.CONSULTATION_DEFAULT) {
                keys.add(base);
            }
            PriceListSystemKey ofDepartment = departmentKey(department);
            if (ofDepartment != null && ofDepartment != base) {
                keys.add(ofDepartment);
            }
        }
        keys.add(PriceListSystemKey.CONSULTATION_DEFAULT);
        return List.copyOf(keys);
    }

    /**
     * QA r117 M-02: the tariff a visit of this kind usually takes, for a count of visits: its type, its department,
     * else its clinician. The hour and the words of the visit's reason are not known here.
     */
    static PriceListSystemKey usualKey(EncounterType type, String departmentName, String departmentCode, Staff clinician) {
        List<PriceListSystemKey> keys = keysFor(type, departmentName, departmentCode, null);
        if (keys.size() > 1) return keys.get(0);
        PriceListSystemKey own = clinicianKey(clinician);
        return own == null ? PriceListSystemKey.CONSULTATION_DEFAULT : own;
    }

    /** The fallback's label says so: on the line, on the invoice and to the cashier. */
    static TariffResolver.Tariff asFallback(TariffResolver.Tariff tariff) {
        return new TariffResolver.Tariff(tariff.itemId(), tariff.priceId(), asFallback(tariff.label()),
            tariff.unitPrice());
    }

    /** The words of a line billed at the price of something else, for want of its own. */
    static String asFallback(String label) {
        return com.example.hms.utility.MessageUtil.resolveLabel(null, FALLBACK_LABEL, "{0} (default rate applied)")
            .replace("{0}", label);
    }

    public static TariffResolver.Tariff labelFallback(List<PriceListSystemKey> keys, PriceListSystemKey key,
                                                      TariffResolver.Tariff tariff) {
        return key != PriceListSystemKey.CONSULTATION_DEFAULT || keys.size() == 1 ? tariff : asFallback(tariff);
    }

    /** Whether {@code at} falls in the night window or on a Sunday; false when the hour is unknown. */
    static boolean isNightOrSunday(LocalDateTime at) {
        if (at == null) {
            return false;
        }
        LocalTime time = at.toLocalTime();
        return DayOfWeek.SUNDAY.equals(at.getDayOfWeek()) || !time.isBefore(NIGHT_FROM) || time.isBefore(NIGHT_UNTIL);
    }

    /** Postnatal before antenatal and both before gynaecology: the CPON and the CPN of a maternity are their own. */
    private static PriceListSystemKey departmentKey(String department) {
        if (POSTNATAL.matcher(department).find()) {
            return PriceListSystemKey.CONSULTATION_POSTNATAL;
        }
        if (PRENATAL.matcher(department).find()) {
            return PriceListSystemKey.CONSULTATION_PRENATAL;
        }
        if (PAEDIATRICS.matcher(department).find()) {
            return PriceListSystemKey.CONSULTATION_PAEDIATRICS;
        }
        if (GYNAECOLOGY.matcher(department).find()) {
            return PriceListSystemKey.CONSULTATION_GYNAECOLOGY;
        }
        if (SURGERY.matcher(department).find()) {
            return PriceListSystemKey.CONSULTATION_SURGERY;
        }
        if (INTERNAL_MEDICINE.matcher(department).find()) {
            return PriceListSystemKey.CONSULTATION_INTERNAL_MEDICINE;
        }
        return null;
    }

    /** Lower case, without accents; empty for null. */
    private static String fold(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
