package com.example.hms.architecture;

import com.example.hms.controller.MeController;
import com.example.hms.controller.PatientImagingPortalController;
import com.example.hms.controller.PatientPortalController;
import com.example.hms.controller.support.ForeignOrganisationDemographics;
import com.example.hms.testsupport.ControllerMappingRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A hospital of another organisation reads a patient's contact details masked, whichever answer carries them
 * ({@link ForeignOrganisationDemographics}). Over Spring's mapping registry, every response a hospital's staff can
 * receive (the patient's own record and the proxy views aside) is walked through its generics and nested types:
 * <ol>
 *   <li>a record of a patient (a type with a {@code patientId}, or whose {@code id} is the patient) carries no
 *       contact field that the shaping neither masks nor names in {@link #KEPT} with a reason;</li>
 *   <li>a shaped type is only nested where the shaping walks into it.</li>
 * </ol>
 * {@code ForeignOrganisationDemographicsTest} proves that each field the shaping names is masked or left out.
 */
@DisplayName("A patient's contact details reach another organisation's staff masked, through one shaping")
class ForeignOrganisationDemographicsGuardTest {

    /**
     * A field naming a way to reach the patient or the people around them, an identifier another hospital or an
     * insurer gave them, or where they live: the contacts, the guardians and next of kin, the insurance member, the
     * national identifier, a previous address. A value already masked ({@code masked...}) is shaped by construction.
     */
    private static final Pattern PERSONAL_FIELD = Pattern.compile(
        "(?i)(patient)?(primary)?(phone|phonenumber|phonenumberprimary|phonenumbersecondary|mobile|email|username"
            + "|address|addressline1|addressline2|zipcode|postalcode)|patientprimaryphone|emergencycontact.*"
            + "|hospitalmrns|hospitalmrnmap|guardians?|guardian(name|phone|email|contact)|nextofkin.*"
            + "|holder(name|phone|email|relationship)|subscriber.*|requester(name|contact|phone|email)"
            + "|recipient(name|phone|email|relationship)?|memberid|membernumber|policynumber|groupnumber"
            + "|nationaluniqueid|nationalid|destinationphone|documentreference.*|identifiers?|target");

    /** A path naming one patient: every type such an answer carries is shaped, or kept with a reason. */
    private static final Pattern PATIENT_PATH = Pattern.compile(".*/patients?/\\{[^}]+}(/.*)?");

    /** The types whose {@code id} is the patient's (the others name the patient in {@code patientId}). */
    private static final Set<String> PATIENT_IDENTITY_TYPES = Set.of("PatientResponseDTO", "PatientLookupDTO",
        "PatientHeaderDTO");

    private static final String ACCOUNT_REASON = "an account, read only by a hospital where it holds a role "
        + "(UserServiceImpl#getUserById, accountAccess.canView); a registration gives no role, so another "
        + "organisation's link does not reach it";

    /** Type#field a patient record carries unshaped, and why it is not the patient's contact. */
    private static final Map<String, String> KEPT = Map.ofEntries(
        Map.entry("BreakGlassSessionResponseDTO#userName", "the staff member who declared the session, not the patient"),
        Map.entry("SessionBootstrapResponseDTO#email", "the caller's own account at sign-in"),
        Map.entry("SessionBootstrapResponseDTO#username", "the caller's own account at sign-in"),
        Map.entry("UserResponseDTO#email", ACCOUNT_REASON),
        Map.entry("UserResponseDTO#phoneNumber", ACCOUNT_REASON),
        Map.entry("UserResponseDTO#username", ACCOUNT_REASON),
        Map.entry("AccessLogEntryDTO#recipientName", ForeignOrganisationKeptTypes.DISCLOSURES),
        Map.entry("AccessLogEntryDTO#recipientRelationship", ForeignOrganisationKeptTypes.DISCLOSURES),
        Map.entry("EligibilityResponseDTO#memberId", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("FrontDeskPatientSnapshotDTO.InsuranceSummary#policyNumber", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("InvoicePayerShareDTO#policyNumber", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("InvoicePayerShareDTO#subscriberName", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("InvoicePayerShareDTO#subscriberRelationship", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceResponseDTO#groupNumber", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceResponseDTO#policyNumber", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceResponseDTO#subscriberName", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceResponseDTO#subscriberRelationship", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceSummaryDTO#groupNumber", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceSummaryDTO#policyNumber", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceSummaryDTO#subscriberName", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("PatientInsuranceSummaryDTO#subscriberRelationship", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("RoiRequestResponseDTO#requesterName", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("RoiRequestResponseDTO#requesterContact", ForeignOrganisationKeptTypes.THIS_HOSPITAL),
        Map.entry("OtherHospitalInsuranceDTO#holderRelationship", ForeignOrganisationKeptTypes.OTHER_HOSPITAL_POLICY),
        Map.entry("OtherHospitalInsuranceDTO#policyNumber", ForeignOrganisationKeptTypes.OTHER_HOSPITAL_POLICY),
        Map.entry("MinorReleaseOverviewDTO#guardians", ForeignOrganisationKeptTypes.GUARDIANS),
        Map.entry("MinorReleaseOverviewDTO.Guardian#holderName", ForeignOrganisationKeptTypes.GUARDIANS),
        Map.entry("ProxySensitiveReleaseDTO#holderName", ForeignOrganisationKeptTypes.GUARDIANS),
        Map.entry("GuardianAccessOverviewDTO.GrantResponse#documentReferenceEnding",
            ForeignOrganisationKeptTypes.GUARDIANS),
        Map.entry("NotificationDeliveryStatusDTO#target", ForeignOrganisationKeptTypes.MASKED),
        Map.entry("PortalActivationSmsStatusDTO#recipient", ForeignOrganisationKeptTypes.MASKED),
        Map.entry("HospitalResponseDTO#address", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("HospitalResponseDTO#email", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("HospitalResponseDTO#phoneNumber", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("HospitalResponseDTO#zipCode", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("PharmacyLocationResponseDTO#addressLine1", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("PharmacyLocationResponseDTO#addressLine2", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("PharmacyLocationResponseDTO#phoneNumber", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("PharmacyLocationResponseDTO#postalCode", ForeignOrganisationKeptTypes.PUBLIC_CONTACTS),
        Map.entry("FollowUpAppointmentDTO#phoneNumber", "the follow-up provider's number, not the patient's"),
        Map.entry("NurseHandoffSummaryDTO#recipientName", "the nurse who takes the handoff, not the patient"),
        Map.entry("ReferralClinicianSummaryDTO#username", "the referring or receiving clinician, not the patient"));

    /** A type an answer about one patient carries as it is, and why: {@link ForeignOrganisationKeptTypes}. */
    private static final Map<String, String> KEPT_TYPES = ForeignOrganisationKeptTypes.TYPES;

    /** The holders the shaping walks into: a shaped type anywhere else goes out unshaped. */
    private static final Set<Class<?>> SHAPE_WALKS_INTO = Set.of(
        com.example.hms.payload.dto.ApiResponseWrapper.class,
        com.example.hms.payload.dto.PatientRecordDTO.class,
        com.example.hms.payload.dto.DoctorPatientRecordDTO.class,
        com.example.hms.payload.dto.PatientConsentResponseDTO.class,
        com.example.hms.payload.dto.RecentActivityDTO.class,
        com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.class);

    private static boolean ownRecord(HandlerMethod handler) {
        return PatientPortalController.class.isAssignableFrom(handler.getBeanType())
            || MeController.class.isAssignableFrom(handler.getBeanType())
            || PatientImagingPortalController.class.isAssignableFrom(handler.getBeanType());
    }

    @Test
    @DisplayName("every patient record staff receive has its contact fields shaped or reasoned")
    void everyContactFieldIsShaped() {
        Set<String> found = new TreeSet<>();
        Set<String> used = new HashSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            boolean meOnly = info.getPathPatternsCondition() != null
                && info.getPathPatternsCondition().getPatternValues().stream().allMatch(p -> p.startsWith("/me/"));
            if (!ownRecord(handler) && !meOnly) {
                walk(handler.getMethod().getGenericReturnType(), new HashSet<>(), patientPath(info), name(handler),
                    found, used);
            }
        });
        assertThat(found).as("mask it in ForeignOrganisationDemographics#shape, or say in KEPT why it is not the "
            + "patient's contact").isEmpty();
        Set<String> stale = new TreeSet<>(KEPT.keySet());
        stale.removeAll(used);
        assertThat(stale).as("listed, and no answer carries it any more").isEmpty();
    }

    @Test
    @DisplayName("every type an answer about one patient carries is shaped or kept with a reason")
    void everyTypeUnderOnePatientIsClassified() {
        Set<String> unlisted = new TreeSet<>();
        Set<String> used = new HashSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (!ownRecord(handler) && patientPath(info)) {
                Set<Class<?>> reached = new HashSet<>();
                reach(handler.getMethod().getGenericReturnType(), reached);
                for (Class<?> type : reached) {
                    String key = simpleName(type);
                    if (ForeignOrganisationDemographics.SHAPED.containsKey(type)) {
                        continue;
                    }
                    if (KEPT_TYPES.containsKey(key)) {
                        used.add(key);
                    } else {
                        unlisted.add(key + " via " + name(handler));
                    }
                }
            }
        });
        assertThat(unlisted).as("shape it in ForeignOrganisationDemographics, or say in KEPT_TYPES why another "
            + "organisation's staff may read it as it is").isEmpty();
        Set<String> stale = new TreeSet<>(KEPT_TYPES.keySet());
        stale.removeAll(used);
        assertThat(stale).as("listed, and no answer about one patient carries it any more").isEmpty();
    }

    @Test
    @DisplayName("the type rule sees a new answer type, and a new personal field")
    void theRulesSeeANewType() {
        Set<Class<?>> reached = new HashSet<>();
        reach(Unlisted.class, reached);
        assertThat(reached).contains(Unlisted.class, Unlisted.Nested.class);
        assertThat(KEPT_TYPES).doesNotContainKey(simpleName(Unlisted.class));
        assertThat(ForeignOrganisationDemographics.SHAPED).doesNotContainKey(Unlisted.class);
        assertThat(PERSONAL_FIELD.matcher("guardianName").matches()).isTrue();
        assertThat(PERSONAL_FIELD.matcher("memberId").matches()).isTrue();
        assertThat(PERSONAL_FIELD.matcher("address").matches()).isTrue();
        assertThat(PERSONAL_FIELD.matcher("diagnosis").matches()).isFalse();
        assertThat(PATIENT_PATH.matcher("/patients/{id}/address-history").matches()).isTrue();
        assertThat(PATIENT_PATH.matcher("/patient-insurances/patient/{patientId}/other-hospitals").matches())
            .isTrue();
        assertThat(PATIENT_PATH.matcher("/patients/search").matches()).isFalse();
    }

    /** Stands for an answer type added later, under a patient's path, that nobody classified. */
    @SuppressWarnings("unused")
    static class Unlisted {
        private Nested nested;

        static class Nested {
            private String address;
        }
    }

    @Test
    @DisplayName("a shaped type is only nested where the shaping reaches it")
    void aShapedTypeIsOnlyNestedWhereTheShapingReachesIt() {
        Set<String> unreached = new TreeSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (!ownRecord(handler)) {
                nested(handler.getMethod().getGenericReturnType(), new HashSet<>(), unreached);
            }
        });
        assertThat(unreached).as("teach ForeignOrganisationDemographics#visit to walk into the holder").isEmpty();
    }

    private static void walk(Type type, Set<Class<?>> seen, boolean onePatient, String handler, Set<String> found,
                             Set<String> used) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                walk(bound, seen, onePatient, handler, found, used);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            walk(parameterized.getRawType(), seen, onePatient, handler, found, used);
            for (Type argument : parameterized.getActualTypeArguments()) {
                walk(argument, seen, onePatient, handler, found, used);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && seen.add(raw)) {
            boolean patientRecord = onePatient || PATIENT_IDENTITY_TYPES.contains(raw.getSimpleName())
                || declares(raw, "patientId");
            for (Field field : raw.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (patientRecord && PERSONAL_FIELD.matcher(field.getName()).matches()
                        && !field.getName().toLowerCase(java.util.Locale.ROOT).contains("masked")) {
                    judge(raw, field, handler, found, used);
                }
                walk(field.getGenericType(), seen, onePatient, handler, found, used);
            }
        }
    }

    private static void judge(Class<?> owner, Field field, String handler, Set<String> found, Set<String> used) {
        Set<String> shaped = ForeignOrganisationDemographics.SHAPED.get(owner);
        if (shaped != null && shaped.contains(field.getName())) {
            return;
        }
        String typeName = owner.getName().substring(owner.getName().lastIndexOf('.') + 1).replace('$', '.');
        String key = typeName + "#" + field.getName();
        if (KEPT.containsKey(key)) {
            used.add(key);
        } else {
            found.add(key + " via " + handler);
        }
    }

    private static void nested(Type type, Set<Class<?>> seen, Set<String> unreached) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                nested(bound, seen, unreached);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            for (Type argument : parameterized.getActualTypeArguments()) {
                nested(argument, seen, unreached);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && seen.add(raw)) {
            for (Field field : raw.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Set<Class<?>> held = new HashSet<>();
                collect(field.getGenericType(), held);
                held.retainAll(ForeignOrganisationDemographics.SHAPED.keySet());
                if (!held.isEmpty() && !SHAPE_WALKS_INTO.contains(raw)) {
                    unreached.add(raw.getSimpleName() + "#" + field.getName());
                }
                nested(field.getGenericType(), seen, unreached);
            }
        }
    }

    private static void collect(Type type, Set<Class<?>> out) {
        if (type instanceof ParameterizedType parameterized) {
            for (Type argument : parameterized.getActualTypeArguments()) {
                collect(argument, out);
            }
        } else if (type instanceof Class<?> raw) {
            out.add(raw);
        }
    }

    private static boolean declares(Class<?> type, String fieldName) {
        for (Field field : type.getDeclaredFields()) {
            if (field.getName().equals(fieldName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean patientPath(RequestMappingInfo info) {
        return info.getPathPatternsCondition() != null
            && info.getPathPatternsCondition().getPatternValues().stream()
                .anyMatch(pattern -> PATIENT_PATH.matcher(pattern).matches());
    }

    /** Every application type a declared return type carries, through generics and fields. */
    private static void reach(Type type, Set<Class<?>> reached) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                reach(bound, reached);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            reach(parameterized.getRawType(), reached);
            for (Type argument : parameterized.getActualTypeArguments()) {
                reach(argument, reached);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && reached.add(raw)) {
            for (Field field : raw.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    reach(field.getGenericType(), reached);
                }
            }
        }
    }

    private static String simpleName(Class<?> type) {
        return type.getName().substring(type.getName().lastIndexOf('.') + 1).replace('$', '.');
    }

    private static String name(HandlerMethod handler) {
        return handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName();
    }
}
