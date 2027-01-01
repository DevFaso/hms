package com.example.hms.service;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.InBasketItem;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.EncounterNoteRepository;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * QA r129 A-01: a visit closed with a prescription nobody signed. The order reaches the in-basket of who can sign
 * it, is never signed or changed here, and its item goes once it is signed or withdrawn.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UnsignedPrescriptionFollowUpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 1, 10, 0);

    @Mock private PrescriptionRepository prescriptions;
    @Mock private InBasketService inBasket;
    @Mock private InBasketItemRepository items;
    @Mock private RoleValidator roleValidator;
    @Mock private PlatformTransactionManager transactions;

    private UnsignedPrescriptionFollowUp followUp;
    private Hospital hospital;
    private Patient patient;
    private Encounter encounter;
    private final List<Prescription> ofTheVisit = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        followUp = new UnsignedPrescriptionFollowUp(prescriptions, inBasket, items, roleValidator, transactions, clock);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        patient = Patient.builder().firstName("Awa").lastName("Fictive").build();
        patient.setId(UUID.randomUUID());
        encounter = new Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        encounter.setEncounterDate(NOW.minusHours(2));
        encounter.setStatus(EncounterStatus.COMPLETED);
        when(prescriptions.findByEncounter_IdAndStatusIn(eq(encounter.getId()),
            eq(UnsignedPrescriptionFollowUp.AWAITING_SIGNATURE), any(Pageable.class)))
            .thenAnswer(call -> new PageImpl<>(ofTheVisit.stream()
                .filter(rx -> rx.getStatus().isProposal()).toList()));
        when(prescriptions.findIdsByEncounterAndStatusIn(encounter.getId(),
            UnsignedPrescriptionFollowUp.AWAITING_SIGNATURE))
            .thenAnswer(call -> ofTheVisit.stream()
                .filter(rx -> rx.getStatus().isProposal()).map(Prescription::getId).toList());
    }

    private Staff staff(String name) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(name);
        user.setActive(true);
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setActive(true);
        return staff;
    }

    private Prescription order(Staff prescriber, PrescriptionStatus status) {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setStaff(prescriber);
        rx.setEncounter(encounter);
        rx.setHospital(hospital);
        rx.setPatient(patient);
        rx.setStatus(status);
        ofTheVisit.add(rx);
        when(prescriptions.findByIdForUpdate(rx.getId())).thenReturn(Optional.of(rx));
        when(prescriptions.findById(rx.getId())).thenReturn(Optional.of(rx));
        return rx;
    }

    @Test
    void aClosedVisitsUnsignedOrdersGoToTheirPrescriberAndNothingElseDoes() {
        Staff doctor = staff("doctor");
        Prescription waiting = order(doctor, PrescriptionStatus.PENDING_SIGNATURE);
        Prescription draft = order(doctor, PrescriptionStatus.DRAFT);
        order(doctor, PrescriptionStatus.SIGNED);
        order(doctor, PrescriptionStatus.CANCELLED);

        followUp.fileForVisit(encounter.getId());

        ArgumentCaptor<CreateInBasketItemRequest> filed = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket, times(2)).createItem(filed.capture());
        assertThat(filed.getAllValues()).extracting(CreateInBasketItemRequest::getReferenceId)
            .containsExactly(waiting.getId(), draft.getId());
        CreateInBasketItemRequest item = filed.getAllValues().getFirst();
        assertThat(item.getRecipientUserId()).isEqualTo(doctor.getUser().getId());
        assertThat(item.getHospitalId()).isEqualTo(hospital.getId());
        assertThat(item.getReferenceType()).isEqualTo(UnsignedPrescriptionFollowUp.REFERENCE_TYPE);
        assertThat(item.getEncounterId()).isEqualTo(encounter.getId());
        assertThat(item.getItemType()).isEqualTo(InBasketItemType.TASK);
        assertThat(item.getTitleKey()).isEqualTo(UnsignedPrescriptionFollowUp.TITLE_KEY);
        var localizer = new com.example.hms.service.i18n.NotificationLocalizer(
            com.example.hms.i18n.TestMessageSources.bundles());
        assertThat(localizer.render(item.getTitleKey(),
            com.example.hms.service.i18n.NotificationLocalizer.storable(item.getTitleArgs()), java.util.Locale.FRENCH))
            .isEqualTo("Prescription à signer : Awa Fictive");
        assertThat(localizer.render(item.getBodyKey(),
            com.example.hms.service.i18n.NotificationLocalizer.storable(item.getBodyArgs()), java.util.Locale.FRENCH))
            .contains("Awa Fictive du 1er janv. 2027").contains("n’est pas signée");
        // Warn, never act: the follow-up writes no order.
        assertThat(waiting.getStatus()).isEqualTo(PrescriptionStatus.PENDING_SIGNATURE);
        assertThat(draft.getStatus()).isEqualTo(PrescriptionStatus.DRAFT);
        verify(prescriptions, never()).save(any());
    }

    @Test
    void anOrderSignedWhileTheCloseCommittedFilesNothing() {
        Prescription rx = order(staff("doctor"), PrescriptionStatus.PENDING_SIGNATURE);
        Prescription signedMeanwhile = new Prescription();
        signedMeanwhile.setId(rx.getId());
        signedMeanwhile.setStatus(PrescriptionStatus.SIGNED);
        when(prescriptions.findByIdForUpdate(rx.getId())).thenReturn(Optional.of(signedMeanwhile));

        followUp.fileForVisit(encounter.getId());

        verifyNoInteractions(inBasket);
    }

    @Test
    void aNursesDraftGoesToTheVisitsDoctorWhoCanSignIt() {
        Staff nurse = staff("nurse");
        Staff doctor = staff("doctor");
        encounter.setStaff(doctor);
        when(roleValidator.draftsForPhysicianSignature(nurse.getUser().getId(), hospital.getId())).thenReturn(true);
        when(roleValidator.isSigningPhysician(doctor.getUser().getId(), hospital.getId())).thenReturn(true);
        order(nurse, PrescriptionStatus.DRAFT);

        followUp.fileForVisit(encounter.getId());

        ArgumentCaptor<CreateInBasketItemRequest> filed = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket).createItem(filed.capture());
        assertThat(filed.getValue().getRecipientUserId()).isEqualTo(doctor.getUser().getId());
    }

    @Test
    void aNursesDraftWithNoSigningDoctorOnTheVisitIsFiledForNobody() {
        Staff nurse = staff("nurse");
        encounter.setStaff(nurse);
        when(roleValidator.draftsForPhysicianSignature(nurse.getUser().getId(), hospital.getId())).thenReturn(true);
        order(nurse, PrescriptionStatus.DRAFT);

        followUp.fileForVisit(encounter.getId());

        verifyNoInteractions(inBasket);
    }

    @Test
    void aPrescriberWhoLeftTheHospitalIsNotTold() {
        Staff gone = staff("gone");
        gone.setActive(false);
        order(gone, PrescriptionStatus.PENDING_SIGNATURE);

        followUp.fileForVisit(encounter.getId());

        verifyNoInteractions(inBasket);
    }

    /**
     * Review of #1955 (F2): the server lets another physician sign only a nurse's or a midwife's draft. A
     * doctor's own order whose doctor left is signed by nobody, so the visit's physician is not asked and the
     * close screen counts it as such.
     */
    @Test
    void aDoctorsOrderWhoseDoctorLeftIsNotHandedToTheVisitsPhysician() {
        Staff gone = staff("gone");
        gone.setActive(false);
        Staff visitDoctor = staff("visit-doctor");
        encounter.setStaff(visitDoctor);
        when(roleValidator.isSigningPhysician(visitDoctor.getUser().getId(), hospital.getId())).thenReturn(true);
        order(gone, PrescriptionStatus.PENDING_SIGNATURE);

        followUp.fileForVisit(encounter.getId());

        verifyNoInteractions(inBasket);
        assertThat(followUp.waitingOf(encounter.getId(), true))
            .isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(1, 1));
    }

    /** The same rule the other way: a nurse's draft is still the visit physician's to sign once she has left. */
    @Test
    void aDraftWhoseNurseLeftStillGoesToTheVisitsPhysician() {
        Staff nurse = staff("nurse");
        nurse.setActive(false);
        Staff visitDoctor = staff("visit-doctor");
        encounter.setStaff(visitDoctor);
        when(roleValidator.draftsForPhysicianSignature(nurse.getUser().getId(), hospital.getId())).thenReturn(true);
        when(roleValidator.isSigningPhysician(visitDoctor.getUser().getId(), hospital.getId())).thenReturn(true);
        order(nurse, PrescriptionStatus.DRAFT);

        followUp.fileForVisit(encounter.getId());

        ArgumentCaptor<CreateInBasketItemRequest> filed = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket).createItem(filed.capture());
        assertThat(filed.getValue().getRecipientUserId()).isEqualTo(visitDoctor.getUser().getId());
        assertThat(followUp.waitingOf(encounter.getId(), true))
            .isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(1, 0));
    }

    /** Review of #1955 (F1): one order that cannot be filed costs the others nothing. */
    @Test
    void anOrderThatFailsToFileDoesNotDropTheOthers() {
        Staff doctor = staff("doctor");
        Prescription first = order(doctor, PrescriptionStatus.PENDING_SIGNATURE);
        Prescription failing = order(doctor, PrescriptionStatus.PENDING_SIGNATURE);
        Prescription last = order(doctor, PrescriptionStatus.DRAFT);
        when(prescriptions.findByIdForUpdate(failing.getId()))
            .thenThrow(new org.springframework.orm.ObjectOptimisticLockingFailureException(Prescription.class,
                failing.getId()));

        followUp.fileForVisit(encounter.getId());

        ArgumentCaptor<CreateInBasketItemRequest> filed = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket, times(2)).createItem(filed.capture());
        assertThat(filed.getAllValues()).extracting(CreateInBasketItemRequest::getReferenceId)
            .containsExactly(first.getId(), last.getId());
    }

    @Test
    void theCloseScreenCountsOnlyOrdersStillWaiting() {
        Staff doctor = staff("doctor");
        order(doctor, PrescriptionStatus.PENDING_SIGNATURE);
        order(doctor, PrescriptionStatus.SIGNED);

        assertThat(followUp.waitingOf(encounter.getId(), true))
            .isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(1, 0));
        assertThat(followUp.waitingOf(null, true)).isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(0, 0));
    }

    /** Review of #1955: the screen never promises a task nobody will get. */
    @Test
    void anOrderNobodyIsAskedToSignIsCountedAsSuch() {
        // A midwife closing her own visit with her own draft, and a prescriber who left: no task is filed.
        Staff midwife = staff("midwife");
        encounter.setStaff(midwife);
        when(roleValidator.draftsForPhysicianSignature(midwife.getUser().getId(), hospital.getId())).thenReturn(true);
        order(midwife, PrescriptionStatus.DRAFT);
        Staff gone = staff("gone");
        gone.setActive(false);
        order(gone, PrescriptionStatus.PENDING_SIGNATURE);
        Prescription asked = order(staff("doctor"), PrescriptionStatus.PENDING_SIGNATURE);

        assertThat(followUp.waitingOf(encounter.getId(), true))
            .isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(3, 2));

        // Read later: only a task that really exists counts (a visit closed before this rule has none).
        assertThat(followUp.waitingOf(encounter.getId(), false))
            .isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(3, 3));
        when(items.existsByReferenceIdAndReferenceType(asked.getId(), UnsignedPrescriptionFollowUp.REFERENCE_TYPE))
            .thenReturn(true);
        assertThat(followUp.waitingOf(encounter.getId(), false))
            .isEqualTo(new UnsignedPrescriptionFollowUp.Waiting(3, 2));
    }

    @Test
    void aSignedOrWithdrawnOrderLosesItsItemAfterTheOrderIsFlushed() {
        UUID id = UUID.randomUUID();

        followUp.settled(id);

        InOrder order = inOrder(prescriptions, inBasket);
        order.verify(prescriptions).flush();
        order.verify(inBasket).removeAllItemsForReference(id, UnsignedPrescriptionFollowUp.REFERENCE_TYPE);
    }

    @Test
    void after24HoursTheSameItemBecomesAnUrgentReminderAndASettledOrdersItemIsRemoved() {
        Staff doctor = staff("doctor");
        Prescription waiting = order(doctor, PrescriptionStatus.PENDING_SIGNATURE);
        Prescription signed = order(doctor, PrescriptionStatus.SIGNED);
        InBasketItem stillDue = item(waiting.getId());
        InBasketItem stale = item(signed.getId());
        InBasketItem orphan = item(UUID.randomUUID());
        when(items.findByReferenceTypeAndTitleKeyAndCreatedAtBefore(
            eq(UnsignedPrescriptionFollowUp.REFERENCE_TYPE), eq(UnsignedPrescriptionFollowUp.TITLE_KEY), any()))
            .thenReturn(List.of(stillDue, stale, orphan));

        assertThat(followUp.remindOverdue()).isEqualTo(1);

        assertThat(stillDue.getTitleKey()).isEqualTo(UnsignedPrescriptionFollowUp.REMINDER_TITLE_KEY);
        assertThat(stillDue.getPriority()).isEqualTo(InBasketPriority.URGENT);
        assertThat(stillDue.getStatus()).isEqualTo(InBasketItemStatus.UNREAD);
        verify(items).save(org.mockito.ArgumentMatchers.same(stillDue));
        verify(items).delete(org.mockito.ArgumentMatchers.same(stale));
        verify(items).delete(org.mockito.ArgumentMatchers.same(orphan));
        assertThat(waiting.getStatus()).isEqualTo(PrescriptionStatus.PENDING_SIGNATURE);
    }

    /** Review of #1955: a reminder already written is removed once its order no longer waits for a signature. */
    @Test
    void aReminderWhoseOrderWasSignedOrWithdrawnIsRemovedAndALiveOneIsKept() {
        Staff doctor = staff("doctor");
        InBasketItem live = item(order(doctor, PrescriptionStatus.PENDING_SIGNATURE).getId());
        InBasketItem withdrawn = item(order(doctor, PrescriptionStatus.CANCELLED).getId());
        InBasketItem endedWithStay = item(order(doctor, PrescriptionStatus.DISCONTINUED).getId());
        for (InBasketItem reminder : List.of(live, withdrawn, endedWithStay)) {
            reminder.setTitleKey(UnsignedPrescriptionFollowUp.REMINDER_TITLE_KEY);
        }
        when(items.findByReferenceTypeAndTitleKeyAndCreatedAtBefore(
            eq(UnsignedPrescriptionFollowUp.REFERENCE_TYPE), eq(UnsignedPrescriptionFollowUp.TITLE_KEY), any()))
            .thenReturn(List.of());
        when(items.findByReferenceTypeAndTitleKeyAndCreatedAtBefore(
            eq(UnsignedPrescriptionFollowUp.REFERENCE_TYPE), eq(UnsignedPrescriptionFollowUp.REMINDER_TITLE_KEY),
            any())).thenReturn(List.of(live, withdrawn, endedWithStay));

        assertThat(followUp.remindOverdue()).isZero();

        verify(items).delete(org.mockito.ArgumentMatchers.same(withdrawn));
        verify(items).delete(org.mockito.ArgumentMatchers.same(endedWithStay));
        verify(items, never()).delete(org.mockito.ArgumentMatchers.same(live));
        verify(items, never()).save(any());
    }

    private static InBasketItem item(UUID reference) {
        InBasketItem item = new InBasketItem();
        item.setReferenceId(reference);
        item.setReferenceType(UnsignedPrescriptionFollowUp.REFERENCE_TYPE);
        item.setTitleKey(UnsignedPrescriptionFollowUp.TITLE_KEY);
        item.setPatientName("Awa Fictive");
        item.setStatus(InBasketItemStatus.READ);
        item.setPriority(InBasketPriority.NORMAL);
        return item;
    }

    /** Every path that closes a visit calls UnsignedNoteFollowUp.visitClosed: it hands the orders over too. */
    @Test
    void theVisitCloseHookFilesTheOrdersEvenWhenTheNotesFilingFails() {
        EncounterNoteRepository notes = mock(EncounterNoteRepository.class);
        when(notes.findForSignatureFollowUp(encounter.getId())).thenThrow(new IllegalStateException("store down"));
        UnsignedPrescriptionFollowUp orders = mock(UnsignedPrescriptionFollowUp.class);
        UnsignedNoteFollowUp close = new UnsignedNoteFollowUp(notes, inBasket, items, roleValidator,
            mock(PlatformTransactionManager.class), Clock.systemDefaultZone());
        close.setUnsignedPrescriptions(orders);

        close.visitClosed(encounter);

        verify(orders).fileForVisit(encounter.getId());
    }

    @Test
    void anOpenVisitFilesNoOrder() {
        UnsignedPrescriptionFollowUp orders = mock(UnsignedPrescriptionFollowUp.class);
        UnsignedNoteFollowUp close = new UnsignedNoteFollowUp(mock(EncounterNoteRepository.class), inBasket, items,
            roleValidator, mock(PlatformTransactionManager.class), Clock.systemDefaultZone());
        close.setUnsignedPrescriptions(orders);
        encounter.setStatus(EncounterStatus.IN_PROGRESS);

        close.visitClosed(encounter);

        verifyNoInteractions(orders);
    }
}
