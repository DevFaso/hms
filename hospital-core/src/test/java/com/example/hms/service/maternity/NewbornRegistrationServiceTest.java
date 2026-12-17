package com.example.hms.service.maternity;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.DeliveryMode;
import com.example.hms.enums.InfantSex;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.User;
import com.example.hms.model.labor.DeliveryNewborn;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.payload.dto.AdminSignupRequest;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.clinical.labor.DeliveryNewbornDTO;
import com.example.hms.payload.dto.clinical.labor.RegisteredNewbornDTO;
import com.example.hms.repository.DeliveryNewbornRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.PatientAccountRegistrationService;
import com.example.hms.service.support.UserAccountAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D1592: a recorded live birth registers each baby as its own patient, once. */
class NewbornRegistrationServiceTest {

    private final DeliveryNewbornRepository links = mock(DeliveryNewbornRepository.class);
    private final PatientAccountRegistrationService registration = mock(PatientAccountRegistrationService.class);
    private final PatientRepository patients = mock(PatientRepository.class);
    private final PatientHospitalRegistrationRepository registrations = mock(PatientHospitalRegistrationRepository.class);
    private final PatientProxyRepository proxies = mock(PatientProxyRepository.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final com.example.hms.repository.DeliveryRecordRepository deliveries =
        mock(com.example.hms.repository.DeliveryRecordRepository.class);
    private final com.example.hms.service.InBasketService inBasket = mock(com.example.hms.service.InBasketService.class);
    private final com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments =
        mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class);
    private final NewbornRegistrationService service = new NewbornRegistrationService(links, deliveries, registration,
        patients, registrations, proxies, TestMessageSources.bundles(), audit, inBasket, assignments);
    /** The mother's organisation is the delivering hospital's unless a test says otherwise. */
    private final com.example.hms.service.support.PatientOrganisationBoundary sameOrganisation =
        mock(com.example.hms.service.support.PatientOrganisationBoundary.class);

    private final List<DeliveryNewborn> saved = new ArrayList<>();
    private Hospital hospital;
    private Patient mother;
    private User motherAccount;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(sameOrganisation.sameOrganisation(any(), any())).thenReturn(true);
        service.setOrganisationBoundary(sameOrganisation);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("CHU A");
        motherAccount = new User();
        motherAccount.setId(UUID.randomUUID());
        mother = new Patient();
        mother.setId(UUID.randomUUID());
        mother.setFirstName("Awa");
        mother.setLastName("Traore");
        mother.setPhoneNumberPrimary("+22670000000");
        mother.setCity("Ouagadougou");
        mother.setUser(motherAccount);
        when(links.findByDeliveryRecord_IdOrderByBirthOrderAsc(any())).thenAnswer(inv -> List.copyOf(saved));
        when(links.save(any(DeliveryNewborn.class))).thenAnswer(inv -> {
            DeliveryNewborn row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(UUID.randomUUID());
                saved.add(row);
            }
            return row;
        });
        when(registration.registerNewborn(any(), any(), any(), any())).thenAnswer(inv -> {
            PatientRequestDTO request = inv.getArgument(1);
            PatientResponseDTO created = new PatientResponseDTO();
            created.setId(UUID.randomUUID());
            Patient baby = new Patient();
            baby.setId(created.getId());
            baby.setFirstName(request.getFirstName());
            baby.setLastName(request.getLastName());
            when(patients.getReferenceById(created.getId())).thenReturn(baby);
            return created;
        });
        when(proxies.findByGrantorPatient_IdAndProxyUser_IdAndStatus(any(), any(), any())).thenReturn(Optional.empty());
    }

    private DeliveryRecord delivery(boolean liveBirth, int infants, InfantSex sex) {
        DeliveryRecord record = DeliveryRecord.builder()
            .patient(mother)
            .hospital(hospital)
            .birthDateTime(LocalDateTime.of(2026, 11, 12, 3, 40))
            .deliveryMode(DeliveryMode.SPONTANEOUS_VAGINAL)
            .liveBirth(liveBirth)
            .numberOfInfants(infants)
            .infantSex(sex)
            .newbornRegistrationPending(liveBirth)
            .build();
        record.setId(UUID.randomUUID());
        return record;
    }

    @Test
    @DisplayName("a mother whose record another organisation holds: her baby is left to reception, with none of her contacts copied")
    void aMotherOfAnotherOrganisationLeavesTheBabyToReception() {
        var boundary = mock(com.example.hms.service.support.PatientOrganisationBoundary.class);
        service.setOrganisationBoundary(boundary);
        when(boundary.sameOrganisation(mother, hospital)).thenReturn(false);

        DeliveryRecord delivery = delivery(true, 1, InfantSex.FEMALE);
        assertThatThrownBy(() -> service.registerLiveBorn(delivery, UUID.randomUUID()))
            .isInstanceOf(NewbornRegistrationService.MotherOfAnotherOrganisationException.class);
        verify(registration, never()).registerNewborn(any(), any(), any(), any());

        when(boundary.sameOrganisation(mother, hospital)).thenReturn(true);
        assertThat(service.registerLiveBorn(delivery(true, 1, InfantSex.FEMALE), UUID.randomUUID())).hasSize(1);
    }

    private static com.example.hms.payload.dto.clinical.labor.NewbornContactRequestDTO typedContact() {
        return com.example.hms.payload.dto.clinical.labor.NewbornContactRequestDTO.builder()
            .contactName(" Issa Contact ").contactPhone("+22676111111").contactRelationship("Père").build();
    }

    /** A delivery here of a mother of another organisation, its row found by the lock at this hospital only. */
    private DeliveryRecord foreignMothersDelivery(int infants) {
        when(sameOrganisation.sameOrganisation(any(), any())).thenReturn(false);
        mother.setAddress("Secteur 12");
        mother.setAddressLine1("Secteur 12");
        mother.setZipCode("01 BP 1");
        mother.setCountry("BF");
        mother.setPhoneNumberSecondary("+22670000002");
        mother.setEmail("mother@example.test");
        mother.setEmergencyContactName("Mother Contact");
        mother.setEmergencyContactPhone("+22670000003");
        DeliveryRecord delivery = delivery(true, infants, InfantSex.FEMALE);
        when(deliveries.lockByIdAtHospital(delivery.getId(), hospital.getId())).thenReturn(Optional.of(delivery));
        return delivery;
    }

    @Test
    @DisplayName("the desk registers the baby of a mother of another organisation with the contact typed, and nothing of hers")
    void theDeskRegistersTheBabyWithTheContactTyped() {
        DeliveryRecord delivery = foreignMothersDelivery(1);
        UUID desk = UUID.randomUUID();

        List<RegisteredNewbornDTO> babies =
            service.registerAtTheDesk(delivery.getId(), hospital.getId(), typedContact(), desk);

        ArgumentCaptor<PatientRequestDTO> record = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(registration).registerNewborn(any(), record.capture(), eq(hospital.getId()), any());
        PatientRequestDTO expected = new PatientRequestDTO();
        expected.setFirstName("Bébé");
        expected.setLastName("Traore");
        expected.setDateOfBirth(LocalDate.of(2026, 11, 12));
        expected.setGender("FEMALE");
        expected.setPhoneNumberPrimary("+22676111111");
        expected.setEmergencyContactName("Issa Contact");
        expected.setEmergencyContactPhone("+22676111111");
        expected.setEmergencyContactRelationship("Père");
        assertThat(record.getValue()).as("every field the desk did not type and the birth does not give is empty")
            .usingRecursiveComparison().isEqualTo(expected);
        assertThat(babies).hasSize(1);
        assertThat(saved).singleElement().satisfies(link -> {
            assertThat(link.getDeliveryRecord()).isSameAs(delivery);
            assertThat(link.getMotherPatient()).isSameAs(mother);
            assertThat(link.getHospital()).isSameAs(hospital);
        });
        assertThat(delivery.isNewbornRegistrationPending()).isFalse();
        verify(inBasket).removeAllItemsForReference(delivery.getId(), NewbornRegistrationService.PENDING_REFERENCE_TYPE);
    }

    @Test
    @DisplayName("twins at the desk: one step registers both; sent again, it registers no one and answers with them")
    void theDeskStepIsIdempotent() {
        DeliveryRecord delivery = foreignMothersDelivery(2);

        List<RegisteredNewbornDTO> first =
            service.registerAtTheDesk(delivery.getId(), hospital.getId(), typedContact(), null);
        List<RegisteredNewbornDTO> again =
            service.registerAtTheDesk(delivery.getId(), hospital.getId(), typedContact(), null);

        assertThat(first).extracting(RegisteredNewbornDTO::birthOrder).containsExactly(1, 2);
        assertThat(again).isEqualTo(first);
        verify(registration, times(2)).registerNewborn(any(), any(), any(), any());
    }

    @Test
    @DisplayName("twins, the second corrected to stillborn: the desk answers the live baby; the other keeps its record "
        + "and its link, flagged for review")
    void theDeskAnswersTheLiveBabiesOnly() {
        DeliveryRecord twins = foreignMothersDelivery(2);
        service.registerAtTheDesk(twins.getId(), hospital.getId(), typedContact(), null);
        twins.putBabyOutcome(1, com.example.hms.enums.BabyOutcome.LIVE);
        twins.putBabyOutcome(2, com.example.hms.enums.BabyOutcome.STILLBORN);

        List<RegisteredNewbornDTO> answer =
            service.registerAtTheDesk(twins.getId(), hospital.getId(), typedContact(), null);

        assertThat(answer).extracting(RegisteredNewbornDTO::birthOrder).containsExactly(1);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).isNeedsReview()).isTrue();
        assertThat(saved.get(1).getReviewReason()).isEqualTo(NewbornRegistrationService.REVIEW_NOT_LIVE_BIRTH);
        verify(links, never()).delete(any());
        verify(registration, times(2)).registerNewborn(any(), any(), any(), any());
    }

    @Test
    @DisplayName("the desk reaches the deliveries of its own hospital only; without a hospital, none")
    void theDeskReachesItsOwnHospitalsDeliveries() {
        DeliveryRecord delivery = foreignMothersDelivery(1);
        UUID deliveryId = delivery.getId();
        UUID elsewhere = UUID.randomUUID();
        var contact = typedContact();
        for (UUID acting : java.util.Arrays.asList(elsewhere, null)) {
            assertThatThrownBy(() -> service.registerAtTheDesk(deliveryId, acting, contact, null))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        }
        assertThat(service.pendingAt(null)).isEmpty();
        verify(registration, never()).registerNewborn(any(), any(), any(), any());
    }

    @Test
    @DisplayName("the desk lists the births waiting here, with the babies left to register")
    void theDeskListsTheBirthsWaiting() {
        DeliveryRecord twins = foreignMothersDelivery(2);
        DeliveryRecord done = foreignMothersDelivery(1);
        when(deliveries.findByHospital_IdAndNewbornRegistrationPendingTrueOrderByBirthDateTimeAscIdAsc(
            hospital.getId())).thenReturn(List.of(twins, done));
        when(links.findByDeliveryRecord_IdIn(List.of(twins.getId(), done.getId()))).thenReturn(List.of(
            DeliveryNewborn.builder().deliveryRecord(twins).birthOrder(1).build(),
            DeliveryNewborn.builder().deliveryRecord(done).birthOrder(1).build()));

        assertThat(service.pendingAt(hospital.getId())).singleElement().satisfies(pending -> {
            assertThat(pending.getDeliveryRecordId()).isEqualTo(twins.getId());
            assertThat(pending.getMotherPatientId()).isEqualTo(mother.getId());
            assertThat(pending.getMotherName()).isEqualTo("Awa Traore");
            assertThat(pending.getBirthDateTime()).isEqualTo(twins.getBirthDateTime());
            assertThat(pending.getBabiesToRegister()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("policy 2026-11-20: the mother's family access on her newborn is a verified parent's, stamped by who recorded the birth")
    void theMotherIsAVerifiedParent() {
        UUID recorder = UUID.randomUUID();

        service.registerLiveBorn(delivery(true, 1, InfantSex.FEMALE), recorder);

        ArgumentCaptor<PatientProxy> proxy = ArgumentCaptor.forClass(PatientProxy.class);
        verify(proxies).save(proxy.capture());
        assertThat(proxy.getValue().getRelationshipVerifiedAt()).isNotNull();
        assertThat(proxy.getValue().getRelationshipVerifiedByUserId()).isEqualTo(recorder);
        assertThat(proxy.getValue().isVerifiedParentOrGuardian()).isTrue();
    }

    @Test
    @DisplayName("a single live birth registers one baby at the delivering hospital, linked to the mother")
    void singleBirth() {
        DeliveryRecord delivery = delivery(true, 1, InfantSex.FEMALE);
        UUID recorder = UUID.randomUUID();

        List<DeliveryNewbornDTO> babies = service.registerLiveBorn(delivery, recorder);

        ArgumentCaptor<AdminSignupRequest> account = ArgumentCaptor.forClass(AdminSignupRequest.class);
        ArgumentCaptor<PatientRequestDTO> record = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(registration).registerNewborn(account.capture(), record.capture(), eq(hospital.getId()), any());
        PatientRequestDTO baby = record.getValue();
        assertThat(baby.getFirstName()).isEqualTo("Bébé");
        assertThat(baby.getLastName()).isEqualTo("Traore");
        assertThat(baby.getDateOfBirth()).isEqualTo(LocalDate.of(2026, 11, 12));
        assertThat(baby.getGender()).isEqualTo("FEMALE");
        assertThat(baby.getPhoneNumberPrimary()).isEqualTo("+22670000000");
        assertThat(baby.getEmergencyContactName()).isEqualTo("Awa Traore");
        assertThat(baby.getEmergencyContactRelationship()).isEqualTo("Mère");
        // The account has no login channel of its own: no e-mail, no phone.
        assertThat(account.getValue().getEmail()).isNull();
        assertThat(account.getValue().getPhoneNumber()).isNull();

        assertThat(babies).hasSize(1);
        assertThat(babies.get(0).getBirthOrder()).isEqualTo(1);
        assertThat(delivery.isNewbornRegistrationPending()).as("the pending flag is cleared").isFalse();
        assertThat(saved).singleElement().satisfies(link -> {
            assertThat(link.getMotherPatient()).isSameAs(mother);
            assertThat(link.getHospital()).isSameAs(hospital);
            assertThat(link.getDeliveryRecord()).isSameAs(delivery);
        });

        ArgumentCaptor<PatientProxy> proxy = ArgumentCaptor.forClass(PatientProxy.class);
        verify(proxies).save(proxy.capture());
        assertThat(proxy.getValue().getProxyUser()).isSameAs(motherAccount);
        assertThat(proxy.getValue().getRelationship()).isEqualTo(ProxyRelationship.PARENT);
        assertThat(proxy.getValue().getStatus()).isEqualTo(ProxyStatus.ACTIVE);

        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(AuditEventType.PATIENT_CREATE);
        assertThat(event.getValue().getHospitalId()).isEqualTo(hospital.getId());
        assertThat(event.getValue().getUserId()).isEqualTo(recorder);
    }

    @Test
    @DisplayName("twins register two babies, numbered; the recorded sex is the first baby's only")
    void twins() {
        List<DeliveryNewbornDTO> babies = service.registerLiveBorn(delivery(true, 2, InfantSex.MALE), null);

        ArgumentCaptor<PatientRequestDTO> record = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(registration, times(2)).registerNewborn(any(), record.capture(), eq(hospital.getId()), any());
        assertThat(record.getAllValues()).extracting(PatientRequestDTO::getFirstName).containsExactly("Bébé 1", "Bébé 2");
        assertThat(record.getAllValues()).extracting(PatientRequestDTO::getGender).containsExactly("MALE", null);
        assertThat(babies).extracting(DeliveryNewbornDTO::getBirthOrder).containsExactly(1, 2);
    }

    @Test
    @DisplayName("an undetermined sex stays unknown")
    void undeterminedSexStaysUnknown() {
        service.registerLiveBorn(delivery(true, 1, InfantSex.UNDETERMINED), null);

        ArgumentCaptor<PatientRequestDTO> record = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(registration).registerNewborn(any(), record.capture(), any(), any());
        assertThat(record.getValue().getGender()).isNull();
    }

    @Test
    @DisplayName("a stillbirth registers no patient")
    void stillbirth() {
        assertThat(service.registerLiveBorn(delivery(false, 1, InfantSex.FEMALE), null)).isEmpty();

        verify(registration, never()).registerNewborn(any(), any(), any(), any());
        verify(proxies, never()).save(any());
    }

    @Test
    @DisplayName("a second pass over the same delivery registers no one again")
    void reSaveIsIdempotent() {
        DeliveryRecord delivery = delivery(true, 2, InfantSex.FEMALE);
        service.registerLiveBorn(delivery, null);
        List<DeliveryNewbornDTO> again = service.registerLiveBorn(delivery, null);

        verify(registration, times(2)).registerNewborn(any(), any(), any(), any());
        assertThat(again).hasSize(2);
        assertThat(saved).hasSize(2);
    }

    @Test
    @DisplayName("a lower live-birth count flags the extra baby for review and deletes no one")
    void countLoweredIsFlaggedNotDeleted() {
        DeliveryRecord delivery = delivery(true, 2, InfantSex.FEMALE);
        service.registerLiveBorn(delivery, null);
        delivery.setNumberOfInfants(1);

        List<DeliveryNewbornDTO> after = service.registerLiveBorn(delivery, null);

        assertThat(after).hasSize(2);
        assertThat(after).extracting(DeliveryNewbornDTO::isNeedsReview).containsExactly(false, true);
        assertThat(saved.get(1).getReviewReason()).isEqualTo(NewbornRegistrationService.REVIEW_COUNT_LOWERED);
        verify(links, never()).delete(any());
        verify(links, never()).deleteAll(any());

        delivery.setLiveBirth(false);
        service.registerLiveBorn(delivery, null);
        assertThat(saved.get(0).isNeedsReview()).isTrue();
        assertThat(saved.get(0).getReviewReason()).isEqualTo(NewbornRegistrationService.REVIEW_NOT_LIVE_BIRTH);
        verify(registration, times(2)).registerNewborn(any(), any(), any(), any());
    }

    @Test
    @DisplayName("tenancy: the baby's account grant is PATIENT at the delivering hospital only")
    void grantIsTheDeliveringHospitalOnly() {
        UUID delivering = UUID.randomUUID();
        UserAccountAccess.Grant grant = UserAccountAccess.Grant.newbornPatientAt(delivering);

        assertThat(grant.requireAt(delivering)).isEqualTo(delivering);
        UUID other = UUID.randomUUID();
        assertThatThrownBy(() -> grant.requireAt(other)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> grant.requireAt(null)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("a failed registration files one reception item per receptionist of the delivering hospital")
    void failureFilesTheReceptionItem() {
        DeliveryRecord delivery = delivery(true, 1, InfantSex.FEMALE);
        User receptionist = new User();
        receptionist.setId(UUID.randomUUID());
        User admin = new User();
        admin.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(hospital.getId(), NewbornRegistrationService.PENDING_ROLE_CODES))
            .thenReturn(List.of(receptionist, admin));

        service.recordRegistrationFailure(delivery, null, new IllegalStateException("boom"));

        ArgumentCaptor<com.example.hms.payload.dto.clinical.CreateInBasketItemRequest> item =
            ArgumentCaptor.forClass(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest.class);
        verify(inBasket, times(2)).createItemInNewTransaction(item.capture());
        assertThat(item.getAllValues()).extracting(r -> r.getRecipientUserId())
            .containsExactly(receptionist.getId(), admin.getId());
        assertThat(item.getAllValues()).allSatisfy(r -> {
            assertThat(r.getHospitalId()).isEqualTo(hospital.getId());
            assertThat(r.getReferenceId()).isEqualTo(delivery.getId());
            assertThat(r.getReferenceType()).isEqualTo(NewbornRegistrationService.PENDING_REFERENCE_TYPE);
            assertThat(r.getPatientId()).isEqualTo(mother.getId());
            assertThat(r.getTitle()).isEqualTo("Nouveau-né à enregistrer");
            assertThat(r.getBody()).contains("Awa Traore");
        });
        assertThat(NewbornRegistrationService.PENDING_ROLE_CODES).containsExactly("ROLE_RECEPTIONIST");
    }

    @Test
    @DisplayName("a registration that succeeds clears the reception item; a delivery never pending files nothing")
    void successClearsTheReceptionItem() {
        DeliveryRecord delivery = delivery(true, 1, InfantSex.FEMALE);

        service.registerLiveBorn(delivery, null);

        verify(inBasket).removeAllItemsForReference(delivery.getId(), NewbornRegistrationService.PENDING_REFERENCE_TYPE);
        assertThat(delivery.isNewbornRegistrationPending()).isFalse();

        service.registerLiveBorn(delivery, null);
        verify(inBasket, times(1)).removeAllItemsForReference(any(), any());
        verify(inBasket, never()).createItemInNewTransaction(any());
    }

    @Test
    @DisplayName("QA D1714: mixed twins register the live baby only; the stillborn one is not a patient")
    void mixedTwinsRegisterTheLiveBabyOnly() {
        DeliveryRecord twins = delivery(true, 2, InfantSex.MALE);
        twins.putBabyOutcome(1, com.example.hms.enums.BabyOutcome.STILLBORN);
        twins.putBabyOutcome(2, com.example.hms.enums.BabyOutcome.LIVE);

        List<DeliveryNewbornDTO> babies = service.registerLiveBorn(twins, null);

        ArgumentCaptor<PatientRequestDTO> record = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(registration, times(1)).registerNewborn(any(), record.capture(), eq(hospital.getId()), any());
        assertThat(record.getValue().getFirstName()).isEqualTo("Bébé 2");
        assertThat(babies).extracting(DeliveryNewbornDTO::getBirthOrder).containsExactly(2);
    }

    @Test
    @DisplayName("QA D1714: a registered baby corrected to stillborn is flagged for review, never removed")
    void aBabyCorrectedToStillbornIsFlaggedForReview() {
        DeliveryRecord twins = delivery(true, 2, InfantSex.FEMALE);
        twins.putBabyOutcome(1, com.example.hms.enums.BabyOutcome.LIVE);
        twins.putBabyOutcome(2, com.example.hms.enums.BabyOutcome.LIVE);
        service.registerLiveBorn(twins, null);

        twins.putBabyOutcome(2, com.example.hms.enums.BabyOutcome.STILLBORN);
        List<DeliveryNewbornDTO> babies = service.registerLiveBorn(twins, null);

        assertThat(babies).hasSize(2);
        assertThat(babies.get(1).isNeedsReview()).isTrue();
        assertThat(babies.get(1).getReviewReason()).isEqualTo(NewbornRegistrationService.REVIEW_NOT_LIVE_BIRTH);
        assertThat(babies.get(0).isNeedsReview()).isFalse();
        verify(links, never()).delete(any());
    }
}
