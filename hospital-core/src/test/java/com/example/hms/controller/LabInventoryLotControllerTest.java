package com.example.hms.controller;

import com.example.hms.payload.dto.LabInventoryItemResponseDTO;
import com.example.hms.payload.dto.LabInventoryLotRequestDTO;
import com.example.hms.service.LabInventoryService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D4146 (r81, r82): the lot endpoints of a lab inventory item hand their work to the service, for its writers. */
class LabInventoryLotControllerTest {

    private final LabInventoryService service = mock(LabInventoryService.class);
    private final LabInventoryController controller = new LabInventoryController(service);

    @Test
    void theLotEndpointsAnswerWithTheItemAndItsLots() {
        UUID item = UUID.randomUUID();
        UUID lot = UUID.randomUUID();
        LabInventoryLotRequestDTO body = LabInventoryLotRequestDTO.builder()
            .lotNumber("LOT-02").expirationDate(LocalDate.of(2027, 6, 30)).quantity(10).build();
        LabInventoryItemResponseDTO read = LabInventoryItemResponseDTO.builder().quantity(13).build();
        when(service.addLot(item, body)).thenReturn(read);
        when(service.updateLot(item, lot, body)).thenReturn(read);
        when(service.removeLot(item, lot)).thenReturn(read);

        assertThat(controller.addLot(item, body).getBody()).isSameAs(read);
        assertThat(controller.updateLot(item, lot, body).getBody()).isSameAs(read);
        assertThat(controller.removeLot(item, lot).getBody()).isSameAs(read);
        verify(service).removeLot(item, lot);
    }

    @Test
    void onlyTheInventoryWritersChangeALot() throws Exception {
        for (String method : new String[] {"addLot", "updateLot", "removeLot"}) {
            java.lang.reflect.Method handler = java.util.Arrays.stream(LabInventoryController.class.getMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow();
            String rule = handler.getAnnotation(PreAuthorize.class).value();
            assertThat(rule).as(method).contains("'LAB_DIRECTOR'", "'LAB_MANAGER'", "actsWithOwnRole")
                .doesNotContain("LAB_TECHNICIAN").doesNotContain("DOCTOR").doesNotContain("SUPER_ADMIN");
        }
    }
}
