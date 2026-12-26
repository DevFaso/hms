package com.example.hms.security.audit;

import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;

/**
 * Whether a handler takes the {@code patientId} request parameter.
 *
 * <p>A request can carry any parameter; only one the handler binds says which
 * patient the handler read. {@code GET /prescriptions/{id}?patientId=…} with a
 * handler that takes no such parameter names nobody by it: the parameter is
 * ignored there, as the handler ignores it. A handler binds the parameter
 * with a {@code @RequestParam} of that name, or with a filter object (a
 * parameter of one of this application's payload types, bound from the query
 * string) that has a {@code patientId} field.
 *
 * <p>{@code PatientAccessCoverageTest} reads the same names through
 * {@link #namesOf(Method)}, so the guard and the interceptor agree on what a
 * handler binds.
 */
final class PatientRequestParameter {

    static final String NAME = "patientId";

    private static final String OWN_TYPES = "com.example.hms.payload.";

    private static final ClassValue<Boolean> HAS_PATIENT_FIELD = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return fieldNamesOf(type).contains(NAME);
        }
    };

    private PatientRequestParameter() {
    }

    /** True when the handler binds a request parameter named {@code patientId}. */
    static boolean boundBy(Method handler) {
        for (Parameter parameter : handler.getParameters()) {
            RequestParam requestParam = parameter.getAnnotation(RequestParam.class);
            if (requestParam != null) {
                if (NAME.equals(nameOf(requestParam, parameter))) {
                    return true;
                }
            } else if (isFilterObject(parameter) && HAS_PATIENT_FIELD.get(parameter.getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The value the handler was given for {@code patientId}, as Spring binds
     * it, or null when the handler binds no such parameter or the request has
     * none. The first value when the name is given twice. A filter object is
     * also bound from {@code patientId[]} (the data binder's alias for a
     * field); a {@code @RequestParam} is not.
     */
    static String valueFor(Method handler, jakarta.servlet.http.HttpServletRequest request) {
        boolean byRequestParam = false;
        boolean byFilterObject = false;
        for (Parameter parameter : handler.getParameters()) {
            RequestParam requestParam = parameter.getAnnotation(RequestParam.class);
            if (requestParam != null) {
                byRequestParam |= NAME.equals(nameOf(requestParam, parameter));
            } else {
                byFilterObject |= isFilterObject(parameter) && HAS_PATIENT_FIELD.get(parameter.getType());
            }
        }
        if (!byRequestParam && !byFilterObject) {
            return null;
        }
        String value = request.getParameter(NAME);
        if (value == null && byFilterObject) {
            value = request.getParameter(NAME + "[]");
        }
        return value == null || value.isBlank() ? null : value;
    }

    /** Every name the handler binds from the query string: its {@code @RequestParam}s and its filter objects' fields. */
    static List<String> namesOf(Method handler) {
        List<String> names = new ArrayList<>();
        for (Parameter parameter : handler.getParameters()) {
            RequestParam requestParam = parameter.getAnnotation(RequestParam.class);
            if (requestParam != null) {
                names.add(nameOf(requestParam, parameter));
            } else if (isFilterObject(parameter)) {
                names.addAll(fieldNamesOf(parameter.getType()));
            }
        }
        return names;
    }

    private static String nameOf(RequestParam requestParam, Parameter parameter) {
        String declared = requestParam.name().isEmpty() ? requestParam.value() : requestParam.name();
        return declared.isEmpty() ? parameter.getName() : declared;
    }

    /** One of this application's payload types, bound from the query string and from nowhere else. */
    private static boolean isFilterObject(Parameter parameter) {
        Class<?> type = parameter.getType();
        return type.getName().startsWith(OWN_TYPES)
            && !type.isEnum()
            && !type.isAnnotation()
            && parameter.getAnnotation(PathVariable.class) == null
            && parameter.getAnnotation(RequestHeader.class) == null
            && parameter.getAnnotation(RequestBody.class) == null
            && parameter.getAnnotation(RequestAttribute.class) == null
            && parameter.getAnnotation(CookieValue.class) == null;
    }

    private static List<String> fieldNamesOf(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    names.add(field.getName());
                }
            }
        }
        return names;
    }
}
