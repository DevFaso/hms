package com.example.hms.security.audit;

import com.example.hms.payload.dto.ApiResponseWrapper;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Which patient an answer is about, read from the answer itself.
 *
 * <p>{@code GET /prescriptions/{id}} names a prescription, not a patient: the
 * request cannot say whose record was read, the record it returns can. A
 * record names its patient with a {@code patientId} property, or with a
 * {@code patient} property that itself has a {@code patientId} or an
 * {@code id}. {@link PatientReadAnswerProbe} asks this class on every
 * successful read and hands the result to
 * {@link PatientAccessAuditInterceptor}.
 *
 * <p><b>A list is not read this way by default.</b> A worklist shows many
 * patients, and an audit row attributes one access to one person. A list
 * whose rows all belong to one record (the specimens of an order, the
 * dispensings of a prescription) declares it with
 * {@link PatientAccessAudited#fromAnswer()}; its rows are then read, and they
 * must all name the same patient.
 *
 * <p><b>The record outranks the request.</b> When the handler was also given
 * a {@code patientId} parameter, what it returned says whose record was
 * read: a single record's patient is the one recorded, and the rows of a list
 * ({@link #ofRows}) confirm the parameter, replace it when they name one
 * other patient, or cancel it when they name several.
 *
 * <p>The same rule ({@link #namesPatient(Class)}) is what
 * {@code PatientAccessCoverageTest} applies to every endpoint's answer type,
 * so the guard and the running application cannot disagree on what is
 * covered.
 */
final class PatientOfAnswer {

    private static final List<String> ID_ACCESSORS = List.of("getPatientId", "patientId");
    private static final List<String> PATIENT_ACCESSORS = List.of("getPatient", "patient");
    private static final List<String> NESTED_ID_ACCESSORS = List.of("getPatientId", "patientId", "getId", "id");

    /** The accessors that lead from a record of this class to its patient id; empty when it names none. */
    private static final ClassValue<List<Method>> PATHS = new ClassValue<>() {
        @Override
        protected List<Method> computeValue(Class<?> type) {
            return pathOf(type);
        }
    };

    private PatientOfAnswer() {
    }

    /**
     * The one patient the answer is about, or null: no patient named, a list
     * the endpoint did not declare as one patient's, or rows of several patients.
     */
    static UUID of(Object body, boolean rowsOfOnePatient) {
        Object answer = unwrap(body);
        if (answer == null) {
            return null;
        }
        Iterable<?> rows = rowsOf(answer);
        if (rows == null) {
            return ofRecord(answer);
        }
        if (!rowsOfOnePatient) {
            return null;
        }
        UUID only = null;
        for (Object row : rows) {
            UUID patient = ofRecord(row);
            if (patient == null || (only != null && !only.equals(patient))) {
                return null;
            }
            only = patient;
        }
        return only;
    }

    /** {@link #ofRows}: the rows name more than one patient. */
    static final Object SEVERAL_PATIENTS = new Object() {
        @Override
        public String toString() {
            return "several patients";
        }
    };

    /**
     * Whose rows a list holds, for a read whose handler was given a patient:
     * the one patient the rows name (a {@link UUID}), {@link #SEVERAL_PATIENTS}
     * when they name more than one, or null when the answer is not a list or
     * its rows name nobody. A row without a patient is passed over.
     */
    static Object ofRows(Object body) {
        Object answer = unwrap(body);
        Iterable<?> rows = answer == null ? null : rowsOf(answer);
        if (rows == null) {
            return null;
        }
        UUID only = null;
        for (Object row : rows) {
            UUID patient = ofRecord(row);
            if (patient != null && only != null && !only.equals(patient)) {
                return SEVERAL_PATIENTS;
            }
            only = patient != null ? patient : only;
        }
        return only;
    }

    /** Whether a record of this class names its patient in a way {@link #of} reads. */
    static boolean namesPatient(Class<?> type) {
        return type != null && !PATHS.get(type).isEmpty();
    }

    private static Object unwrap(Object body) {
        Object answer = body;
        // Two layers at most in this codebase: a wrapper around an optional.
        for (int depth = 0; depth < 4; depth++) {
            switch (answer) {
                case ApiResponseWrapper<?> wrapper -> answer = wrapper.getData();
                case Optional<?> optional -> answer = optional.orElse(null);
                case null, default -> {
                    return answer;
                }
            }
        }
        return answer;
    }

    /** The rows of a list, a page, a slice or an array; null for a single record. */
    private static Iterable<?> rowsOf(Object answer) {
        if (answer instanceof Iterable<?> iterable) {
            return iterable;
        }
        if (answer instanceof Object[] array) {
            return List.of(array);
        }
        return null;
    }

    private static UUID ofRecord(Object value) {
        if (value == null || value instanceof Map<?, ?>) {
            return null;
        }
        Object current = value;
        try {
            for (Method accessor : PATHS.get(value.getClass())) {
                current = accessor.invoke(current);
                if (current == null) {
                    return null;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException unreadable) {
            // The answer is still written; this read is simply not attributed from it.
            return null;
        }
        if (current == value) {
            return null;
        }
        if (current instanceof UUID id) {
            return id;
        }
        try {
            return current instanceof String text ? UUID.fromString(text) : null;
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    private static List<Method> pathOf(Class<?> type) {
        if (type.isPrimitive() || type.isArray() || type.isEnum() || type.getName().startsWith("java.")) {
            return List.of();
        }
        Method direct = accessor(type, ID_ACCESSORS, true);
        if (direct != null) {
            return List.of(direct);
        }
        Method patient = accessor(type, PATIENT_ACCESSORS, false);
        if (patient != null) {
            Class<?> nested = patient.getReturnType();
            if (!nested.isPrimitive() && !nested.getName().startsWith("java.")) {
                Method nestedId = accessor(nested, NESTED_ID_ACCESSORS, true);
                if (nestedId != null) {
                    return List.of(patient, nestedId);
                }
            }
        }
        return List.of();
    }

    /** A public, parameterless instance accessor of one of the names; an id accessor returns a UUID or a text. */
    private static Method accessor(Class<?> type, List<String> names, boolean id) {
        if (!Modifier.isPublic(type.getModifiers())) {
            return null;
        }
        for (String name : names) {
            try {
                Method method = type.getMethod(name);
                boolean typed = !id || method.getReturnType() == UUID.class || method.getReturnType() == String.class;
                if (typed && !Modifier.isStatic(method.getModifiers())) {
                    return method;
                }
            } catch (NoSuchMethodException absent) {
                // The next name.
            }
        }
        return null;
    }
}
