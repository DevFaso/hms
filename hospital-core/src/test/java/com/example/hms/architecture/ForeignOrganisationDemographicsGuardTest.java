package com.example.hms.architecture;

import com.example.hms.controller.MeController;
import com.example.hms.controller.PatientImagingPortalController;
import com.example.hms.controller.PatientPortalController;
import com.example.hms.controller.support.ForeignOrganisationDemographics;
import com.example.hms.testsupport.ControllerMappingRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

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

    /** A field naming a way to reach the patient, or the numbers another hospital gave them. */
    private static final Pattern CONTACT_FIELD = Pattern.compile(
        "(?i)(patient)?(primary)?(phone|phonenumber|phonenumberprimary|phonenumbersecondary|mobile|email|username"
            + "|address|addressline1|addressline2|zipcode|postalcode)|patientprimaryphone|emergencycontact.*"
            + "|hospitalmrns|hospitalmrnmap");

    /** The types whose {@code id} is the patient's (the others name the patient in {@code patientId}). */
    private static final Set<String> PATIENT_IDENTITY_TYPES = Set.of("PatientResponseDTO", "PatientLookupDTO");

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
        Map.entry("UserResponseDTO#username", ACCOUNT_REASON));

    /** The holders the shaping walks into: a shaped type anywhere else goes out unshaped. */
    private static final Set<Class<?>> SHAPE_WALKS_INTO = Set.of(
        com.example.hms.payload.dto.ApiResponseWrapper.class,
        com.example.hms.payload.dto.PatientRecordDTO.class,
        com.example.hms.payload.dto.DoctorPatientRecordDTO.class,
        com.example.hms.payload.dto.PatientConsentResponseDTO.class,
        com.example.hms.payload.dto.RecentActivityDTO.class);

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
                walk(handler.getMethod().getGenericReturnType(), new HashSet<>(), name(handler), found, used);
            }
        });
        assertThat(found).as("mask it in ForeignOrganisationDemographics#shape, or say in KEPT why it is not the "
            + "patient's contact").isEmpty();
        Set<String> stale = new TreeSet<>(KEPT.keySet());
        stale.removeAll(used);
        assertThat(stale).as("listed, and no answer carries it any more").isEmpty();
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

    private static void walk(Type type, Set<Class<?>> seen, String handler, Set<String> found, Set<String> used) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                walk(bound, seen, handler, found, used);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            walk(parameterized.getRawType(), seen, handler, found, used);
            for (Type argument : parameterized.getActualTypeArguments()) {
                walk(argument, seen, handler, found, used);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && seen.add(raw)) {
            boolean patientRecord = PATIENT_IDENTITY_TYPES.contains(raw.getSimpleName()) || declares(raw, "patientId");
            for (Field field : raw.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (patientRecord && CONTACT_FIELD.matcher(field.getName()).matches()) {
                    judge(raw, field, handler, found, used);
                }
                walk(field.getGenericType(), seen, handler, found, used);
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

    private static String name(HandlerMethod handler) {
        return handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName();
    }
}
