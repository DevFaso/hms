package com.example.hms.service;

import com.example.hms.payload.dto.StaffAvailabilityRequestDTO;
import com.example.hms.payload.dto.StaffAvailabilityResponseDTO;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

public interface StaffAvailabilityService {
    StaffAvailabilityResponseDTO create(StaffAvailabilityRequestDTO dto, Locale locale);
    boolean isStaffAvailable(UUID staffId, LocalDateTime appointmentDateTime);

    /**
     * {@link #isStaffAvailable} as the availability endpoint answers it: for a staff record of the hospital the
     * request acts at (any, for a super-admin in global view). A record of another hospital is answered as an
     * unknown one is.
     */
    boolean isStaffAvailableAtActingHospital(UUID staffId, LocalDateTime appointmentDateTime);

}
