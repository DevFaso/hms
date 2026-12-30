package com.example.hms.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.BedStatus;
import com.example.hms.enums.WardType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Admission;
import com.example.hms.model.Bed;
import com.example.hms.model.Hospital;
import com.example.hms.model.Ward;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BedRepository;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BedAssignmentServiceTest {

    @Mock private BedRepository bedRepository;
    @Mock private AdmissionRepository admissionRepository;
    @Mock private com.example.hms.repository.TransferOrderRepository transferOrderRepository;
    @Mock private com.example.hms.repository.AdmissionBedStayRepository bedStayRepository;

    @InjectMocks private BedAssignmentService service;

    private UUID hospitalId;
    private Admission admission;
    private Ward ward;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);

        ward = Ward.builder().hospital(hospital).name("Maternity").code("MAT01")
            .wardType(WardType.MATERNITY).build();

        admission = new Admission();
        admission.setId(UUID.randomUUID());
        admission.setHospital(hospital);
        admission.setStatus(AdmissionStatus.ACTIVE);
    }

    private Bed bed(String number, BedStatus status) {
        Bed bed = Bed.builder().ward(ward).bedNumber(number).status(status).build();
        bed.setId(UUID.randomUUID());
        return bed;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Cama infantil 2-12 años", "lit infantile", "Mascot"})
    void aFiveYearOldCanUseAPaediatricBed(String label) {
        admission.setPatient(patient("FEMALE", 5));
        ward.setWardType(WardType.PEDIATRIC);
        Bed bed = bed("P01", BedStatus.AVAILABLE);
        bed.setBedType(label);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));
        service.assignBed(admission, bed.getId());
        assertThat(admission.getBed()).isSameAs(bed);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Neonatal", "néonatal", "Neonatology", "Cots", "cribs", "bassinets", "berceaux", "cunas", "nourrissons"
    })
    void cotLabelsApplyToAgeChecksAndMaternityOrdering(String label) {
        Bed cot = bed("C1", BedStatus.AVAILABLE);
        cot.setBedType(label);
        Bed adult = bed("M1", BedStatus.AVAILABLE);
        assertThat(BedAssignmentService.infantWardRank(cot)).isLessThan(BedAssignmentService.infantWardRank(adult));

        ward.setWardType(WardType.PEDIATRIC);
        var child = patient("FEMALE", 5);
        assertThatThrownBy(() -> BedAssignmentService.requireWardFitsPatient(cot, child, "toBedId"))
            .hasFieldOrPropertyWithValue("messageKey", "bed.ward.infantOnly");
    }

    @Test
    void aMaternityCotAcceptsAMissingBirthDate() {
        admission.setPatient(patient("MALE", 0));
        admission.getPatient().setDateOfBirth(null);
        Bed cot = bed("B02", BedStatus.AVAILABLE);
        cot.setBedType("Lit (berceau)");
        when(bedRepository.findByIdAndWard_Hospital_Id(cot.getId(), hospitalId)).thenReturn(Optional.of(cot));
        service.assignBed(admission, cot.getId());
        assertThat(admission.getBed()).isSameAs(cot);
    }

    @Test
    void cotRequiresAnInfantRegardlessOfAdmissionType() {
        admission.setPatient(patient("FEMALE", 28));
        admission.setAdmissionType(com.example.hms.enums.AdmissionType.NEWBORN);
        Bed cot = bed("B01", BedStatus.AVAILABLE);
        cot.setBedType("Berceau");
        when(bedRepository.findByIdAndWard_Hospital_Id(cot.getId(), hospitalId)).thenReturn(Optional.of(cot));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.assignBed(admission, cot.getId()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        admission.setPatient(patient("FEMALE", 0));
        admission.setAdmissionType(com.example.hms.enums.AdmissionType.TRANSFER);
        service.assignBed(admission, cot.getId());
        assertThat(admission.getBed()).isSameAs(cot);
    }

    @Test
    void assignBedOccupiesBedAndDerivesRoomBedLabel() {
        Bed bed = bed("B03", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));

        service.assignBed(admission, bed.getId());

        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        assertThat(admission.getBed()).isSameAs(bed);
        assertThat(admission.getRoomBed()).isEqualTo("MAT01/B03");
        verify(bedRepository).save(bed);
    }

    @Test
    void aBedInAnotherDepartmentsWardMovesTheStayThere_D237() {
        com.example.hms.model.Department surgery = new com.example.hms.model.Department();
        surgery.setId(UUID.randomUUID());
        Ward surgicalWard = Ward.builder().hospital(ward.getHospital()).name("Surgery").code("CHI01")
            .department(surgery).build();
        Bed bed = Bed.builder().ward(surgicalWard).bedNumber("C01").status(BedStatus.AVAILABLE).build();
        bed.setId(UUID.randomUUID());
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

        service.assignBed(admission, bed.getId());

        assertThat(admission.getDepartment()).isSameAs(surgery);
    }

    @Test
    @SuppressWarnings("unchecked")
    void d804_aTransferToAnotherDepartmentsBedMovesTheStayEncounterToo() {
        AdmissionStayEncounterService stayEncounters = mock(AdmissionStayEncounterService.class);
        org.springframework.beans.factory.ObjectProvider<AdmissionStayEncounterService> provider =
            mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.doAnswer(inv -> {
            ((java.util.function.Consumer<AdmissionStayEncounterService>) inv.getArgument(0)).accept(stayEncounters);
            return null;
        }).when(provider).ifAvailable(org.mockito.ArgumentMatchers.any());
        service.setStayEncounters(provider);
        com.example.hms.model.Department cardiology = new com.example.hms.model.Department();
        cardiology.setId(UUID.randomUUID());
        Ward cardioWard = Ward.builder().hospital(ward.getHospital()).name("Cardio").code("CAR01")
            .department(cardiology).build();
        Bed bed = Bed.builder().ward(cardioWard).bedNumber("K01").status(BedStatus.RESERVED).build();
        bed.setId(UUID.randomUUID());
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

        // the transfer completion's call (TransferServiceImpl): a RESERVED destination
        service.assignBed(admission, bed.getId(), java.util.Set.of(BedStatus.AVAILABLE, BedStatus.RESERVED));

        assertThat(admission.getDepartment()).isSameAs(cardiology);
        verify(stayEncounters).followStayDepartment(admission);
    }

    @Test
    @SuppressWarnings("unchecked")
    void d804_aBedInAWardWithNoDepartmentLeavesTheEncounterAlone() {
        AdmissionStayEncounterService stayEncounters = mock(AdmissionStayEncounterService.class);
        org.springframework.beans.factory.ObjectProvider<AdmissionStayEncounterService> provider =
            mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.lenient().doAnswer(inv -> {
            ((java.util.function.Consumer<AdmissionStayEncounterService>) inv.getArgument(0)).accept(stayEncounters);
            return null;
        }).when(provider).ifAvailable(org.mockito.ArgumentMatchers.any());
        service.setStayEncounters(provider);
        Bed next = bed("B09", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(next.getId(), hospitalId)).thenReturn(Optional.of(next));

        service.assignBed(admission, next.getId());

        verifyNoInteractions(stayEncounters);
    }

    @Test
    void assignBedReleasesPreviousBed() {
        Bed previous = bed("B01", BedStatus.OCCUPIED);
        admission.setBed(previous);
        Bed next = bed("B02", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(next.getId(), hospitalId))
            .thenReturn(Optional.of(next));

        service.assignBed(admission, next.getId());

        assertThat(previous.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        assertThat(next.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        assertThat(admission.getBed()).isSameAs(next);
    }

    @Test
    void assignBedRejectsUnavailableBed() {
        Bed bed = bed("B04", BedStatus.MAINTENANCE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));

        UUID bedId = bed.getId();
        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((com.example.hms.exception.BusinessException) e).getMessageKey()).isEqualTo("bed.r7.notAvailable"));
    }

    @Test
    void assignBedRejectsDischargedAdmission() {
        admission.setStatus(AdmissionStatus.DISCHARGED);
        UUID bedId = UUID.randomUUID();

        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(BusinessException.class);
        verify(bedRepository, never()).save(any(Bed.class));
    }

    @Test
    void assignBedCrossHospitalReadsAsNotFound() {
        UUID bedId = UUID.randomUUID();
        when(bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void assignBedIsIdempotentForSameBed() {
        Bed bed = bed("B05", BedStatus.OCCUPIED);
        admission.setBed(bed);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));

        service.assignBed(admission, bed.getId());

        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        verify(bedRepository, never()).save(any(Bed.class));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r126 A-04: the stay that hands its bed back also ends its isolation, bed or no bed")
    @SuppressWarnings("unchecked")
    void releaseBedEndsTheIsolationOfTheClosingStay() {
        IsolationAtStayEnd isolation = org.mockito.Mockito.mock(IsolationAtStayEnd.class);
        org.springframework.beans.factory.ObjectProvider<IsolationAtStayEnd> provider =
            org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.doAnswer(call -> {
            call.<java.util.function.Consumer<IsolationAtStayEnd>>getArgument(0).accept(isolation);
            return null;
        }).when(provider).ifAvailable(any());
        service.setIsolationAtStayEnd(provider);

        service.releaseBed(admission);

        verify(isolation).end(admission);
    }

    @Test
    void releaseBedFreesBedButKeepsHistoricalPointer() {
        Bed bed = bed("B06", BedStatus.OCCUPIED);
        admission.setBed(bed);
        admission.setRoomBed("MAT01/B06");

        service.releaseBed(admission);

        assertThat(bed.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        assertThat(admission.getBed()).isSameAs(bed); // history kept
        assertThat(admission.getRoomBed()).isEqualTo("MAT01/B06");
        verify(bedRepository).save(bed);
    }

    @Test
    void unassignBedClearsPointerAndLabel() {
        Bed bed = bed("B07", BedStatus.OCCUPIED);
        admission.setBed(bed);
        admission.setRoomBed("MAT01/B07");

        service.unassignBed(admission);

        assertThat(bed.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        assertThat(admission.getBed()).isNull();
        assertThat(admission.getRoomBed()).isNull();
    }

    @Test
    void releaseBedNoOpsWithoutBed() {
        service.releaseBed(admission);
        verify(bedRepository, never()).save(any(Bed.class));
    }

    @Test
    void releaseBedsForPatientReleasesAllHeldBeds() {
        Bed bed = bed("B08", BedStatus.OCCUPIED);
        admission.setBed(bed);
        UUID patientId = UUID.randomUUID();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(
            any(UUID.class), any(UUID.class), any()))
            .thenReturn(List.of(admission));

        service.releaseBedsForPatient(patientId, hospitalId);

        assertThat(bed.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        verify(bedRepository).save(bed);
    }

    // ── Reservations, for transfer orders (Tier 2 item 30) ──────────────
    //
    // These write Bed.status, so they belong to this class rather than the
    // transfer service — and they need testing HERE, because
    // TransferServiceImplTest mocks this class and therefore exercises none
    // of the actual state transitions.

    @Test
    void reserveBedHoldsAnAvailableBedWithoutOccupyingIt() {
        Bed bed = bed("B07", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));

        Bed held = service.reserveBed(bed.getId(), hospitalId);

        // RESERVED, not OCCUPIED: nobody is in it yet, and the census counts
        // the two separately.
        assertThat(held.getStatus()).isEqualTo(BedStatus.RESERVED);
        verify(bedRepository).save(bed);
    }

    @Test
    void reserveBedRefusesABedSomebodyIsAlreadyIn() {
        Bed bed = bed("B07", BedStatus.OCCUPIED);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));
        UUID bedId = bed.getId();

        assertThatThrownBy(() -> service.reserveBed(bedId, hospitalId))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((com.example.hms.exception.BusinessException) e).getMessageKey()).isEqualTo("bed.r7.notAvailable"));
        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
    }

    @Test
    void reserveBedRefusesABedAtAnotherHospital() {
        UUID bedId = UUID.randomUUID();
        when(bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reserveBed(bedId, hospitalId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void aReservedBedCanBeClaimedByTheTransferThatHeldIt() {
        // The completion path: the destination has been RESERVED since the
        // order was raised, so plain AVAILABLE-only assignment would refuse it.
        Bed bed = bed("B08", BedStatus.RESERVED);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));

        service.assignBed(admission, bed.getId(),
            Set.of(BedStatus.AVAILABLE, BedStatus.RESERVED));

        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        assertThat(admission.getBed()).isEqualTo(bed);
        assertThat(admission.getRoomBed()).isEqualTo("MAT01/B08");
    }

    @Test
    void ordinaryAssignmentStillRefusesAReservedBed() {
        // Somebody else's transfer is on its way to it.
        Bed bed = bed("B08", BedStatus.RESERVED);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId))
            .thenReturn(Optional.of(bed));
        UUID bedId = bed.getId();

        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((com.example.hms.exception.BusinessException) e).getMessageKey()).isEqualTo("bed.r7.notAvailable"));
        assertThat(bed.getStatus()).isEqualTo(BedStatus.RESERVED);
    }

    /**
     * QA D1366 (round 31, dup31.js): an occupied bed picked in assign-bed or as
     * a transfer destination answered 400 with fieldErrors null. The refusal
     * is named on the picker's field; transfer completion (no bed in its
     * request) still refuses without one.
     */
    @Test
    void d1366_anOccupiedBedIsRefusedOnThePickersField() {
        Bed bed = bed("B09", BedStatus.OCCUPIED);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));
        UUID bedId = bed.getId();
        Set<BedStatus> claimable = Set.of(BedStatus.AVAILABLE, BedStatus.RESERVED);

        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", BedAssignmentService.FIELD_BED_ID)
            .hasFieldOrPropertyWithValue("messageKey", "bed.r7.notAvailable");
        assertThatThrownBy(() -> service.reserveBed(bedId, hospitalId))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", BedAssignmentService.FIELD_TO_BED_ID);
        assertThatThrownBy(() -> service.assignBed(admission, bedId, claimable))
            .isInstanceOf(BusinessException.class)
            .isNotInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "bed.r7.notAvailable");
    }

    /** QA D1366 class: a bed whose ward does not fit the patient is refused on the picker's field too. */
    @Test
    void d1366_aWardThatDoesNotFitIsRefusedOnTheField() {
        ward.setWardType(com.example.hms.enums.WardType.PEDIATRIC);
        com.example.hms.model.Patient adult = new com.example.hms.model.Patient();
        adult.setDateOfBirth(java.time.LocalDate.now().minusYears(40));
        Bed bed = bed("P01", BedStatus.AVAILABLE);

        assertThatThrownBy(() -> BedAssignmentService.requireWardFitsPatient(bed, adult, "toBedId"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "toBedId")
            .hasFieldOrPropertyWithValue("messageKey", "bed.ward.pediatricMismatch");
        assertThatThrownBy(() -> BedAssignmentService.requireWardFitsPatient(bed, adult))
            .isNotInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "bed.ward.pediatricMismatch");
    }

    @Test
    void releaseReservationHandsAHeldBedBack() {
        Bed bed = bed("B09", BedStatus.RESERVED);

        service.releaseReservation(bed);

        assertThat(bed.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        verify(bedRepository).save(bed);
    }

    @Test
    void releaseReservationWillNotEvictSomebodyWhoIsActuallyInTheBed() {
        // Cancelling a stale transfer must not turf out a patient who has
        // since been put in the destination.
        Bed bed = bed("B09", BedStatus.OCCUPIED);

        service.releaseReservation(bed);

        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        verify(bedRepository, never()).save(bed);
    }

    @Test
    void releaseReservationToleratesNoBed() {
        service.releaseReservation(null);

        verify(bedRepository, never()).save(any());
    }

    /* ── D431: the bed picker ignored sex and age ─────────────────────── */

    private static com.example.hms.model.Patient patient(String gender, int years) {
        com.example.hms.model.Patient p = new com.example.hms.model.Patient();
        p.setGender(gender);
        p.setDateOfBirth(java.time.LocalDate.now().minusYears(years).minusDays(1));
        return p;
    }

    @Test
    void d431_aChildIsRefusedAMaternityBed() {
        admission.setPatient(patient("FEMALE", 5));
        Bed bed = bed("B04", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

        UUID bedId = bed.getId();
        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(BusinessException.class);
        assertThat(bed.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        verify(bedRepository, never()).save(any());
    }

    @Test
    void d431_aManIsRefusedAMaternityBed() {
        admission.setPatient(patient("MALE", 40));
        Bed bed = bed("B05", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

        UUID bedId = bed.getId();
        assertThatThrownBy(() -> service.assignBed(admission, bedId))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void d431_aWomanTakesAMaternityBed() {
        admission.setPatient(patient("FEMALE", 28));
        Bed bed = bed("B06", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

        service.assignBed(admission, bed.getId());

        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
    }

    @Test
    void d431_anAdultIsRefusedAPaediatricBedAndAnyoneTakesAGeneralOne() {
        ward.setWardType(WardType.PEDIATRIC);
        admission.setPatient(patient("MALE", 40));
        Bed paeds = bed("P01", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(paeds.getId(), hospitalId)).thenReturn(Optional.of(paeds));
        UUID paedsId = paeds.getId();
        assertThatThrownBy(() -> service.assignBed(admission, paedsId))
            .isInstanceOf(BusinessException.class);

        ward.setWardType(WardType.GENERAL);
        service.assignBed(admission, paeds.getId());
        assertThat(paeds.getStatus()).isEqualTo(BedStatus.OCCUPIED);
    }

    /** Owner decision 2026-12-15: a baby under one year is refused an adult general-ward bed, a cot is not. */
    @Test
    void aBabyIsRefusedAnAdultGeneralBed_newbornBedSteering() {
        com.example.hms.model.Patient baby = new com.example.hms.model.Patient();
        baby.setGender("FEMALE");
        baby.setDateOfBirth(java.time.LocalDate.now().minusDays(3));
        admission.setPatient(baby);
        ward.setWardType(WardType.GENERAL);
        Bed adultBed = bed("MED-01", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(adultBed.getId(), hospitalId)).thenReturn(Optional.of(adultBed));
        UUID adultBedId = adultBed.getId();

        assertThatThrownBy(() -> service.assignBed(admission, adultBedId))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getMessageKey())
            .isEqualTo("bed.ward.generalInfantMismatch");
        assertThat(adultBed.getStatus()).isEqualTo(BedStatus.AVAILABLE);

        // Other ages are unchanged: a one-year-old and an adult still take a general bed.
        admission.setPatient(patient("FEMALE", 1));
        service.assignBed(admission, adultBedId);
        assertThat(adultBed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
    }

    /** QA R103-04: a baby under one year is refused every ward type except NICU, maternity, paediatric, emergency. */
    @Test
    void aBabyIsRefusedEveryWardTypeOutsideTheInfantSet() {
        com.example.hms.model.Patient baby = new com.example.hms.model.Patient();
        baby.setGender("FEMALE");
        baby.setDateOfBirth(java.time.LocalDate.now().minusDays(3));
        admission.setPatient(baby);
        java.util.Set<WardType> allowed = java.util.EnumSet.of(
            WardType.NICU, WardType.MATERNITY, WardType.PEDIATRIC, WardType.EMERGENCY);
        for (WardType type : WardType.values()) {
            ward.setWardType(type);
            Bed bed = bed("B-" + type, BedStatus.AVAILABLE);
            if (allowed.contains(type)) {
                org.assertj.core.api.Assertions.assertThatCode(
                    () -> BedAssignmentService.requireWardFitsPatient(bed, baby, "bedId"))
                    .as(type.name()).doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> BedAssignmentService.requireWardFitsPatient(bed, baby, "bedId"))
                    .as(type.name())
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getMessageKey())
                    .isEqualTo("bed.ward.generalInfantMismatch");
            }
        }
    }

    /** QA R103-04: NICU, then maternity cots, then the other maternity beds, then paediatric, then emergency. */
    @Test
    void infantWardRankOrdersNicuMaternityCotsMaternityPaediatricEmergency() {
        ward.setWardType(WardType.NICU);
        Bed nicu = bed("N1", BedStatus.AVAILABLE);
        ward.setWardType(WardType.MATERNITY);
        Bed cot = bed("M1", BedStatus.AVAILABLE);
        cot.setBedType("Berceau");
        Bed adultMaternity = bed("M2", BedStatus.AVAILABLE);
        adultMaternity.setBedType("Lit");
        ward.setWardType(WardType.PEDIATRIC);
        Bed paeds = bed("P1", BedStatus.AVAILABLE);
        ward.setWardType(WardType.EMERGENCY);
        Bed er = bed("E1", BedStatus.AVAILABLE);
        // bed() shares one ward object: rebuild each bed's own ward so the types stay distinct.
        nicu.setWard(wardOf(WardType.NICU));
        cot.setWard(wardOf(WardType.MATERNITY));
        adultMaternity.setWard(wardOf(WardType.MATERNITY));
        paeds.setWard(wardOf(WardType.PEDIATRIC));
        er.setWard(wardOf(WardType.EMERGENCY));

        java.util.List<Bed> sorted = java.util.stream.Stream.of(er, paeds, adultMaternity, cot, nicu)
            .sorted(java.util.Comparator.comparingInt(BedAssignmentService::infantWardRank)).toList();
        assertThat(sorted).containsExactly(nicu, cot, adultMaternity, paeds, er);
    }

    private static com.example.hms.model.Ward wardOf(WardType type) {
        com.example.hms.model.Ward w = new com.example.hms.model.Ward();
        w.setWardType(type);
        return w;
    }

    @Test
    void emergencyAdmissionOfAnInfantCanUseANicuBed() {
        ward.setWardType(WardType.NICU);
        admission.setAdmissionType(com.example.hms.enums.AdmissionType.EMERGENCY);
        admission.setPatient(patient("FEMALE", 0));
        admission.getPatient().setDateOfBirth(java.time.LocalDate.now().minusWeeks(3));
        Bed bed = bed("N01", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));
        service.assignBed(admission, bed.getId());
        assertThat(admission.getBed()).isSameAs(bed);
        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
    }

    @Test
    void d431_aToddlerIsRefusedANicuBed() {
        ward.setWardType(WardType.NICU);
        admission.setPatient(patient("FEMALE", 2));
        Bed cot = bed("N01", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(cot.getId(), hospitalId)).thenReturn(Optional.of(cot));
        UUID cotId = cot.getId();

        assertThatThrownBy(() -> service.assignBed(admission, cotId))
            .hasFieldOrPropertyWithValue("messageKey", "bed.ward.nicuMismatch");
        assertThat(cot.getStatus()).isEqualTo(BedStatus.AVAILABLE);
    }

    /* ── QA D515: a discharge with a transfer still ordered ─────────────── */

    private com.example.hms.model.TransferOrder pendingTransferTo(Bed destination) {
        com.example.hms.model.TransferOrder order = new com.example.hms.model.TransferOrder();
        order.setId(UUID.randomUUID());
        order.setAdmission(admission);
        order.setToBed(destination);
        order.setStatus(com.example.hms.enums.TransferOrderStatus.REQUESTED);
        return order;
    }

    @Test
    void d515_dischargeCancelsThePendingTransferAndHandsItsBedBack() {
        // QA D515: POST /admissions/{id}/discharge with a transfer REQUESTED
        // left the order open and the destination bed RESERVED.
        Bed current = bed("C1", BedStatus.OCCUPIED);
        admission.setBed(current);
        Bed destination = bed("C2", BedStatus.RESERVED);
        com.example.hms.model.TransferOrder order = pendingTransferTo(destination);
        when(transferOrderRepository.findPendingForAdmission(admission.getId())).thenReturn(Optional.of(order));

        service.releaseBed(admission);

        assertThat(order.getStatus()).isEqualTo(com.example.hms.enums.TransferOrderStatus.CANCELLED);
        assertThat(order.getCancelledAt()).isNotNull();
        assertThat(order.getCancellationReason()).isNotBlank();
        assertThat(destination.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        assertThat(current.getStatus()).isEqualTo(BedStatus.AVAILABLE);
        verify(transferOrderRepository).save(order);
    }

    @Test
    void d515_theDischargeApprovalPathCancelsItToo() {
        UUID patientId = UUID.randomUUID();
        Bed destination = bed("C2", BedStatus.RESERVED);
        com.example.hms.model.TransferOrder order = pendingTransferTo(destination);
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any()))
            .thenReturn(List.of(admission));
        when(transferOrderRepository.findPendingForAdmission(admission.getId())).thenReturn(Optional.of(order));

        service.releaseBedsForPatient(patientId, hospitalId);

        assertThat(order.getStatus()).isEqualTo(com.example.hms.enums.TransferOrderStatus.CANCELLED);
        assertThat(destination.getStatus()).isEqualTo(BedStatus.AVAILABLE);
    }

    @Test
    void d515_aDestinationSomebodyElseNowLiesInIsNotFreed() {
        Bed destination = bed("C2", BedStatus.OCCUPIED);
        com.example.hms.model.TransferOrder order = pendingTransferTo(destination);
        when(transferOrderRepository.findPendingForAdmission(admission.getId())).thenReturn(Optional.of(order));

        service.releaseBed(admission);

        assertThat(order.getStatus()).isEqualTo(com.example.hms.enums.TransferOrderStatus.CANCELLED);
        assertThat(destination.getStatus()).isEqualTo(BedStatus.OCCUPIED);
    }

    /** QA D1428: a closed stay's bed is history and may hold another patient by now. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.AdmissionStatus.class,
        names = {"DISCHARGED", "CANCELLED", "TRANSFERRED", "DECEASED"})
    void qaD1428_aClosedStayDoesNotFreeTheBedItOnceHeld(com.example.hms.enums.AdmissionStatus closed) {
        Bed bed = bed("B07", BedStatus.OCCUPIED);
        admission.setBed(bed);
        admission.setRoomBed("MAT01/B07");
        admission.setStatus(closed);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.unassignBed(admission))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);

        assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        assertThat(admission.getRoomBed()).isEqualTo("MAT01/B07");
    }

    // ── Policy rule 2 (2026-11-20, provisional): a newborn takes a maternity cot ──

    @Test
    void policyRule2_aNewbornTakesAMaternityCot_whateverItsRecordedSex() {
        for (String sex : new String[] {"MALE", "FEMALE", null}) {
            com.example.hms.model.Patient baby = new com.example.hms.model.Patient();
            baby.setGender(sex);
            baby.setDateOfBirth(java.time.LocalDate.now().minusDays(2));
            admission.setPatient(baby);
            admission.setBed(null);
            Bed bed = bed("C-" + sex, BedStatus.AVAILABLE);
            when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

            service.assignBed(admission, bed.getId());

            assertThat(bed.getStatus()).isEqualTo(BedStatus.OCCUPIED);
        }
    }

    @Test
    void policyRule2_aOneYearOldIsStillRefusedAMaternityBed() {
        admission.setPatient(patient("FEMALE", 1));
        Bed bed = bed("B09", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(bed.getId(), hospitalId)).thenReturn(Optional.of(bed));

        UUID bedId = bed.getId();
        assertThatThrownBy(() -> service.assignBed(admission, bedId)).isInstanceOf(BusinessException.class);
    }

    // ── Review of #1243: the physician's task ends when the stay leaves its neonatal cot ──

    private com.example.hms.service.maternity.MidwifeNewbornCare wireNewbornCare() {
        com.example.hms.service.maternity.MidwifeNewbornCare care =
            mock(com.example.hms.service.maternity.MidwifeNewbornCare.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.example.hms.service.maternity.MidwifeNewbornCare> provider =
            mock(org.springframework.beans.factory.ObjectProvider.class);
        // Lenient: a move that stays in neonatology never reaches the provider.
        org.mockito.Mockito.lenient().doAnswer(invocation -> {
            java.util.function.Consumer<com.example.hms.service.maternity.MidwifeNewbornCare> consumer =
                invocation.getArgument(0);
            consumer.accept(care);
            return null;
        }).when(provider).ifAvailable(any());
        service.setNewbornCare(provider);
        return care;
    }

    private Bed cotIn(WardType type, String number) {
        Ward other = Ward.builder().hospital(admission.getHospital()).name(type.name()).code(type.name())
            .wardType(type).build();
        Bed cot = Bed.builder().ward(other).bedNumber(number).status(BedStatus.OCCUPIED).build();
        cot.setId(UUID.randomUUID());
        return cot;
    }

    @Test
    void review1243_movingTheBabyOutOfANeonatalCotWithdrawsThePhysiciansTask() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = wireNewbornCare();
        com.example.hms.model.Patient baby = new com.example.hms.model.Patient();
        baby.setDateOfBirth(java.time.LocalDate.now().minusDays(2));
        admission.setPatient(baby);
        admission.setBed(cotIn(WardType.NICU, "N1"));
        Bed maternityCot = bed("M7", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(maternityCot.getId(), hospitalId))
            .thenReturn(Optional.of(maternityCot));

        service.assignBed(admission, maternityCot.getId());

        verify(care).withdrawPhysicianTask(admission.getId());
    }

    @Test
    void review1243_movingTheBabyFromOneNeonatalCotToAnotherKeepsThePhysiciansTask() {
        admission.setAdmissionType(com.example.hms.enums.AdmissionType.NEWBORN);
        // Second review of #1243: a nurse (anybody) moves the baby N1 -> N2, or a transfer lands in
        // another NICU cot. The baby is still in neonatology: the unreviewed task must stay.
        com.example.hms.service.maternity.MidwifeNewbornCare care = wireNewbornCare();
        com.example.hms.model.Patient baby = new com.example.hms.model.Patient();
        baby.setDateOfBirth(java.time.LocalDate.now().minusDays(2));
        admission.setPatient(baby);
        Bed first = cotIn(WardType.NICU, "N1");
        admission.setBed(first);
        Bed second = cotIn(WardType.NICU, "N2");
        second.setStatus(BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(second.getId(), hospitalId)).thenReturn(Optional.of(second));

        service.assignBed(admission, second.getId());

        assertThat(admission.getBed()).isSameAs(second);
        assertThat(first.getStatus()).isNotEqualTo(BedStatus.OCCUPIED);
        verify(care, never()).withdrawPhysicianTask(any());

        // A transfer completed into a third NICU cot it had reserved: the same.
        Bed reserved = cotIn(WardType.NICU, "N3");
        reserved.setStatus(BedStatus.RESERVED);
        when(bedRepository.findByIdAndWard_Hospital_Id(reserved.getId(), hospitalId)).thenReturn(Optional.of(reserved));
        service.assignBed(admission, reserved.getId(), java.util.Set.of(BedStatus.RESERVED));
        assertThat(admission.getBed()).isSameAs(reserved);
        verify(care, never()).withdrawPhysicianTask(any());

        // The same cot posted again changes nothing at all.
        service.assignBed(admission, reserved.getId());
        verify(care, never()).withdrawPhysicianTask(any());
    }

    @Test
    void review1243_unassigningOrReleasingANeonatalCotWithdrawsTheTask_aMaternityBedWithdrawsNothing() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = wireNewbornCare();

        admission.setBed(cotIn(WardType.NICU, "N2"));
        service.unassignBed(admission);
        verify(care, times(1)).withdrawPhysicianTask(admission.getId());

        // At discharge the bed is released and kept as history: the task goes too.
        admission.setBed(cotIn(WardType.NICU, "N3"));
        service.releaseBed(admission);
        verify(care, times(2)).withdrawPhysicianTask(admission.getId());

        admission.setBed(cotIn(WardType.MATERNITY, "M8"));
        service.unassignBed(admission);
        verify(care, times(2)).withdrawPhysicianTask(any());
    }

    // ── QA R101-04 (r101): the dated periods a stay held a bed, which billing counts bed days from ──

    private com.example.hms.model.AdmissionBedStay openPeriod(Bed bed) {
        com.example.hms.model.AdmissionBedStay open = com.example.hms.model.AdmissionBedStay.builder()
            .admissionId(admission.getId()).hospitalId(hospitalId).bedId(bed != null ? bed.getId() : null)
            .bedLabel(bed == null && admission.getRoomBed() != null ? admission.getRoomBed().strip() : null)
            .startedAt(java.time.LocalDateTime.now().minusDays(1)).build();
        when(bedStayRepository.findFirstByAdmissionIdAndEndedAtIsNull(admission.getId())).thenReturn(Optional.of(open));
        return open;
    }

    @Test
    void r10104_takingABedOpensItsPeriod_andAMoveEndsTheOneBefore() {
        Bed cot = bed("C1", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(cot.getId(), hospitalId)).thenReturn(Optional.of(cot));

        service.assignBed(admission, cot.getId());

        org.mockito.ArgumentCaptor<com.example.hms.model.AdmissionBedStay> opened =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.AdmissionBedStay.class);
        verify(bedStayRepository).save(opened.capture());
        assertThat(opened.getValue().getAdmissionId()).isEqualTo(admission.getId());
        assertThat(opened.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(opened.getValue().getBedId()).isEqualTo(cot.getId());
        assertThat(opened.getValue().getStartedAt()).isNotNull();
        assertThat(opened.getValue().getEndedAt()).isNull();
        verify(bedStayRepository, never()).saveAndFlush(any());

        // A move: the period in the first cot ends, one opens in the second.
        com.example.hms.model.AdmissionBedStay first = openPeriod(cot);
        Bed next = bed("C2", BedStatus.AVAILABLE);
        when(bedRepository.findByIdAndWard_Hospital_Id(next.getId(), hospitalId)).thenReturn(Optional.of(next));

        service.assignBed(admission, next.getId());

        assertThat(first.getEndedAt()).isNotNull();
        verify(bedStayRepository).saveAndFlush(first);
        verify(bedStayRepository, times(2)).save(opened.capture());
        assertThat(opened.getValue().getBedId()).isEqualTo(next.getId());
    }

    @Test
    void r10104_theSameBedPostedAgainOpensNoSecondPeriod() {
        Bed cot = bed("C1", BedStatus.OCCUPIED);
        admission.setBed(cot);
        when(bedRepository.findByIdAndWard_Hospital_Id(cot.getId(), hospitalId)).thenReturn(Optional.of(cot));

        service.assignBed(admission, cot.getId());

        verifyNoInteractions(bedStayRepository);
    }

    @Test
    void r10104_leavingTheBedEndsItsPeriod_unassignedOrDischarged() {
        Bed cot = bed("C1", BedStatus.OCCUPIED);
        admission.setBed(cot);
        com.example.hms.model.AdmissionBedStay open = openPeriod(cot);

        service.unassignBed(admission);

        assertThat(open.getEndedAt()).isNotNull();
        verify(bedStayRepository).saveAndFlush(open);

        // At discharge: the period ends at the recorded discharge, bed kept as history.
        admission.setBed(cot);
        com.example.hms.model.AdmissionBedStay last = openPeriod(cot);
        java.time.LocalDateTime discharged = java.time.LocalDateTime.now().minusHours(2);
        admission.setActualDischargeDateTime(discharged);

        service.releaseBed(admission);

        assertThat(last.getEndedAt()).isEqualTo(discharged);
        assertThat(admission.getBed()).isSameAs(cot);
    }

    @Test
    void r10104_aTypedRoomIsHeldFromTheAdmission_andEndsWhenClearedOrAtDischarge() {
        java.time.LocalDateTime admitted = java.time.LocalDateTime.now().minusDays(3);
        admission.setRoomBed(" Salle 2 ");

        service.followTypedRoom(admission, admitted);

        org.mockito.ArgumentCaptor<com.example.hms.model.AdmissionBedStay> opened =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.AdmissionBedStay.class);
        verify(bedStayRepository).save(opened.capture());
        assertThat(opened.getValue().getBedId()).isNull();
        assertThat(opened.getValue().getBedLabel()).isEqualTo("Salle 2");
        assertThat(opened.getValue().getStartedAt()).isEqualTo(admitted);

        // Typed again while held: no second period.
        com.example.hms.model.AdmissionBedStay open = openPeriod(null);
        service.followTypedRoom(admission, null);
        verify(bedStayRepository, times(1)).save(any());

        // Cleared: the period ends.
        admission.setRoomBed("  ");
        service.followTypedRoom(admission, null);
        assertThat(open.getEndedAt()).isNotNull();

        // A stay with no structured bed that is discharged stops holding its typed room.
        admission.setRoomBed("Salle 2");
        com.example.hms.model.AdmissionBedStay typed = openPeriod(null);
        service.releaseBed(admission);
        assertThat(typed.getEndedAt()).isNotNull();
    }

    @Test
    void review1672F4_anotherTypedRoomEndsTheOldOneAndOpensTheNewAtTheSameTime() {
        admission.setRoomBed("Salle 2");
        com.example.hms.model.AdmissionBedStay roomTwo = openPeriod(null);

        // The same room, typed with other case and spaces: nothing moves.
        admission.setRoomBed("  salle   2 ");
        service.followTypedRoom(admission, null);
        assertThat(roomTwo.getEndedAt()).isNull();
        verify(bedStayRepository, never()).save(any());

        admission.setRoomBed("Salle 3");
        service.followTypedRoom(admission, null);

        assertThat(roomTwo.getEndedAt()).isNotNull();
        verify(bedStayRepository).saveAndFlush(roomTwo);
        org.mockito.ArgumentCaptor<com.example.hms.model.AdmissionBedStay> opened =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.AdmissionBedStay.class);
        verify(bedStayRepository).save(opened.capture());
        assertThat(opened.getValue().getBedId()).isNull();
        assertThat(opened.getValue().getBedLabel()).isEqualTo("Salle 3");
        assertThat(opened.getValue().getStartedAt()).isEqualTo(roomTwo.getEndedAt());
        assertThat(opened.getValue().getEndedAt()).isNull();
    }

    @Test
    void r10104_aStayWithNoBedAndNoTypedRoomHoldsNothing() {
        service.followTypedRoom(admission, java.time.LocalDateTime.now());
        service.releaseBed(admission);

        verify(bedStayRepository, never()).save(any());
        verify(bedStayRepository, never()).saveAndFlush(any());
    }
}
