package com.example.hms.repository;

import com.example.hms.model.Staff;
import com.example.hms.security.IdentifierEncryptionSwitch;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class StaffLabNameOrderTest {
    @Test
    void encryptedNamesAreSortedBeforePagingIncludingUnpaged() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        try {
            IdentifierEncryptionSwitch.setForTesting(true);
            StaffRepository repo = mock(StaffRepository.class, CALLS_REAL_METHODS);
            UUID hospital = UUID.randomUUID();
            var roles = List.of("LAB_SCIENTIST");
            var stored = new PageImpl<>(List.of(Staff.builder().name("Zola").build(),
                Staff.builder().name("Aline").build()));
            doReturn(stored).when(repo).findLabStaffByHospitalIdInStoredOrder(hospital, roles, Pageable.unpaged());
            assertThat(repo.findLabStaffByHospitalId(hospital, roles, Pageable.unpaged()).getContent())
                .extracting(Staff::getName).containsExactly("Aline", "Zola");
            assertThat(repo.findLabStaffByHospitalId(hospital, roles, PageRequest.of(0, 1)).getContent())
                .extracting(Staff::getName).containsExactly("Aline");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }
}
