package com.example.hms.payload.dto.clinical.labor;

import com.example.hms.validation.PhoneNumber;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * The contact the family gives the desk for a newborn it registers from a recorded delivery: typed here, never taken
 * from the mother's record. The babies of a multiple birth share it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NewbornContactRequestDTO {

    @NotBlank(message = "{newborn.registration.contactName.required}")
    @Size(max = 100, message = "{newborn.registration.contactName.size}")
    private String contactName;

    @NotBlank(message = "{newborn.registration.contactPhone.required}")
    @Size(max = 20, message = "{newborn.registration.contactPhone.size}")
    @PhoneNumber
    private String contactPhone;

    @NotBlank(message = "{newborn.registration.contactRelationship.required}")
    @Size(max = 50, message = "{newborn.registration.contactRelationship.size}")
    private String contactRelationship;
}
