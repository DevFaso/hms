package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.BedStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Admission;
import com.example.hms.model.Bed;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BedRepository;
import com.example.hms.repository.TransferOrderRepository;
import com.example.hms.enums.TransferOrderStatus;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Structured bed assignment for admissions (P0 #4).
 * <p>
 * Owns the {@code Admission.bed} ↔ {@code Bed.status} invariant: a bed is
 * OCCUPIED exactly while an admission points at it. Shared by the admission
 * lifecycle and both discharge paths — mirrors
 * {@link EncounterAutoCompletionService}, the house pattern for
 * "on discharge do X" side effects.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BedAssignmentService {

    /** The assign-bed request's bed field (QA D1366: a refused bed is named on it). */
    public static final String FIELD_BED_ID = "bedId";

    /** The transfer request's destination bed field (QA D1366). */
    public static final String FIELD_TO_BED_ID = "toBedId";

    /** Admission states that can hold a bed. */
    private static final Set<AdmissionStatus> BED_HOLDING_STATUSES = Set.of(
        AdmissionStatus.PENDING, AdmissionStatus.ACTIVE,
        AdmissionStatus.ON_LEAVE, AdmissionStatus.AWAITING_DISCHARGE);

    private final BedRepository bedRepository;
    private final AdmissionRepository admissionRepository;
    private final TransferOrderRepository transferOrderRepository;
    /** QA R101-04 (V680): the dated periods a stay held a bed; billing counts bed days from them. */
    private final com.example.hms.repository.AdmissionBedStayRepository bedStayRepository;
    /**
     * QA D804: the stay's encounter follows the admission's department. Set
     * after construction through an ObjectProvider, so the callers that build
     * this service by hand keep their constructor and no new bean cycle forms
     * around the bed service; absent, the encounter is moved at discharge.
     */
    private org.springframework.beans.factory.ObjectProvider<AdmissionStayEncounterService> stayEncounters;

    @org.springframework.beans.factory.annotation.Autowired
    void setStayEncounters(org.springframework.beans.factory.ObjectProvider<AdmissionStayEncounterService> stayEncounters) {
        this.stayEncounters = stayEncounters;
    }

    /**
     * Policy rule 2 (review of #1243): the physician's task of a newborn a midwife placed in a NICU
     * cot ends when the stay leaves that cot. Set after construction through an ObjectProvider, as
     * {@link #stayEncounters} is, so the callers that build this service by hand keep their constructor.
     */
    private org.springframework.beans.factory.ObjectProvider<com.example.hms.service.maternity.MidwifeNewbornCare> newbornCare;

    @org.springframework.beans.factory.annotation.Autowired
    void setNewbornCare(
            org.springframework.beans.factory.ObjectProvider<com.example.hms.service.maternity.MidwifeNewbornCare> newbornCare) {
        this.newbornCare = newbornCare;
    }

    /** QA r126 A-04: a closing stay ends its isolation precautions. Set after construction, as the two above. */
    private org.springframework.beans.factory.ObjectProvider<IsolationAtStayEnd> isolationAtStayEnd;

    @org.springframework.beans.factory.annotation.Autowired
    void setIsolationAtStayEnd(org.springframework.beans.factory.ObjectProvider<IsolationAtStayEnd> isolationAtStayEnd) {
        this.isolationAtStayEnd = isolationAtStayEnd;
    }

    /** QA r127 A-03: a closing stay closes the discharge requests it leaves without an object. */
    private org.springframework.beans.factory.ObjectProvider<DischargeRequestsAtStayEnd> dischargeRequestsAtStayEnd;

    @org.springframework.beans.factory.annotation.Autowired
    void setDischargeRequestsAtStayEnd(
            org.springframework.beans.factory.ObjectProvider<DischargeRequestsAtStayEnd> dischargeRequestsAtStayEnd) {
        this.dischargeRequestsAtStayEnd = dischargeRequestsAtStayEnd;
    }

    /**
     * Every way a stay stops holding a bed comes through here: a move, an unassignment, a
     * discharge. {@code movedTo} is the bed the stay takes instead, null when it takes none.
     *
     * <p>The task ends when the baby leaves NEONATOLOGY, not when it changes cot there (second
     * review of #1243): a move from one NICU cot to another, by anybody, or a transfer into
     * another NICU cot, keeps the physicians' unreviewed task.
     */
    private void leftBed(Admission admission, Bed bed, Bed movedTo) {
        boolean leavesNeonatology = isNeonatal(bed) && !isNeonatal(movedTo);
        if (leavesNeonatology && newbornCare != null && admission.getId() != null) {
            newbornCare.ifAvailable(care -> care.withdrawPhysicianTask(admission.getId()));
        }
    }

    private static boolean isNeonatal(Bed bed) {
        return bed != null && bed.getWard() != null
            && bed.getWard().getWardType() == com.example.hms.enums.WardType.NICU;
    }

    /**
     * Assign a bed to an admission: the bed must be active, AVAILABLE, and
     * belong to the admission's hospital. Any previously assigned bed is
     * released. The caller saves the admission; the bed rows are saved here.
     */
    @Transactional
    public void assignBed(Admission admission, UUID bedId) {
        // Delegates to a private helper rather than the overload below: a
        // self-invocation of a @Transactional method bypasses the Spring proxy,
        // so the annotation on the inner call would silently do nothing.
        doAssign(admission, bedId, Set.of(BedStatus.AVAILABLE), FIELD_BED_ID);
    }

    /**
     * Same, but accepting a wider set of source states.
     *
     * <p>Exists for transfer completion (Tier 2 item 30), where the
     * destination has been held {@link BedStatus#RESERVED} since the order was
     * raised precisely so nobody else could take it. Without this the transfer
     * would have to write {@code Bed.status} itself, which would make it a
     * second writer of the invariant this class exists to own.
     *
     * <p>Callers passing RESERVED must already have established that the
     * reservation belongs to them.
     */
    @Transactional
    public void assignBed(Admission admission, UUID bedId, Set<BedStatus> claimableFrom) {
        // Transfer completion: the bed was picked when the order was raised, not in this request.
        doAssign(admission, bedId, claimableFrom, null);
    }

    /**
     * The actual work, shared by both public entry points. {@code field} is the
     * request field the bed was picked in ({@code bedId}), so a bed that is no
     * longer free or does not fit the patient is named on it (QA D1366); null
     * when the request carries no bed.
     */
    private void doAssign(Admission admission, UUID bedId, Set<BedStatus> claimableFrom, String field) {
        if (!BED_HOLDING_STATUSES.contains(admission.getStatus())) {
            throw new BusinessException("bed.r7.admissionNotActive");
        }
        UUID hospitalId = admission.getHospital().getId();
        // ── Tenant isolation: a bed from another hospital reads as not-found. ──
        Bed bed = bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("bed.notFound", bedId));

        Bed current = admission.getBed();
        if (current != null && current.getId().equals(bed.getId())) {
            return; // already assigned — idempotent
        }
        if (!bed.isActive() || !claimableFrom.contains(bed.getStatus())) {
            throw refusal(field, "bed.r7.notAvailable", bedLabel(bed));
        }
        requireWardFitsPatient(bed, admission.getPatient(), field);

        if (current != null) {
            markAvailable(current);
            leftBed(admission, current, bed);
        }
        bed.setStatus(BedStatus.OCCUPIED);
        bedRepository.save(bed);

        admission.setBed(bed);
        // Keep the legacy free-text field in the "room/bed" shape the
        // worklists parse (DoctorWorklistServiceImpl splits on '/').
        admission.setRoomBed(bedLabel(bed));
        // QA R101-04: the stay holds this bed from now (billing counts bed days from these periods).
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        closeBedStay(admission, now);
        openBedStay(admission, bed, bedLabel(bed), now);
        // QA D237: a bed in another department's ward moves the stay there; the
        // admission kept the first department and every worklist kept showing it.
        if (bed.getWard() != null && bed.getWard().getDepartment() != null) {
            admission.setDepartment(bed.getWard().getDepartment());
            // QA D804: and the stay's encounter with it.
            if (stayEncounters != null) {
                stayEncounters.ifAvailable(service -> service.followStayDepartment(admission));
            }
        }
        log.info("Bed {} assigned to admission {}", bedLabel(bed), admission.getId());
    }

    /**
     * QA D431: the bed picker ignored sex and age, so a 5-year-old was put in
     * a maternity bed. A ward reserved for one population refuses a patient
     * whose record says they are outside it; a missing sex or birth date is let
     * through (an incomplete record must not block an admission).
     */
    public static void requireWardFitsPatient(Bed bed, com.example.hms.model.Patient patient) {
        requireWardFitsPatient(bed, patient, null);
    }

    /**
     * The same rule, refused on {@code field} (the request field the bed was
     * picked in: {@code bedId}, {@code toBedId}) so the form marks the picker
     * (QA D1366 class); a null field refuses without one.
     */
    public static void requireWardFitsPatient(Bed bed, com.example.hms.model.Patient patient, String field) {
        if (bed.getWard() == null || bed.getWard().getWardType() == null || patient == null) {
            return;
        }
        Integer age = patient.getDateOfBirth() == null ? null
            : java.time.Period.between(patient.getDateOfBirth(), java.time.LocalDate.now(java.time.ZoneId.systemDefault())).getYears();
        com.example.hms.enums.WardType type = bed.getWard().getWardType();
        if (type != com.example.hms.enums.WardType.NICU && isCot(bed)) {
            // An incomplete record does not rule out a baby in a rooming-in cot.
            if (age == null) {
                return;
            }
            if (!isInfant(age)) {
                throw refusal(field, "bed.ward.infantOnly", bedLabel(bed));
            }
        }
        boolean mismatch = switch (type) {
            // Policy rule 2 (2026-11-20, provisional): a baby under one year (the NICU ward's own
            // bound) takes a maternity cot beside its mother; the D431 child is still refused.
            case MATERNITY -> !(age != null && age < 1)
                && (com.example.hms.utility.ObstetricEligibility.isRecordedMale(patient)
                    || com.example.hms.utility.ObstetricEligibility.isRecordedChild(patient));
            case PEDIATRIC -> age != null && age >= 18;
            case NICU -> age != null && age >= 1;
            default -> false; // Every other ward takes any patient.
        };
        // Owner decision 2026-12-15 (QA R103-04): a baby under one year may only be placed in a neonatal,
        // maternity, paediatric or emergency ward (INFANT_WARD_ORDER); every other ward type is refused.
        boolean infantElsewhere = isInfant(age) && !INFANT_WARD_ORDER.contains(type);
        if (infantElsewhere) {
            throw refusal(field, "bed.ward.generalInfantMismatch", bedLabel(bed));
        }
        if (mismatch) {
            throw refusal(field, switch (type) {
                case MATERNITY -> "bed.ward.maternityMismatch";
                case PEDIATRIC -> "bed.ward.pediatricMismatch";
                default -> "bed.ward.nicuMismatch";
            }, bedLabel(bed));
        }
    }

    /**
     * Owner decision 2026-12-15: the wards a baby under one year is offered first, in this order (a neonatal or
     * maternity rooming-in cot, then a paediatric or emergency bed). Every other ward it may take comes after them;
     * every other ward type is refused ({@link #requireWardFitsPatient}).
     */
    public static final java.util.List<com.example.hms.enums.WardType> INFANT_WARD_ORDER = java.util.List.of(
        com.example.hms.enums.WardType.NICU, com.example.hms.enums.WardType.MATERNITY,
        com.example.hms.enums.WardType.PEDIATRIC, com.example.hms.enums.WardType.EMERGENCY);

    /** Whether the record says the patient is under one year (the NICU ward's own bound); unknown is not. */
    public static boolean isInfant(com.example.hms.model.Patient patient) {
        return patient != null && patient.getDateOfBirth() != null
            && isInfant(java.time.Period.between(patient.getDateOfBirth(),
                java.time.LocalDate.now(java.time.ZoneId.systemDefault())).getYears());
    }

    private static boolean isInfant(Integer age) {
        return age != null && age < 1;
    }

    /**
     * Where a bed stands for a baby under one year: its ward's place in {@link #INFANT_WARD_ORDER}, every other
     * ward after them; inside a maternity ward the cot / infant beds come before the adult beds. The model has no
     * cot flag, only the free-text {@code Bed.bedType}, so a cot is recognised by its wording (cot, crib, bassinet,
     * berceau, cuna, nursery, neonatal, infant, nourrisson): a hospital that types its cots otherwise sees the
     * ward's bed-number order inside the maternity ward.
     */
    public static int infantWardRank(Bed bed) {
        com.example.hms.enums.WardType type = bed.getWard() != null ? bed.getWard().getWardType() : null;
        int rank = type == null ? -1 : INFANT_WARD_ORDER.indexOf(type);
        if (rank < 0) {
            return INFANT_WARD_ORDER.size() * 2;
        }
        return rank * 2 + (type == com.example.hms.enums.WardType.MATERNITY && !isCot(bed) ? 1 : 0);
    }

    // Keep word boundaries in sync with newbornBed in bed.service.ts.
    private static final java.util.regex.Pattern COT_WORD = java.util.regex.Pattern.compile(
        "(?:^|[^\\p{L}\\p{M}\\p{N}_])(?:cots?|cribs?|bassinets?|berceaux?|cunas?|nursery|n[e\\x{E9}]onat(?:al|ology)?|infant|nourrissons?)(?![\\p{L}\\p{M}\\p{N}_])",
        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);

    private static boolean isCot(Bed bed) {
        return bed.getBedType() != null && COT_WORD.matcher(bed.getBedType()).find();
    }

    /**
     * QA D1366 (round 31): a refusal about the bed the user picked names the
     * request field it was picked in, so the form marks that picker (an
     * occupied bed answered 400 with fieldErrors null). A null field (no bed
     * in the request) refuses without one.
     */
    private static BusinessException refusal(String field, String key, Object... args) {
        return field == null ? new BusinessException(key, args) : new FieldBusinessException(field, key, args);
    }

    /**
     * Detach the admission's bed and make it available again. The caller
     * saves the admission. Used for explicit unassignment.
     */
    @Transactional
    public void unassignBed(Admission admission) {
        // QA D1428: a closed stay's bed is history (releaseBed) and may hold
        // another patient by now; freeing it here would empty their bed.
        admission.requireOpen();
        Bed bed = admission.getBed();
        if (bed == null) {
            return;
        }
        markAvailable(bed);
        leftBed(admission, bed, null);
        admission.setBed(null);
        admission.setRoomBed(null);
        closeBedStay(admission, LocalDateTime.now(ZoneId.systemDefault()));
        log.info("Bed {} unassigned from admission {}", bedLabel(bed), admission.getId());
    }

    /**
     * On discharge/cancel: free the bed but keep {@code Admission.bed} and
     * {@code roomBed} as the historical record of where the patient lay.
     */
    @Transactional
    public void releaseBed(Admission admission) {
        cancelPendingTransfer(admission);
        // QA r126 A-04: and it stops holding the patient in isolation (see IsolationAtStayEnd for which rows).
        if (isolationAtStayEnd != null) {
            isolationAtStayEnd.ifAvailable(isolation -> isolation.end(admission));
        }
        // QA r127 A-03: and a discharge request still pending for it is closed, not left to be refused later.
        if (dischargeRequestsAtStayEnd != null) {
            dischargeRequestsAtStayEnd.ifAvailable(requests -> requests.closeOvertaken(admission));
        }
        // QA R101-04: the stay stops holding its bed (or its typed room) when it closes.
        closeBedStay(admission, closedAt(admission));
        Bed bed = admission.getBed();
        if (bed == null) {
            return;
        }
        markAvailable(bed);
        leftBed(admission, bed, null);
        log.info("Bed {} released by admission {}", bedLabel(bed), admission.getId());
    }

    /**
     * QA R101-04: a stay with no structured bed whose room is typed as free text (a hospital with no
     * bed plan) holds that room from {@code since} (the admission's own time when it is created with
     * one; null means now), stops holding it when the text is cleared, and changes rooms when another
     * room is typed. A stay in a structured bed
     * is recorded by the assignment itself. The caller has saved the admission.
     */
    @Transactional
    public void followTypedRoom(Admission admission, LocalDateTime since) {
        if (admission == null || admission.getId() == null || admission.getHospital() == null
                || admission.getBed() != null) {
            return;
        }
        String typed = admission.getRoomBed() == null ? "" : admission.getRoomBed().strip();
        java.util.Optional<com.example.hms.model.AdmissionBedStay> open =
            bedStayRepository.findFirstByAdmissionIdAndEndedAtIsNull(admission.getId());
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        if (typed.isEmpty()) {
            if (open.isPresent() && open.get().getBedId() == null) {
                closeBedStay(admission, now);
            }
            return;
        }
        if (!BED_HOLDING_STATUSES.contains(admission.getStatus())) {
            return;
        }
        if (open.isEmpty()) {
            openBedStay(admission, null, typed, since != null ? since : now);
            return;
        }
        // Review of #1672: another room typed. The old room ends and the new one begins at the same time.
        if (open.get().getBedId() == null && !sameRoom(open.get().getBedLabel(), typed)) {
            closeBedStay(admission, now);
            openBedStay(admission, null, typed, now);
        }
    }

    /** Two typed rooms are one when they differ only by case or by the spaces around or inside them. */
    private static boolean sameRoom(String held, String typed) {
        return roomKey(held).equals(roomKey(typed));
    }

    private static String roomKey(String room) {
        return room == null ? "" : room.strip().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    private void openBedStay(Admission admission, Bed bed, String label, LocalDateTime at) {
        if (admission.getId() == null || admission.getHospital() == null) {
            return;
        }
        bedStayRepository.save(com.example.hms.model.AdmissionBedStay.builder()
            .hospitalId(admission.getHospital().getId())
            .admissionId(admission.getId())
            .bedId(bed != null ? bed.getId() : null)
            .bedLabel(label != null && label.length() > 100 ? label.substring(0, 100) : label)
            .startedAt(at)
            .build());
    }

    /**
     * Ends the stay's open period, if it has one. Flushed: at most one period is open per stay (a
     * unique index), and the next one is inserted in the same transaction.
     */
    private void closeBedStay(Admission admission, LocalDateTime at) {
        if (admission == null || admission.getId() == null) {
            return;
        }
        bedStayRepository.findFirstByAdmissionIdAndEndedAtIsNull(admission.getId()).ifPresent(open -> {
            open.setEndedAt(at.isBefore(open.getStartedAt()) ? open.getStartedAt() : at);
            bedStayRepository.saveAndFlush(open);
        });
    }

    /** When a closing stay left its bed: its recorded discharge when that is past, else now. */
    private static LocalDateTime closedAt(Admission admission) {
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        LocalDateTime discharged = admission != null ? admission.getActualDischargeDateTime() : null;
        return discharged != null && discharged.isBefore(now) ? discharged : now;
    }

    /**
     * QA D515: a stay closed with a transfer still ordered left the order
     * REQUESTED and its destination bed RESERVED for a patient who had gone
     * home — the bed was lost to the ward until someone found and cancelled
     * it by hand. Every discharge/cancel path releases the bed through here,
     * so the open order is cancelled and its reservation handed back with it.
     */
    private void cancelPendingTransfer(Admission admission) {
        if (admission == null || admission.getId() == null) {
            return;
        }
        transferOrderRepository.findPendingForAdmission(admission.getId()).ifPresent(order -> {
            unreserve(order.getToBed());
            order.setStatus(TransferOrderStatus.CANCELLED);
            order.setCancelledAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
            order.setCancellationReason(MessageUtil.resolve("transfer.cancelledByDischarge"));
            transferOrderRepository.save(order);
            log.info("Pending transfer {} cancelled: admission {} closed", order.getId(), admission.getId());
        });
    }

    /**
     * Discharge-approval path variant: that flow works off the patient's
     * hospital registration and never touches the Admission row directly, so
     * resolve any bed-holding admissions for the patient and release them.
     */
    @Transactional
    public void releaseBedsForPatient(UUID patientId, UUID hospitalId) {
        List<Admission> admissions = admissionRepository
            .findByPatient_IdAndHospital_IdAndStatusIn(patientId, hospitalId, BED_HOLDING_STATUSES);
        for (Admission admission : admissions) {
            releaseBed(admission);
        }
    }

    /**
     * Hold a bed for a transfer that has been ordered but not yet carried out
     * (Tier 2 item 30).
     *
     * <p>Kept here rather than in the transfer service so every write of
     * {@code Bed.status} still happens in one class. A bed that is merely
     * reserved is not occupied — the census counts it separately — but it is
     * no longer allocatable, which is the whole point of ordering a transfer
     * ahead of making it.
     */
    @Transactional
    public Bed reserveBed(UUID bedId, UUID hospitalId) {
        Bed bed = bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("bed.notFound", bedId));
        if (!bed.isActive() || bed.getStatus() != BedStatus.AVAILABLE) {
            // QA D1366: the transfer's destination, picked in toBedId.
            throw new FieldBusinessException(FIELD_TO_BED_ID, "bed.r7.notAvailable", bedLabel(bed));
        }
        bed.setStatus(BedStatus.RESERVED);
        bedRepository.save(bed);
        log.info("Bed {} reserved at hospital {}", bedLabel(bed), hospitalId);
        return bed;
    }

    /**
     * Give a reservation back. Only touches a bed that is actually RESERVED,
     * so cancelling a transfer whose destination has since been occupied by
     * somebody else cannot evict them.
     */
    @Transactional
    public void releaseReservation(Bed bed) {
        unreserve(bed);
    }

    private void unreserve(Bed bed) {
        if (bed == null || bed.getStatus() != BedStatus.RESERVED) {
            return;
        }
        bed.setStatus(BedStatus.AVAILABLE);
        bedRepository.save(bed);
        log.info("Reservation on bed {} released", bedLabel(bed));
    }

    private void markAvailable(Bed bed) {
        if (bed.getStatus() == BedStatus.OCCUPIED) {
            bed.setStatus(BedStatus.AVAILABLE);
            bedRepository.save(bed);
        }
    }

    /** "WARDCODE/BEDNUMBER" — the same shape the worklist room/bed parser expects. */
    public static String bedLabel(Bed bed) {
        String wardCode = bed.getWard() != null ? bed.getWard().getCode() : "";
        return wardCode + "/" + bed.getBedNumber();
    }
}
