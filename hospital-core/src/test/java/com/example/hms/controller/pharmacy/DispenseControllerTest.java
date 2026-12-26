package com.example.hms.controller.pharmacy;

import com.example.hms.enums.QueueClaimFilter;
import com.example.hms.exception.GlobalExceptionHandler;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseSettingsDTO;
import com.example.hms.service.pharmacy.DispensePatientStripService;
import com.example.hms.service.pharmacy.DispenseService;
import com.example.hms.service.pharmacy.PrescriptionQueueClaimService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * G15 AC-14 / AC-17: the ready-for-collection endpoints carry exactly the
 * gate of {@code POST /pharmacy/dispense}, and the settings read exactly the
 * gate of the work queue. Asserted by reflection: a {@code @WebMvcTest}
 * slice adds nothing here (see the webmvctest-slice-scanning lesson).
 */
class DispenseControllerTest {

    private static String gateOf(String methodName, Class<?>... paramTypes) throws Exception {
        Method method = DispenseController.class.getDeclaredMethod(methodName, paramTypes);
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
        assertThat(annotation).as("@PreAuthorize on %s", methodName).isNotNull();
        return annotation.value();
    }

    @Test
    @DisplayName("POST /ready has the gate of POST /pharmacy/dispense")
    void readyHasTheDispenseGate() throws Exception {
        assertThat(gateOf("markReady", DispenseRequestDTO.class))
                .isEqualTo(gateOf("dispense", DispenseRequestDTO.class));
    }

    @Test
    @DisplayName("hand-over and cancel-ready have the gate of POST /pharmacy/dispense")
    void handOverAndCancelReadyHaveTheDispenseGate() throws Exception {
        String dispenseGate = gateOf("dispense", DispenseRequestDTO.class);
        assertThat(gateOf("handOver", java.util.UUID.class,
                com.example.hms.payload.dto.pharmacy.HandOverRequestDTO.class)).isEqualTo(dispenseGate);
        assertThat(gateOf("cancelReady", java.util.UUID.class,
                com.example.hms.payload.dto.pharmacy.CancelReadyRequestDTO.class)).isEqualTo(dispenseGate);
    }

    @Test
    @DisplayName("QA D416: the checkout cashier can load the pharmacy list and its dispenses")
    void cashierReachesTheCheckoutPicker() throws Exception {
        assertThat(gateOf("listByPharmacy", UUID.class, Pageable.class)).contains("'BILLING_SPECIALIST'");
        Method list = com.example.hms.controller.PharmacyRegistryController.class.getDeclaredMethod(
                "list", UUID.class, boolean.class, Pageable.class,
                org.springframework.security.core.Authentication.class);
        assertThat(list.getAnnotation(PreAuthorize.class).value()).contains("'ROLE_BILLING_SPECIALIST'");
    }

    @Test
    @DisplayName("R116-RT1-M1: the patient strip is read for the order and the patient of the path")
    void patientStripDelegates() {
        UUID prescriptionId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        DispensePatientStripService strips = mock(DispensePatientStripService.class);
        com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO strip =
                new com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO(
                        patientId, null, 34, "FEMALE", 61.0, null, null, java.util.List.of(), false);
        when(strips.stripFor(prescriptionId, patientId)).thenReturn(strip);
        DispenseController controller = new DispenseController(
                mock(DispenseService.class), mock(PrescriptionQueueClaimService.class), strips);

        assertThat(controller.getPatientStrip(prescriptionId, patientId).getBody().getData()).isSameAs(strip);
    }

    @Test
    @DisplayName("GET /settings has the gate of the work queue")
    void settingsHaveTheWorkQueueGate() throws Exception {
        assertThat(gateOf("getSettings")).isEqualTo(gateOf("getWorkQueue", Pageable.class, QueueClaimFilter.class));
    }

    @Test
    @DisplayName("G13 AC-14: claim, take-over and release admit the dispensing roles, never an administrator alone (R1754-03)")
    void claimEndpointsHaveTheWorkQueueGate() throws Exception {
        String queueGate = gateOf("getWorkQueue", Pageable.class, QueueClaimFilter.class);
        assertThat(queueGate).isEqualTo("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')");
        String claimGate = "T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, "
            + "'PHARMACIST','PHARMACY_VERIFIER')";
        assertThat(gateOf("claimQueueRow", UUID.class)).isEqualTo(claimGate);
        assertThat(gateOf("takeOverQueueRow", UUID.class)).isEqualTo(claimGate);
        assertThat(gateOf("releaseQueueRow", UUID.class)).isEqualTo(claimGate);
    }

    @Test
    @DisplayName("G13 AC-16: GET /settings reports the claim flag and the TTL in minutes")
    void settingsReportTheClaimFlagAndTtl() {
        DispenseService service = mock(DispenseService.class);
        PrescriptionQueueClaimService claims = mock(PrescriptionQueueClaimService.class);
        when(claims.isEnabled()).thenReturn(true);
        when(claims.ttl()).thenReturn(Duration.ofMinutes(15));

        DispenseSettingsDTO settings = new DispenseController(service, claims, mock(DispensePatientStripService.class)).getSettings().getBody().getData();

        assertThat(settings.isQueueClaimEnabled()).isTrue();
        assertThat(settings.getQueueClaimTtlMinutes()).isEqualTo(15);
    }

    @Test
    @DisplayName("G13 AC-13: claim= binds to the filter, defaults to ALL, and an unknown value is a 400")
    void claimFilterBinding() throws Exception {
        DispenseService service = mock(DispenseService.class);
        PrescriptionQueueClaimService claims = mock(PrescriptionQueueClaimService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DispenseController(service, claims, mock(DispensePatientStripService.class)))
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(get("/pharmacy/dispense/work-queue").param("claim", "MINE")).andExpect(status().isOk());
        verify(service).getWorkQueue(any(Pageable.class), eq(QueueClaimFilter.MINE));
        mvc.perform(get("/pharmacy/dispense/work-queue")).andExpect(status().isOk());
        verify(service).getWorkQueue(any(Pageable.class), eq(QueueClaimFilter.ALL));

        mvc.perform(get("/pharmacy/dispense/work-queue").param("claim", "BOGUS"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(claims);
    }

    @Test
    @DisplayName("QA D2319: the queue's search takes its term in the body, keeps the claim filter and has the queue's gate")
    void queueSearchPostsItsTerm() throws Exception {
        DispenseService service = mock(DispenseService.class);
        PrescriptionQueueClaimService claims = mock(PrescriptionQueueClaimService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DispenseController(service, claims, mock(DispensePatientStripService.class)))
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/pharmacy/dispense/work-queue/term-search").param("claim", "UNCLAIMED")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"search\":\" Kaboré \"}"))
                .andExpect(status().isOk());
        verify(service).searchWorkQueue(eq("Kaboré"), any(Pageable.class), eq(QueueClaimFilter.UNCLAIMED));

        // A blank term is refused: the list itself is the plain GET, never an unfiltered answer to a search.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/pharmacy/dispense/work-queue/term-search")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"search\":\"   \"}"))
                .andExpect(status().isBadRequest());

        assertThat(gateOf("searchWorkQueue", com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO.class,
                Pageable.class, QueueClaimFilter.class))
                .isEqualTo(gateOf("getWorkQueue", Pageable.class, QueueClaimFilter.class));
        Method search = DispenseController.class.getDeclaredMethod("searchWorkQueue",
                com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO.class, Pageable.class,
                QueueClaimFilter.class);
        assertThat(search.isAnnotationPresent(com.example.hms.security.ReadsOnly.class))
                .as("a search under POST is declared a read").isTrue();
    }

    @Test
    @DisplayName("GET /settings reports the ready-for-collection flag")
    void settingsReportTheFlag() {
        DispenseService service = mock(DispenseService.class);
        when(service.isReadyForCollectionEnabled()).thenReturn(false, true);
        PrescriptionQueueClaimService claims = mock(PrescriptionQueueClaimService.class);
        when(claims.ttl()).thenReturn(Duration.ofMinutes(15));
        DispenseController controller = new DispenseController(service, claims, mock(DispensePatientStripService.class));

        DispenseSettingsDTO off = controller.getSettings().getBody().getData();
        DispenseSettingsDTO on = controller.getSettings().getBody().getData();

        assertThat(off.isReadyForCollectionEnabled()).isFalse();
        assertThat(on.isReadyForCollectionEnabled()).isTrue();
    }
}
