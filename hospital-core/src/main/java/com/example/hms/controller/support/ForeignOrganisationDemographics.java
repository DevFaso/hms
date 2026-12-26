package com.example.hms.controller.support;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.AppointmentSummaryDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.DoctorPatientRecordDTO;
import com.example.hms.payload.dto.DuplicateCandidateDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.EncounterTreatmentResponseDTO;
import com.example.hms.payload.dto.FrontDeskPatientSnapshotDTO;
import com.example.hms.payload.dto.GuarantorResponseDTO;
import com.example.hms.payload.dto.LabOrderResponseDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.PatientAddressHistoryDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.PatientHospitalRegistrationResponseDTO;
import com.example.hms.payload.dto.PatientLookupDTO;
import com.example.hms.payload.dto.PatientRecordDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.RecentActivityDTO;
import com.example.hms.payload.dto.registry.ProgramEnrollmentResponseDTO;
import com.example.hms.payload.dto.highrisk.HighRiskPregnancyCarePlanResponseDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.PatientServiceImpl;
import com.example.hms.service.support.PatientOrganisationBoundary;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * What a hospital of ANOTHER organisation reads of a patient's identity. The name, the sex, the date of birth,
 * the hospital's own record number and the clinical data hospitals share (allergies, the antibody flag,
 * read-only prescriptions) stay; the phone numbers and the e-mail are masked as in the registration match; the
 * username, the emergency contact, the street address (the previous ones too) and the other hospital's registration
 * date, record number and creation date are left out. A hospital of the patient's own organisation reads everything, unchanged.
 *
 * <p>One place, on the way out, for every answer of a caller acting at a hospital, whichever controller built it:
 * {@link #shape} is the one method, {@link #SHAPED} names its fields by type, and
 * {@code ForeignOrganisationDemographicsGuardTest} fails when a response staff can receive carries a patient's
 * contact field that is neither shaped here nor reasoned there. Whose patient it is comes from
 * {@link PatientOrganisationBoundary}.
 *
 * <p>It fails closed: a record keeps its contact details only when the boundary confirms, for that record's patient,
 * that the acting hospital is of the patient's own organisation. A record whose patient cannot be told, an id that
 * names no patient, and any caller with no acting hospital who is not a super-admin get the shaped view.
 *
 * <p>Not for {@code /me/**} (the caller's own record, or one they are a proxy for), a caller who holds the patient
 * role and nothing else, or a super-admin in global view. The DTOs are built per request and changed in place, so
 * the other answer shapings, before or after this one, read the same objects. The boundary arrives through an
 * {@link ObjectProvider}: a {@code @WebMvcTest} slice builds this advice without it and it does nothing; the
 * application always has it (a component of this module).
 */
@ControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class ForeignOrganisationDemographics implements ResponseBodyAdvice<Object> {

    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final String ROLE_PREFIX = "ROLE_";
    private static final List<String> OWN_RECORD_PREFIXES = List.of("/me/", "/api/me/");
    private static final UUID NIL = new UUID(0L, 0L);

    /** The fields {@link #shape} masks or leaves out, by response type: the guard reads this. */
    public static final Map<Class<?>, Set<String>> SHAPED = Map.ofEntries(
        Map.entry(PatientResponseDTO.class, Set.of("phoneNumberPrimary", "phoneNumberSecondary", "email",
            "patientEmail", "patientPhoneNumber", "username", "emergencyContactName", "emergencyContactPhone",
            "emergencyContactRelationship", "address", "addressLine1", "addressLine2", "zipCode", "postalCode",
            "mrn", "registrationDate", "primaryHospitalId", "primaryHospitalName", "primaryHospitalAddress",
            "primaryHospitalCode", "createdAt", "updatedAt")),
        Map.entry(PatientRecordDTO.class, Set.of("phoneNumberPrimary", "phoneNumberSecondary", "email",
            "emergencyContactName", "emergencyContactPhone", "emergencyContactRelationship", "address", "zipCode",
            "hospitalMRNs", "hospitalMrnMap")),
        Map.entry(PatientLookupDTO.class, Set.of("phoneNumberPrimary", "email")),
        Map.entry(PatientHospitalRegistrationResponseDTO.class, Set.of("patientUsername", "patientEmail",
            "patientPhone", "mri", "registrationDate")),
        Map.entry(AppointmentResponseDTO.class, Set.of("patientEmail", "patientPhone")),
        Map.entry(AppointmentSummaryDTO.class, Set.of("patientEmail", "patientPhone")),
        Map.entry(BillingInvoiceResponseDTO.class, Set.of("patientEmail", "patientPhone")),
        Map.entry(EncounterResponseDTO.class, Set.of("patientEmail", "patientPhoneNumber")),
        Map.entry(EncounterTreatmentResponseDTO.class, Set.of("patientPhoneNumber")),
        Map.entry(LabOrderResponseDTO.class, Set.of("patientEmail", "patientMrn")),
        Map.entry(LabResultResponseDTO.class, Set.of("patientEmail", "patientMrn")),
        Map.entry(PrescriptionResponseDTO.class, Set.of("patientEmail", "patientPhone")),
        Map.entry(HighRiskPregnancyCarePlanResponseDTO.class, Set.of("patientPrimaryPhone", "patientEmail",
            "patientMrn")),
        Map.entry(DuplicateCandidateDTO.class, Set.of("phone", "email")),
        Map.entry(FrontDeskPatientSnapshotDTO.class, Set.of("phone", "email", "address")),
        Map.entry(GuarantorResponseDTO.class, Set.of("phone", "email", "address")),
        Map.entry(ProgramEnrollmentResponseDTO.class, Set.of("phoneNumber")),
        Map.entry(PatientAddressHistoryDTO.class, Set.of("address")),
        Map.entry(PatientStoryboardDTO.PatientHeaderDTO.class, Set.of("mrn")));

    private final ObjectProvider<PatientOrganisationBoundary> boundaryProvider;

    public ForeignOrganisationDemographics(ObjectProvider<PatientOrganisationBoundary> boundaryProvider) {
        this.boundaryProvider = boundaryProvider;
    }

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
        if (body == null || body instanceof byte[] || body instanceof CharSequence || isOwnRecord(request)
            || isPatientOnly()) {
            return body;
        }
        PatientOrganisationBoundary boundary = boundaryProvider.getIfAvailable();
        if (boundary == null) {
            return body;
        }
        UUID actingHospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        if (actingHospitalId == null
            && ActingScopeResolver.currentScope() instanceof com.example.hms.security.tenant.ActingScope.Global) {
            return body;
        }
        Set<UUID> patients = new HashSet<>();
        boolean[] anyRecord = {false};
        visit(body, dto -> {
            anyRecord[0] = true;
            addIfPresent(patients, patientOf(dto));
        });
        if (!anyRecord[0]) {
            return body;
        }
        // Without an acting hospital nothing can be confirmed: every record is shaped.
        Set<UUID> foreign = actingHospitalId == null || patients.isEmpty() ? patients
            : boundary.foreignAmong(patients, actingHospitalId);
        shape(body, foreign, actingHospitalId);
        return body;
    }

    /**
     * Shapes, in place, every record in the answer whose patient is among {@code foreign} or cannot be told,
     * through its wrappers. The one method every patient-identity DTO a hospital's staff receive goes through.
     */
    public static void shape(Object body, Set<UUID> foreign, UUID actingHospitalId) {
        visit(body, dto -> {
            UUID patientId = patientOf(dto);
            if (patientId == null || foreign.contains(patientId)) {
                shapeOne(dto, actingHospitalId);
            }
        });
    }

    /** Calls {@code each} on every shaped type in the answer, through the holders an answer comes in. */
    private static void visit(Object body, Consumer<Object> each) {
        switch (body) {
            case null -> { /* nothing */ }
            case Page<?> page -> page.getContent().forEach(item -> visit(item, each));
            case Collection<?> many -> many.forEach(item -> visit(item, each));
            case ApiResponseWrapper<?> wrapper -> visit(wrapper.getData(), each);
            case Map<?, ?> map -> map.values().forEach(value -> visit(value, each));
            case PatientRecordDTO record -> {
                each.accept(record);
                List.of(record.getEncounters(), record.getTreatments(), record.getLabOrders(),
                        record.getLabResults(), record.getPrescriptions())
                    .forEach(list -> visit(list, each));
            }
            case DoctorPatientRecordDTO doctorView -> {
                visit(doctorView.getPatient(), each);
                visit(doctorView.getMedications(), each);
                visit(doctorView.getLabResults(), each);
            }
            case PatientConsentResponseDTO consent -> visit(consent.getPatient(), each);
            case PatientStoryboardDTO storyboard -> visit(storyboard.getPatient(), each);
            case RecentActivityDTO activity -> List.of(activity.getEncounters(), activity.getLabOrders(),
                    activity.getLabResults(), activity.getPrescriptions())
                .forEach(list -> visit(list, each));
            default -> {
                if (SHAPED.containsKey(body.getClass())) {
                    each.accept(body);
                }
            }
        }
    }

    /** The patient a shaped record is of. */
    static UUID patientOf(Object dto) {
        return switch (dto) {
            case PatientResponseDTO patient -> patient.getId();
            case PatientRecordDTO record -> record.getPatientId();
            case PatientLookupDTO lookup -> lookup.getId();
            case PatientHospitalRegistrationResponseDTO registration -> registration.getPatientId();
            case AppointmentResponseDTO appointment -> appointment.getPatientId();
            case AppointmentSummaryDTO appointment -> appointment.getPatientId();
            case BillingInvoiceResponseDTO invoice -> uuid(invoice.getPatientId());
            case EncounterResponseDTO encounter -> encounter.getPatientId();
            case EncounterTreatmentResponseDTO treatment -> treatment.getPatientId();
            case LabOrderResponseDTO order -> uuid(order.getPatientId());
            case LabResultResponseDTO result -> uuid(result.getPatientId());
            case PrescriptionResponseDTO prescription -> prescription.getPatientId();
            case HighRiskPregnancyCarePlanResponseDTO plan -> plan.getPatientId();
            case DuplicateCandidateDTO candidate -> candidate.getPatientId();
            case FrontDeskPatientSnapshotDTO snapshot -> snapshot.getPatientId();
            case GuarantorResponseDTO guarantor -> guarantor.getPatientId();
            case ProgramEnrollmentResponseDTO enrollment -> enrollment.getPatientId();
            case PatientAddressHistoryDTO previousAddress -> previousAddress.getPatientId();
            case PatientStoryboardDTO.PatientHeaderDTO header -> header.getId();
            default -> null;
        };
    }

    @SuppressWarnings("java:S1541")
    private static void shapeOne(Object dto, UUID actingHospitalId) {
        switch (dto) {
            case PatientResponseDTO patient -> shapePatient(patient, actingHospitalId);
            case PatientRecordDTO record -> {
                record.setPhoneNumberPrimary(maskPhone(record.getPhoneNumberPrimary()));
                record.setPhoneNumberSecondary(maskPhone(record.getPhoneNumberSecondary()));
                record.setEmail(maskEmail(record.getEmail()));
                record.setEmergencyContactName(null);
                record.setEmergencyContactPhone(null);
                record.setEmergencyContactRelationship(null);
                record.setAddress(null);
                record.setZipCode(null);
                record.setHospitalMRNs(null);
                record.setHospitalMrnMap(null);
            }
            case PatientLookupDTO lookup -> {
                lookup.setPhoneNumberPrimary(maskPhone(lookup.getPhoneNumberPrimary()));
                lookup.setEmail(maskEmail(lookup.getEmail()));
            }
            case PatientHospitalRegistrationResponseDTO registration -> {
                registration.setPatientUsername(null);
                registration.setPatientEmail(maskEmail(registration.getPatientEmail()));
                registration.setPatientPhone(maskPhone(registration.getPatientPhone()));
                if (!java.util.Objects.equals(actingHospitalId, registration.getHospitalId())) {
                    registration.setMri(null);
                    registration.setRegistrationDate(null);
                }
            }
            case AppointmentResponseDTO appointment -> {
                appointment.setPatientEmail(maskEmail(appointment.getPatientEmail()));
                appointment.setPatientPhone(maskPhone(appointment.getPatientPhone()));
            }
            case AppointmentSummaryDTO appointment -> {
                appointment.setPatientEmail(maskEmail(appointment.getPatientEmail()));
                appointment.setPatientPhone(maskPhone(appointment.getPatientPhone()));
            }
            case BillingInvoiceResponseDTO invoice -> {
                invoice.setPatientEmail(maskEmail(invoice.getPatientEmail()));
                invoice.setPatientPhone(maskPhone(invoice.getPatientPhone()));
            }
            case EncounterResponseDTO encounter -> {
                encounter.setPatientEmail(maskEmail(encounter.getPatientEmail()));
                encounter.setPatientPhoneNumber(maskPhone(encounter.getPatientPhoneNumber()));
            }
            case EncounterTreatmentResponseDTO treatment ->
                treatment.setPatientPhoneNumber(maskPhone(treatment.getPatientPhoneNumber()));
            case LabOrderResponseDTO order -> {
                order.setPatientEmail(maskEmail(order.getPatientEmail()));
                if (!String.valueOf(actingHospitalId).equals(order.getHospitalId())) {
                    order.setPatientMrn(null);
                }
            }
            case LabResultResponseDTO result -> {
                result.setPatientEmail(maskEmail(result.getPatientEmail()));
                if (!String.valueOf(actingHospitalId).equals(result.getHospitalId())) {
                    result.setPatientMrn(null);
                }
            }
            case PrescriptionResponseDTO prescription -> {
                prescription.setPatientEmail(maskEmail(prescription.getPatientEmail()));
                prescription.setPatientPhone(maskPhone(prescription.getPatientPhone()));
            }
            case HighRiskPregnancyCarePlanResponseDTO plan -> {
                plan.setPatientPrimaryPhone(maskPhone(plan.getPatientPrimaryPhone()));
                plan.setPatientEmail(maskEmail(plan.getPatientEmail()));
                if (!java.util.Objects.equals(actingHospitalId, plan.getHospitalId())) {
                    plan.setPatientMrn(null);
                }
            }
            case DuplicateCandidateDTO candidate -> {
                candidate.setPhone(maskPhone(candidate.getPhone()));
                candidate.setEmail(maskEmail(candidate.getEmail()));
            }
            case FrontDeskPatientSnapshotDTO snapshot -> {
                snapshot.setPhone(maskPhone(snapshot.getPhone()));
                snapshot.setEmail(maskEmail(snapshot.getEmail()));
                snapshot.setAddress(null);
            }
            case GuarantorResponseDTO guarantor -> {
                // Who pays, as this hospital's desk recorded it, is this hospital's own.
                if (!java.util.Objects.equals(actingHospitalId, guarantor.getHospitalId())) {
                    guarantor.setPhone(maskPhone(guarantor.getPhone()));
                    guarantor.setEmail(maskEmail(guarantor.getEmail()));
                    guarantor.setAddress(null);
                }
            }
            case ProgramEnrollmentResponseDTO enrollment ->
                enrollment.setPhoneNumber(maskPhone(enrollment.getPhoneNumber()));
            // A previous street address is where the patient lived: left out, as the current one is.
            case PatientAddressHistoryDTO previousAddress -> previousAddress.setAddress(null);
            // The banner's number, when it is another hospital's (the primary registration it fell back to).
            case PatientStoryboardDTO.PatientHeaderDTO header -> {
                if (!java.util.Objects.equals(actingHospitalId, header.getMrnHospitalId())) {
                    header.setMrn(null);
                }
            }
            default -> { /* not a shaped type: the guard keeps SHAPED and this switch equal */ }
        }
    }

    private static void shapePatient(PatientResponseDTO patient, UUID actingHospitalId) {
        // The home organisation's fields: the server refuses this caller's change to them (ForeignPatientWrite).
        patient.setDemographicsEditable(false);
        // QA R109-03: what is left out below is withheld, which the screens say, never « none recorded ».
        patient.setContactsWithheld(true);
        patient.setPhoneNumberPrimary(maskPhone(patient.getPhoneNumberPrimary()));
        patient.setPhoneNumberSecondary(maskPhone(patient.getPhoneNumberSecondary()));
        patient.setEmail(maskEmail(patient.getEmail()));
        patient.setPatientEmail(Objects.toString(maskEmail(patient.getPatientEmail()), ""));
        patient.setPatientPhoneNumber(Objects.toString(maskPhone(patient.getPatientPhoneNumber()), ""));
        patient.setUsername(null);
        patient.setEmergencyContactName(null);
        patient.setEmergencyContactPhone(null);
        patient.setEmergencyContactRelationship(null);
        patient.setAddress(null);
        patient.setAddressLine1(null);
        patient.setAddressLine2(null);
        patient.setZipCode(null);
        patient.setPostalCode(null);
        // The record's creation is the first registration, at the other organisation.
        patient.setCreatedAt(null);
        patient.setUpdatedAt(null);
        // The registration the answer was built on, when it is not this hospital's: its number and date.
        if (!java.util.Objects.equals(actingHospitalId, patient.getPrimaryHospitalId())) {
            patient.setMrn(null);
            patient.setRegistrationDate(null);
            patient.setPrimaryHospitalId(NIL);
            patient.setPrimaryHospitalName("");
            patient.setPrimaryHospitalAddress("");
            patient.setPrimaryHospitalCode("");
            if (!java.util.Objects.equals(actingHospitalId, patient.getHospitalId())) {
                patient.setHospitalId(NIL);
                patient.setHospitalName("");
                // Review of #1720: an answer not built on this hospital's registration names the record's own
                // organisation, its home: left out, as the write accepts only its omission then.
                patient.setOrganizationId(NIL);
            }
        }
    }

    /** Masked as in the registration match: the last two digits only. */
    static String maskPhone(String phone) {
        return PatientServiceImpl.maskPhone(phone);
    }

    /** Masked as in the registration match: the first character and the domain. */
    static String maskEmail(String email) {
        return PatientServiceImpl.maskEmail(email);
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    private static void addIfPresent(Set<UUID> out, UUID id) {
        if (id != null) {
            out.add(id);
        }
    }

    private static boolean isOwnRecord(ServerHttpRequest request) {
        String path = request.getURI().getPath();
        return path != null && OWN_RECORD_PREFIXES.stream().anyMatch(path::startsWith);
    }

    /** Holds the patient role and nothing else: the caller reads their own record, never another's. */
    private static boolean isPatientOnly() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            // Nobody signed in is nobody's own record: shaped like any caller that cannot be told.
            return false;
        }
        List<String> roles = authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .filter(authority -> authority != null && authority.startsWith(ROLE_PREFIX))
            .toList();
        return roles.contains(ROLE_PATIENT) && roles.size() == 1;
    }
}
