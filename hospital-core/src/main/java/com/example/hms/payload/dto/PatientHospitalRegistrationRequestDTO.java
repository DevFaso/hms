package com.example.hms.payload.dto;

import com.example.hms.enums.PatientStayStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.util.UUID;

/**
 * A DTO for patient hospital registration requests.
 * <p>
 * This class is used to transfer data between the client and server
 * for patient registration at a hospital. It includes fields for
 * the patient's username, the hospital's name, and the active status.
 * The MRI field has been removed as it is generated server-side.
 * </p>
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PatientHospitalRegistrationRequestDTO {

    // Preferred human-friendly identifiers
    private String patientUsername;
    private String hospitalName;

    // Backward compatibility (appointments or legacy callers)
    private UUID patientId;
    private UUID hospitalId;

    @Builder.Default
    private boolean active = true; // Used for update/patch; ignored during initial registration.

    /** QA D1430: why the registration is deactivated; required on that change. */
    @jakarta.validation.constraints.Size(max = 500)
    private String deactivationReason;

    /*
     * Linking a patient whose record belongs to another organisation: the identity of the person at the desk,
     * as the desk reads it from them. All of it must match the record (the first and last name, the date of
     * birth, and at least one of the phone, the national unique id or a record number the patient holds), and the
     * desk attests that the patient is present. Ignored for a patient of the hospital's own organisation.
     */
    @jakarta.validation.constraints.Size(max = 100)
    private String firstName;
    @jakarta.validation.constraints.Size(max = 100)
    private String lastName;
    private java.time.LocalDate dateOfBirth;
    @jakarta.validation.constraints.Size(max = 40)
    @com.example.hms.validation.PhoneNumber
    private String phone;
    @jakarta.validation.constraints.Size(max = 40)
    private String nationalUniqueId;
    /** A record number another hospital gave the patient (their card), matched against their registrations. */
    @jakarta.validation.constraints.Size(max = 60)
    private String recordNumber;
    /** The desk attests that the patient is present and asked to be registered here. */
    private Boolean patientPresentAttested;

    private String currentRoom;
    private String currentBed;
    private String attendingPhysicianName;
    private PatientStayStatus stayStatus;
    private String readyForDischargeNote;
}


