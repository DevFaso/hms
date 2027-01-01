package com.example.hms.service.notification;

import com.example.hms.enums.ImagingOrderPriority;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.RenderingNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * QA R125-D-01: an urgent or STAT laboratory or imaging order is told to the people who work it, at the hospital
 * that performs it, once, in the application only. Outside a transaction the after-commit callback runs inline
 * and the mocked transaction manager makes each REQUIRES_NEW delivery a plain call.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("An urgent or STAT order is told to the laboratory or the imaging team")
class UrgentOrderNoticesTest {

    @Mock private StaffRepository staffRepository;
    @Mock private NotificationService notificationService;
    @Mock private PlatformTransactionManager transactionManager;

    @InjectMocks
    private UrgentOrderNotices notices;

    private Hospital here;
    private Hospital centralLaboratory;
    private LabOrder labOrder;
    private ImagingOrder imagingOrder;

    @BeforeEach
    void setUp() {
        here = hospital("Clinique du Fleuve");
        centralLaboratory = hospital("Laboratoire central");
        LabTestDefinition crp = new LabTestDefinition();
        crp.setName("CRP");
        labOrder = new LabOrder();
        labOrder.setId(UUID.randomUUID());
        labOrder.setOrderNumber("LAB-000084");
        labOrder.setHospital(here);
        labOrder.setLabTestDefinition(crp);
        labOrder.setPriority("STAT");

        imagingOrder = new ImagingOrder();
        imagingOrder.setId(UUID.randomUUID());
        imagingOrder.setHospital(here);
        imagingOrder.setStudyType("Radiographie du thorax");
        imagingOrder.setPriority(ImagingOrderPriority.URGENT);
        imagingOrder.setStatus(ImagingOrderStatus.ORDERED);
        // The notices ask each role in turn: a role a test does not name has no holder.
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(any(), any())).thenReturn(List.of());
    }

    @Test
    void additionalOrdersUseThePerformingTeamsOnce() {
        var scan = new com.example.hms.model.UltrasoundOrder();
        scan.setId(UUID.randomUUID());
        scan.setHospital(here);
        scan.setPriority("STAT");
        var procedure = new com.example.hms.model.ProcedureOrder();
        procedure.setHospital(here);
        procedure.setId(UUID.randomUUID());
        procedure.setUrgency(com.example.hms.enums.ProcedureUrgency.EMERGENT);
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(here.getId(), "ROLE_MIDWIFE"))
            .thenReturn(List.of("scan"));
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(here.getId(), "ROLE_NURSE"))
            .thenReturn(List.of("procedure"));
        notices.ultrasoundSaved(scan, null);
        notices.ultrasoundSaved(scan, "STAT");
        notices.procedureSaved(procedure);
        verify(notificationService).createNotification(eq("order.ultrasound.priority"), any(), eq("scan"),
            eq("ANNOUNCEMENT"), eq(scan.getId()));
        verify(notificationService).createNotification(eq("order.procedure.emergent"), any(), eq("procedure"),
            eq("ANNOUNCEMENT"), eq(procedure.getId()));
    }

    @Test
    void aStatLabOrderRingsEveryLabRoleHolderOfTheOrderingHospitalOnce() {
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(here.getId(), "ROLE_LAB_TECHNICIAN"))
            .thenReturn(List.of("tech", "both"));
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(here.getId(), "ROLE_LAB_DIRECTOR"))
            .thenReturn(List.of("director", "both"));

        assertThat(notices.labOrderSaved(labOrder, null)).isTrue();

        for (String reader : List.of("tech", "both", "director")) {
            verify(notificationService).createNotification(eq(UrgentOrderNotices.LAB_KEY), any(), eq(reader),
                eq(UrgentOrderNotices.LAB_TYPE), eq(labOrder.getId()));
        }
        // Every laboratory role is asked, at the ordering hospital only.
        for (String role : UrgentOrderNotices.LAB_ROLES) {
            verify(staffRepository).findActiveUsernamesByHospitalAndRole(here.getId(), role);
        }
        verify(staffRepository, never()).findActiveUsernamesByHospitalAndRole(eq(centralLaboratory.getId()), any());
    }

    @Test
    void theTextNamesTheTestTheOrderNumberAndThePriorityInEveryLanguageAndNeverThePatient() {
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setFirstName("Aminata");
        patient.setLastName("Diallo");
        labOrder.setPatient(patient);
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(here.getId()), any())).thenReturn(List.of("tech"));

        notices.labOrderSaved(labOrder, null);

        Object[] args = labArgs(UrgentOrderNotices.LAB_KEY);
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.LAB_KEY, args, Locale.FRENCH))
            .isEqualTo("Demande d’analyse STAT (immédiate) : CRP (LAB-000084). À traiter en priorité.");
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.LAB_KEY, args, Locale.ENGLISH))
            .isEqualTo("STAT (immediate) laboratory order: CRP (LAB-000084). Process it first.");
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.LAB_KEY, args, Locale.forLanguageTag("es")))
            .isEqualTo("Solicitud de laboratorio STAT (inmediata): CRP (LAB-000084). Atiéndala primero.");
        for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            assertThat(RenderingNotificationService.render(UrgentOrderNotices.LAB_KEY, args, locale))
                .doesNotContain("Aminata", "Diallo", "{");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void urgentReflexNoticeNamesBothOrders(boolean external) {
        labOrder.setReflexParentOrderNumber("LAB-000042");
        if (external) {
            labOrder.setPerformingHospital(centralLaboratory);
        }
        UUID destination = external ? centralLaboratory.getId() : here.getId();
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(destination), any()))
            .thenReturn(List.of("tech"));

        assertThat(notices.labOrderSaved(labOrder, null)).isTrue();
        String key = external ? UrgentOrderNotices.LAB_EXTERNAL_REFLEX_KEY : UrgentOrderNotices.LAB_REFLEX_KEY;
        Object[] args = labArgs(key);
        for (Locale locale : List.of(Locale.ENGLISH, Locale.FRENCH, Locale.forLanguageTag("es"))) {
            assertThat(RenderingNotificationService.render(key, args, locale))
                .contains("LAB-000042", "LAB-000084", "CRP");
        }
    }

    @Test
    void anUrgentOrderSentToAnotherLaboratoryIsToldThereAndNamesWhereItCameFrom() {
        labOrder.setPriority("urgent");
        labOrder.setPerformingHospital(centralLaboratory);
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(centralLaboratory.getId()), any()))
            .thenReturn(List.of("central.tech"));

        assertThat(notices.labOrderSaved(labOrder, null)).isTrue();

        Object[] args = labArgs(UrgentOrderNotices.LAB_EXTERNAL_KEY);
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.LAB_EXTERNAL_KEY, args, Locale.FRENCH))
            .isEqualTo("Demande d’analyse urgente envoyée par Clinique du Fleuve : CRP (LAB-000084). "
                + "À traiter en priorité.");
        // Tenant scope: the ordering hospital's own laboratory is not asked for an order it does not perform.
        verify(staffRepository, never()).findActiveUsernamesByHospitalAndRole(eq(here.getId()), any());
    }

    @Test
    void aRoutineOrderAndAnOrderThatWasAlreadyUrgentTellNobody() {
        labOrder.setPriority("ROUTINE");
        assertThat(notices.labOrderSaved(labOrder, null)).isFalse();
        labOrder.setPriority("STAT");
        // An edit of an order that was as urgent before: the laboratory was told when it became so.
        assertThat(notices.labOrderSaved(labOrder, "STAT")).isFalse();
        assertThat(notices.labOrderSaved(null, null)).isFalse();

        verifyNoInteractions(staffRepository, notificationService);
    }

    @Test
    void anOrderRaisedToUrgentByAnEditIsTold() {
        labOrder.setPriority("URGENT");
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(here.getId()), any())).thenReturn(List.of("tech"));

        assertThat(notices.labOrderSaved(labOrder, "ROUTINE")).isTrue();

        verify(notificationService).createNotification(eq(UrgentOrderNotices.LAB_KEY), any(), eq("tech"),
            eq(UrgentOrderNotices.LAB_TYPE), eq(labOrder.getId()));
    }

    @Test
    void aLaboratoryWithNobodyInTheRoleAndAFailedBellNeverFailTheOrder() {
        // Nobody holds a laboratory role here any more (ended, or moved to another hospital): nobody is told.
        assertThat(notices.labOrderSaved(labOrder, null)).isTrue();
        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any());

        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(here.getId()), any()))
            .thenReturn(List.of("first", "second"));
        lenient().doThrow(new IllegalStateException("bell down")).when(notificationService)
            .createNotification(anyString(), any(), eq("first"), anyString(), any());
        notices.labOrderSaved(labOrder, null);
        // One reader's failure costs no other reader's notice.
        verify(notificationService).createNotification(anyString(), any(), eq("second"), anyString(), any());

        lenient().doThrow(new IllegalStateException("database down")).when(staffRepository)
            .findActiveUsernamesByHospitalAndRole(any(), any());
        assertThat(notices.labOrderSaved(labOrder, null)).isTrue();
    }

    @Test
    void anUrgentImagingOrderRingsTheTechniciansAndRadiologistsOfItsHospital() {
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(here.getId(), "ROLE_IMAGING_TECHNICIAN"))
            .thenReturn(List.of("manip"));
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(here.getId(), "ROLE_RADIOLOGIST"))
            .thenReturn(List.of("radio"));

        notices.imagingOrderSaved(imagingOrder, false, UrgentOrderNotices.ImagingBefore.NEW);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(notificationService).createNotification(eq(UrgentOrderNotices.IMAGING_KEY), args.capture(), eq("manip"),
            eq(UrgentOrderNotices.IMAGING_TYPE), eq(imagingOrder.getId()));
        verify(notificationService).createNotification(eq(UrgentOrderNotices.IMAGING_KEY), any(), eq("radio"),
            eq(UrgentOrderNotices.IMAGING_TYPE), eq(imagingOrder.getId()));
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.IMAGING_KEY, args.getValue(), Locale.FRENCH))
            .isEqualTo("Demande d’imagerie urgente : Radiographie du thorax. À prendre en priorité.");
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.IMAGING_KEY, args.getValue(), Locale.ENGLISH))
            .isEqualTo("Urgent imaging order: Radiographie du thorax. Take it first.");
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.IMAGING_KEY, args.getValue(),
            Locale.forLanguageTag("es"))).isEqualTo("Solicitud de imagen urgente: Radiographie du thorax. Atiéndala primero.");
    }

    @Test
    void aRequestThatWaitsForAPhysicianIsToldOnlyOnceItIsAuthorised() {
        imagingOrder.setPriority(ImagingOrderPriority.STAT);
        imagingOrder.setStatus(ImagingOrderStatus.DRAFT);
        imagingOrder.setPhysicianAuthorisationRequired(true);

        // Placed by a nurse: the physicians have their own task; the imaging team has no order yet.
        notices.imagingOrderSaved(imagingOrder, true, UrgentOrderNotices.ImagingBefore.NEW);
        verifyNoInteractions(staffRepository, notificationService);

        UrgentOrderNotices.ImagingBefore waiting = UrgentOrderNotices.ImagingBefore.of(imagingOrder, true);
        imagingOrder.setProviderSignedAt(LocalDateTime.now());
        imagingOrder.setStatus(ImagingOrderStatus.ORDERED);
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(here.getId()), any())).thenReturn(List.of("manip"));

        notices.imagingOrderSaved(imagingOrder, false, waiting);

        verify(notificationService).createNotification(eq(UrgentOrderNotices.IMAGING_KEY), any(), eq("manip"),
            eq(UrgentOrderNotices.IMAGING_TYPE), eq(imagingOrder.getId()));
    }

    @Test
    void anImagingOrderIsToldOnceHoweverManyWritesFollow() {
        UrgentOrderNotices.ImagingBefore ordered = UrgentOrderNotices.ImagingBefore.of(imagingOrder, false);

        // Scheduled, then started, then cancelled: it was urgent work before each of these writes, or is none now.
        imagingOrder.setStatus(ImagingOrderStatus.SCHEDULED);
        notices.imagingOrderSaved(imagingOrder, false, ordered);
        UrgentOrderNotices.ImagingBefore scheduled = UrgentOrderNotices.ImagingBefore.of(imagingOrder, false);
        imagingOrder.setStatus(ImagingOrderStatus.IN_PROGRESS);
        notices.imagingOrderSaved(imagingOrder, false, scheduled);
        imagingOrder.setStatus(ImagingOrderStatus.CANCELLED);
        notices.imagingOrderSaved(imagingOrder, false, scheduled);
        // A routine order, and a draft the doctor has not placed yet.
        imagingOrder.setStatus(ImagingOrderStatus.ORDERED);
        imagingOrder.setPriority(ImagingOrderPriority.ROUTINE);
        notices.imagingOrderSaved(imagingOrder, false, UrgentOrderNotices.ImagingBefore.NEW);
        imagingOrder.setPriority(ImagingOrderPriority.STAT);
        imagingOrder.setStatus(ImagingOrderStatus.DRAFT);
        notices.imagingOrderSaved(imagingOrder, false, UrgentOrderNotices.ImagingBefore.NEW);

        verifyNoInteractions(staffRepository, notificationService);
    }

    @Test
    void anUrgentOrderRaisedToStatIsToldAgainAndNothingElseRepeats() {
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(here.getId()), any())).thenReturn(List.of("tech"));

        // The same priority again, or lowered: nothing new for the laboratory.
        labOrder.setPriority("STAT");
        assertThat(notices.labOrderSaved(labOrder, "STAT")).isFalse();
        labOrder.setPriority("URGENT");
        assertThat(notices.labOrderSaved(labOrder, "URGENT")).isFalse();
        assertThat(notices.labOrderSaved(labOrder, "STAT")).isFalse();
        verifyNoInteractions(notificationService);

        // Raised from URGENT to STAT: the laboratory is told it is now immediate.
        labOrder.setPriority("STAT");
        assertThat(notices.labOrderSaved(labOrder, "URGENT")).isTrue();
        verify(notificationService).createNotification(eq(UrgentOrderNotices.LAB_KEY), any(), eq("tech"),
            eq(UrgentOrderNotices.LAB_TYPE), eq(labOrder.getId()));

        // Imaging, the same: URGENT to STAT is told once; STAT kept, or lowered to URGENT, is not.
        imagingOrder.setPriority(ImagingOrderPriority.URGENT);
        UrgentOrderNotices.ImagingBefore urgent = UrgentOrderNotices.ImagingBefore.of(imagingOrder, false);
        imagingOrder.setPriority(ImagingOrderPriority.STAT);
        UrgentOrderNotices.ImagingBefore stat = UrgentOrderNotices.ImagingBefore.of(imagingOrder, false);
        notices.imagingOrderSaved(imagingOrder, false, urgent);
        notices.imagingOrderSaved(imagingOrder, false, stat);
        imagingOrder.setPriority(ImagingOrderPriority.URGENT);
        notices.imagingOrderSaved(imagingOrder, false, stat);
        verify(notificationService).createNotification(eq(UrgentOrderNotices.IMAGING_KEY), any(), eq("tech"),
            eq(UrgentOrderNotices.IMAGING_TYPE), eq(imagingOrder.getId()));
    }

    @Test
    void aRoutineImagingOrderRaisedToStatIsTold() {
        imagingOrder.setPriority(ImagingOrderPriority.ROUTINE);
        UrgentOrderNotices.ImagingBefore routine = UrgentOrderNotices.ImagingBefore.of(imagingOrder, false);
        imagingOrder.setPriority(ImagingOrderPriority.STAT);
        lenient().when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(here.getId()), any())).thenReturn(List.of("manip"));

        notices.imagingOrderSaved(imagingOrder, false, routine);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(notificationService).createNotification(eq(UrgentOrderNotices.IMAGING_KEY), args.capture(), eq("manip"),
            eq(UrgentOrderNotices.IMAGING_TYPE), eq(imagingOrder.getId()));
        assertThat(RenderingNotificationService.render(UrgentOrderNotices.IMAGING_KEY, args.getValue(), Locale.FRENCH))
            .startsWith("Demande d’imagerie STAT (immédiate) : ");
    }

    @Test
    void theBellIsTheOnlyChannel() {
        // No SMS and no e-mail service can be reached from the notices: they hold neither.
        assertThat(java.util.Arrays.stream(UrgentOrderNotices.class.getDeclaredFields())
            .filter(field -> !java.lang.reflect.Modifier.isStatic(field.getModifiers()))
            .map(field -> field.getType().getSimpleName()))
            .containsExactlyInAnyOrder("StaffRepository", "NotificationService", "PlatformTransactionManager");
    }

    private Object[] labArgs(String key) {
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(notificationService).createNotification(eq(key), args.capture(), anyString(),
            eq(UrgentOrderNotices.LAB_TYPE), eq(labOrder.getId()));
        return args.getValue();
    }

    private static Hospital hospital(String name) {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName(name);
        return hospital;
    }
}
