package com.example.hms.controller.support;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.service.support.PatientSafeView;
import org.springframework.core.MethodParameter;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Collection;
import java.util.List;

/**
 * QA D1429, coordinator's decision: why the desk overbooked a visit is free text written by staff for
 * staff, and it reaches neither a patient nor a proxy. The same holds for the rest of the desk's
 * working fields on an appointment (its notes, why a status changed, who booked it, contact details,
 * staff record ids): a patient receives what the patient screens show. One place, on the way out, because a patient reads
 * appointments through {@code /me/patient/**} (their own and, as a proxy, someone else's) and through the
 * {@code /appointments} reads that admit ROLE_PATIENT.
 *
 * <p>On the portal paths for everybody, since a staff member can be a proxy; elsewhere for a caller who is
 * nothing but a patient. The staff appointment is replaced by the patient's own type on the way out.
 */
@ControllerAdvice
public class PatientResponseShaping implements ResponseBodyAdvice<Object> {

    private static final String PATIENT = "ROLE_PATIENT";
    private static final String ROLE_PREFIX = "ROLE_";
    private static final List<String> PATIENT_PATH_PREFIXES = List.of("/me/patient/", "/api/me/patient/");

    @Override
    public boolean supports(@NonNull MethodParameter returnType,
                            @NonNull Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, @NonNull MethodParameter returnType,
                                  @NonNull MediaType selectedContentType,
                                  @NonNull Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  @NonNull ServerHttpRequest request, @NonNull ServerHttpResponse response) {
        if (body != null && !(body instanceof byte[]) && (isPatientPath(request) || isPatientOnly())) {
            return shape(body);
        }
        return body;
    }

    private static boolean isPatientPath(ServerHttpRequest request) {
        String path = request.getURI().getPath();
        return path != null && PATIENT_PATH_PREFIXES.stream().anyMatch(path::startsWith);
    }

    private static boolean isPatientOnly() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return false;
        }
        List<String> roles = authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .filter(authority -> authority != null && authority.startsWith(ROLE_PREFIX))
            .toList();
        return roles.contains(PATIENT) && roles.stream().allMatch(PATIENT::equals);
    }

    /**
     * One response body as a patient receives it, through its wrappers: every staff appointment in it is
     * replaced by the patient's own type ({@code PortalAppointmentDTO}), so a field the patient does not
     * get is absent from the JSON. Nothing is blanked in place: a primitive set to its default would go
     * out as a wrong {@code false}. A body that holds no appointment comes back as it was.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object shape(Object body) {
        switch (body) {
            case Page<?> page -> {
                return page.getContent().stream().anyMatch(PatientResponseShaping::changes)
                    ? page.map(PatientResponseShaping::shapeIfPresent) : page;
            }
            case Collection<?> many -> {
                return many.stream().anyMatch(PatientResponseShaping::changes)
                    ? many.stream().map(PatientResponseShaping::shapeIfPresent)
                        .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new))
                    : many;
            }
            case ApiResponseWrapper wrapper -> {
                if (changes(wrapper.getData())) {
                    wrapper.setData(shape(wrapper.getData()));
                }
                return wrapper;
            }
            case AppointmentResponseDTO appointment -> {
                return PatientSafeView.appointment(appointment);
            }
            default -> {
                // No staff-only field: PatientResponseShapingTest keeps the holders known.
                return body;
            }
        }
    }

    /** Whether shaping this body replaces anything in it. */
    private static boolean changes(Object body) {
        return switch (body) {
            case null -> false;
            case Page<?> page -> page.getContent().stream().anyMatch(PatientResponseShaping::changes);
            case Collection<?> many -> many.stream().anyMatch(PatientResponseShaping::changes);
            case ApiResponseWrapper<?> wrapper -> changes(wrapper.getData());
            case AppointmentResponseDTO appointment -> true;
            default -> false;
        };
    }

    private static Object shapeIfPresent(Object body) {
        return body == null ? null : shape(body);
    }
}
