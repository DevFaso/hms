package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.model.Admission;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Treatment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AdmissionEpisodeRow;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.utility.HospitalCalendar;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * QA R97-31 (owner decision 2026-12-12, provisional): one consultation fee per episode, and ONE place that decides
 * whether a visit gets the automatic consultation line. Every path that creates that line asks
 * {@link #defaultConsultationDue}; {@code ConsultationFeeDecisionGuardTest} fails a path that does not.
 *
 * <p>A visit that is not a stay gets its one consultation (one per visit where it took place). A stay's own visit
 * gets none when:
 * <ul>
 *   <li>the admission is of a kind that does not begin with a consultation (QA D2701, unless the hospital chose
 *       otherwise, V345);</li>
 *   <li>the emergency visit of the same episode was already billed ({@link EmergencyEpisodeConsultation});</li>
 *   <li><b>a visit the admission came from already carries the fee</b> (this decision): the admission ended one
 *       or more visits that were still open (a walk-in or an outpatient consultation; each records the admission,
 *       V690, and the admission the latest, V675), and one of those visits' invoices carries a consultation line.
 *       The patient was seen once; the episode is billed one consultation;</li>
 *   <li><b>a visit of the admission's day, already closed, carries the fee</b> (R116-P1-01): seen at the desk, billed
 *       and closed, then admitted the same day (the hospital's day) is still one episode.</li>
 * </ul>
 *
 * <p><b>Not a duplicate</b>, so the stay bills as before: a visit closed on an earlier day; a visit entered after the admission was recorded (a back-dated entry never led to
 * it); a visit cancelled or left unseen; a visit whose invoice was cancelled or whose
 * consultation line was removed; a visit of another hospital or another patient (the link is read inside the
 * admission's own hospital and patient, never across).
 *
 * <p>A fee left off because the episode already has one is audited, ids only. Nothing else about the money changes:
 * prices, overrides, refunds, the till and coverage are untouched.
 */
@Slf4j
@Component
@ProvisionalRule({ClinicalRuleSetKey.CONSULTATION_FEE, ClinicalRuleSetKey.EMERGENCY_EPISODE_CONSULTATION})
public class ConsultationFeeDecision {

    /**
     * QA D2701 (r65): admissions that do not start with a medical consultation. A labour admission, a planned
     * (elective) stay, a day case, a newborn's stay or a transfer in got a « Consultation générale » line by default,
     * which the cashier had to find and delete. They are billed only for the services actually recorded. An emergency,
     * urgent, observation or psychiatric admission is first seen by a doctor and keeps the default line (E3), unless
     * the episode was already billed for it.
     */
    static final Set<AdmissionType> NO_DEFAULT_CONSULTATION = EnumSet.of(
        AdmissionType.LABOR_DELIVERY,
        AdmissionType.ELECTIVE,
        AdmissionType.DAY_CASE,
        AdmissionType.NEWBORN,
        AdmissionType.TRANSFER);

    private static final String AUDIT_ENTITY_TYPE = "ENCOUNTER";

    private final AdmissionRepository admissionRepository;
    private final EncounterRepository encounterRepository;
    private final BillingInvoiceRepository invoiceRepository;
    /** Policy rule 6 (V345): a hospital may choose a default consultation on every admission. */
    private final HospitalBillingPolicyService billingPolicy;
    private final EmergencyEpisodeConsultation emergencyEpisode;
    private final AuditEventLogService auditEventLogService;
    /** The services recorded on a visit of the episode; setter-injected, null in a hand-built unit test. */
    private com.example.hms.repository.EncounterTreatmentRepository encounterTreatmentRepository;

    /** The hospital's price list, for the category of a line priced from it; null in a hand-built unit test. */
    private com.example.hms.repository.PriceListItemRepository priceListItemRepository;

    /** Which price-list item prices a recorded service not billed yet; null in a hand-built unit test. */
    private TariffResolver tariffResolver;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTariffResolver(TariffResolver tariffResolver) {
        this.tariffResolver = tariffResolver;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPriceListItemRepository(com.example.hms.repository.PriceListItemRepository repository) {
        this.priceListItemRepository = repository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEncounterTreatmentRepository(com.example.hms.repository.EncounterTreatmentRepository repository) {
        this.encounterTreatmentRepository = repository;
    }

    /**
     * The application wires every collaborator. A decision built by hand in a unit test may pass null for the ones
     * its case does not reach: a rule with no collaborator does not apply, and the visit bills its consultation.
     */
    public ConsultationFeeDecision(AdmissionRepository admissionRepository,
                                   EncounterRepository encounterRepository,
                                   BillingInvoiceRepository invoiceRepository,
                                   HospitalBillingPolicyService billingPolicy,
                                   EmergencyEpisodeConsultation emergencyEpisode,
                                   AuditEventLogService auditEventLogService) {
        this.admissionRepository = admissionRepository;
        this.encounterRepository = encounterRepository;
        this.invoiceRepository = invoiceRepository;
        this.billingPolicy = billingPolicy;
        this.emergencyEpisode = emergencyEpisode;
        this.auditEventLogService = auditEventLogService;
    }

    /**
     * Whether the visit being billed, with no service recorded on it, gets the automatic consultation line.
     * Called while the visit's invoice is being built; a refusal because the episode already has its fee is audited.
     */
    public boolean defaultConsultationDue(Encounter visit) {
        if (visit == null) {
            return false;
        }
        UUID admissionId = visit.getAdmissionId();
        // A stay's own visit, or a visit an admission ended (V690): a member of that admission's episode. Any other
        // visit gets its one consultation, where it took place.
        UUID episodeId = admissionId != null ? admissionId : visit.getLedToAdmissionId();
        if (episodeId == null || admissionRepository == null) {
            return true;
        }
        lockEpisode(episodeId);
        Admission stay = null;
        if (admissionId != null) {
            stay = stayOf(visit, admissionId);
            if (stay == null) {
                return true;
            }
            if (plannedAdmission(stay, visit)) {
                return false;
            }
        }
        AdmissionEpisodeRow episode = episodeOf(visit, episodeId, stay);
        if (episode == null) {
            return true;
        }
        Optional<EpisodeFee> carriedBy = otherMemberCarriesTheFee(visit, episode, true);
        carriedBy.filter(member -> member.evidence() != Evidence.EMERGENCY_INVOICE_ONLY)
            .ifPresent(member -> auditNotRepeatedOnTheEpisode(visit, member));
        // V742: that invoice now carries the fee of this visit too (EpisodeFeeGuard).
        if (encounterRepository != null) {
            carriedBy.ifPresent(member -> encounterRepository.recordConsultationFeeVisit(visit.getId(), member.visitId()));
        }
        return carriedBy.isEmpty();
    }

    /**
     * Owner decision 2026-12-12: one consultation fee per admission episode. A consultation recorded as a service on
     * a member of the episode is a real act and is always billed (a documented service is never dropped from the
     * invoice); when another member of the episode already carries a consultation, the repeat is audited (ids only),
     * so the cashier's review of the draft can find it. Called while the visit's invoice is built, under the
     * episode lock.
     */
    public void recordedConsultationBilled(Encounter visit) {
        if (visit == null || visit.getId() == null || admissionRepository == null || visit.getHospital() == null
            || visit.getHospital().getId() == null) {
            return;
        }
        UUID episodeId = visit.getAdmissionId() != null ? visit.getAdmissionId() : visit.getLedToAdmissionId();
        if (episodeId == null || !recordsAConsultation(visit, visit.getHospital().getId())) {
            return;
        }
        lockEpisode(episodeId);
        AdmissionEpisodeRow episode = episodeOf(visit, episodeId, null);
        if (episode == null) {
            return;
        }
        // A repeat only of a fee already billed: the first recorded consultation billed is the episode's fee.
        otherMemberCarriesTheFee(visit, episode, false)
            .ifPresent(member -> auditRecordedRepeat(visit, episodeId, member.visitId()));
    }

    /**
     * The admission, when it is the visit's hospital and patient. The id is the visit's own; this runs while the
     * invoice is built (after the commit, no acting hospital), so the visit itself is the scope: a stay of another
     * hospital or another patient decides nothing here.
     */
    private Admission stayOf(Encounter visit, UUID admissionId) {
        Admission stay = admissionRepository.findById(admissionId).orElse(null);
        if (stay == null || (visit.getHospital() != null && stay.getHospital() != null
                && !visit.getHospital().getId().equals(stay.getHospital().getId()))
            || (visit.getPatient() != null && stay.getPatient() != null
                && !java.util.Objects.equals(visit.getPatient().getId(), stay.getPatient().getId()))) {
            return null;
        }
        return stay;
    }

    /**
     * The episode lock: the admission row, held until the charge commits. Every checkout of the episode (each visit
     * the admission ended, and the stay) takes it before its visit's own lock ({@link EpisodeInvoice#lockEpisode},
     * the order a discharge writes them in), so two of them never decide the fee at the same moment and the second
     * sees the first one's invoice. Taken again here for a caller that did not (re-entrant in one transaction).
     */
    private void lockEpisode(UUID admissionId) {
        admissionRepository.lockById(admissionId);
    }

    /**
     * The episode's admission, as a lean row (a visit's checkout never loads the admission itself); null when it is
     * not this visit's hospital and patient. An admission the row cannot be read for (a hand-built unit test) is
     * still the episode of the visits linked to it, with no emergency visit found by the fallback.
     */
    private AdmissionEpisodeRow episodeOf(Encounter visit, UUID episodeId, Admission stay) {
        UUID visitHospital = visit.getHospital() != null ? visit.getHospital().getId() : null;
        UUID visitPatient = visit.getPatient() != null ? visit.getPatient().getId() : null;
        AdmissionEpisodeRow row = stay != null ? AdmissionEpisodeRow.of(stay)
            : admissionRepository.findEpisodeRow(episodeId).orElse(null);
        if (row == null) {
            return visitHospital == null || visitPatient == null ? null
                : new AdmissionEpisodeRow(episodeId, visitHospital, visitPatient, null, null, null, null);
        }
        if ((row.hospitalId() != null && visitHospital != null && !row.hospitalId().equals(visitHospital))
            || (row.patientId() != null && visitPatient != null && !row.patientId().equals(visitPatient))) {
            return null;
        }
        UUID hospitalId = visitHospital != null ? visitHospital : row.hospitalId();
        UUID patientId = visitPatient != null ? visitPatient : row.patientId();
        if (hospitalId == null || patientId == null) {
            return null;
        }
        return new AdmissionEpisodeRow(row.id(), hospitalId, patientId, row.admissionType(), row.admittedAt(),
            row.recordedAt(), row.originatingEncounterId());
    }

    /** How a visit belongs to an admission's episode. */
    enum MemberKind {
        /** The stay's own visit ({@code Encounter.admissionId}). */
        STAY,
        /** A visit the admission ended: its V675 link, or a V690 link. */
        LINKED,
        /** A same-day emergency visit that led to the stay, found by {@link EmergencyEpisodeConsultation}. */
        EMERGENCY_FALLBACK,
        /** R116-P1-01: a visit of the admission's day the admission did not end, already closed. Never linked. */
        SAME_DAY
    }

    record Member(Encounter visit, MemberKind kind) { }

    /**
     * Owner decision 2026-12-12: THE one place the members of an admission's episode are assembled, whoever asks
     * (the stay, a visit the admission ended): the stay's own visits, every visit the admission ended (V675, V690,
     * entered no later than the admission was recorded, {@link EpisodeOrigin}), and every same-day emergency visit
     * the emergency-episode rule finds, and every other visit of the admission's day (R116-P1-01). Read inside the episode's hospital and patient, never across. Called under
     * the episode lock. {@code EpisodeMemberSetGuardTest} fails any other code that assembles members itself.
     */
    List<Member> episodeMembers(AdmissionEpisodeRow episode) {
        java.util.Map<UUID, Member> members = new java.util.LinkedHashMap<>();
        if (episode == null || episode.id() == null || episode.hospitalId() == null || episode.patientId() == null) {
            return List.of();
        }
        UUID hospitalId = episode.hospitalId();
        UUID patientId = episode.patientId();
        java.util.List<Encounter> linked = new java.util.ArrayList<>();
        java.util.List<Encounter> stayVisits = List.of();
        if (encounterRepository != null && episode.originatingEncounterId() != null) {
            encounterRepository.findByIdAndHospital_Id(episode.originatingEncounterId(), hospitalId)
                .ifPresent(linked::add);
        }
        if (encounterRepository != null) {
            linked.addAll(nullSafe(encounterRepository.findByLedToAdmissionIdAndHospital_Id(episode.id(),
                hospitalId)));
            stayVisits = nullSafe(encounterRepository.findByAdmissionIdAndHospital_Id(episode.id(), hospitalId));
        }
        addLinkedVisits(members, linked, episode);
        for (Encounter stayVisit : stayVisits) {
            if (stayVisit != null && stayVisit.getId() != null && stayVisit.getPatient() != null
                && patientId.equals(stayVisit.getPatient().getId())) {
                members.putIfAbsent(stayVisit.getId(), new Member(stayVisit, MemberKind.STAY));
            }
        }
        if (emergencyEpisode != null) {
            for (Encounter visit : emergencyEpisode.visitsThatLedToTheStay(episode)) {
                members.putIfAbsent(visit.getId(), new Member(visit, MemberKind.EMERGENCY_FALLBACK));
            }
        }
        if (encounterRepository != null && episode.admittedAt() != null) {
            java.time.LocalDateTime admittedAt = episode.admittedAt();
            // The physician may date the admission a little before its recording (QA D760).
            java.time.LocalDateTime cutoff = episode.recordedAt() != null && episode.recordedAt().isAfter(admittedAt)
                ? episode.recordedAt() : admittedAt;
            for (Encounter visit : nullSafe(encounterRepository.findDeskVisitsClosedBetween(patientId, hospitalId,
                    // Wider than any day, a 25-hour one included: onTheAdmissionsDay decides.
                    admittedAt.minusDays(2), cutoff.plusDays(2)))) {
                if (isVisitOfThePatient(visit, patientId) && EpisodeOrigin.enteredBy(visit, episode.recordedAt())
                    && onTheAdmissionsDay(visit, admittedAt, cutoff)
                    && !EpisodeOrigin.ofAnotherAdmission(visit, episode, admissionRepository)) {
                    members.putIfAbsent(visit.getId(), new Member(visit, MemberKind.SAME_DAY));
                }
            }
        }
        return List.copyOf(members.values());
    }

    /**
     * Begun before the admission, and closed (begun, for one not closed) on the hospital's day of the admission or of
     * its recording: a visit begun at 23:30 and closed at 00:20 led to an admission at 01:00.
     */
    private static boolean onTheAdmissionsDay(Encounter visit, java.time.LocalDateTime admittedAt,
                                              java.time.LocalDateTime cutoff) {
        if (visit.getEncounterDate() == null || visit.getEncounterDate().isAfter(cutoff)) {
            return false;
        }
        java.time.LocalDate day = HospitalCalendar.dayOf(visit.getCheckoutTimestamp() != null
            ? visit.getCheckoutTimestamp() : visit.getEncounterDate(), visit.getHospital());
        return day.equals(HospitalCalendar.dayOf(admittedAt, visit.getHospital()))
            || day.equals(HospitalCalendar.dayOf(cutoff, visit.getHospital()));
    }

    private static void addLinkedVisits(java.util.Map<UUID, Member> members, List<Encounter> linked,
                                        AdmissionEpisodeRow episode) {
        UUID patientId = episode.patientId();
        for (Encounter visit : linked) {
            if (visit != null && visit.getId() != null && isVisitOfThePatient(visit, patientId)
                && EpisodeOrigin.enteredBy(visit, episode.recordedAt())) {
                members.putIfAbsent(visit.getId(), new Member(visit, MemberKind.LINKED));
            }
        }
    }

    /**
     * Owner decision 2026-12-12: THE one question of the episode, asked by every member over the same member set
     * ({@link #episodeMembers}): does any OTHER member already carry a live consultation line, or ({@code orWillBill})
     * have a consultation recorded and not billed yet (its checkout will bill it)? Lines and services are read by
     * {@link BillingLineCategory}; an emergency visit found by the fallback counts as billed when it has a visit
     * invoice (policy rule 6). Asked under the episode lock, so whichever member is checked out first carries the
     * fee, and the others never add a default one.
     */
    private Optional<EpisodeFee> otherMemberCarriesTheFee(Encounter visit, AdmissionEpisodeRow episode,
                                                          boolean orWillBill) {
        if (visit.getId() == null) {
            return Optional.empty();
        }
        UUID hospitalId = episode.hospitalId();
        // A live consultation outranks a pending one, which outranks an invoice-only exemption.
        EpisodeFee fallback = null;
        List<Member> members = episodeMembers(episode);
        if (orWillBill && encounterRepository != null) {
            // Review of #1775: each visit is locked before its invoices are read, so a cancellation made at the same
            // moment (EpisodeFeeGuard, the same lock) is seen here, or sees this decision. In id order: two stays
            // never wait on each other.
            members.stream().map(member -> member.visit().getId()).filter(id -> !id.equals(visit.getId())).sorted()
                .forEach(encounterRepository::lockById);
        }
        for (Member member : members) {
            Encounter other = member.visit();
            if (other.getId().equals(visit.getId())) {
                continue;
            }
            if (invoiceRepository != null && carriesAConsultationFee(other.getId(), hospitalId)) {
                return Optional.of(new EpisodeFee(other.getId(), other.getCode(), Evidence.LIVE_LINE));
            }
            if (orWillBill && (fallback == null || fallback.evidence() != Evidence.PENDING)) {
                fallback = defaultFeeExemption(member, hospitalId).orElse(fallback);
            }
        }
        return Optional.ofNullable(fallback);
    }

    /** Whether another visit of this one's episode has a consultation billed now. Reads only, locks nothing. */
    boolean anotherMemberCarriesTheFee(Encounter visit) {
        UUID episodeId = visit.getAdmissionId() != null ? visit.getAdmissionId() : visit.getLedToAdmissionId();
        if (episodeId == null || admissionRepository == null) {
            return false;
        }
        AdmissionEpisodeRow episode = episodeOf(visit, episodeId, null);
        return episode != null && otherMemberCarriesTheFee(visit, episode, false).isPresent();
    }

    private Optional<EpisodeFee> defaultFeeExemption(Member member, UUID hospitalId) {
        var other = member.visit();
        // Policy 6 still suppresses the default fee. An invoice alone proves no consultation was billed.
        if (member.kind() == MemberKind.EMERGENCY_FALLBACK && emergencyEpisode.billed(other)) {
            return Optional.of(new EpisodeFee(other.getId(), other.getCode(), Evidence.EMERGENCY_INVOICE_ONLY));
        }
        // R116-P1-01: a closed visit counts by the fee on its live invoice only; its checkout is not to come.
        if (member.kind() != MemberKind.SAME_DAY && invoiceRepository != null
            && consultationRecordedNotYetBilled(other, hospitalId)) {
            return Optional.of(new EpisodeFee(other.getId(), other.getCode(), Evidence.PENDING));
        }
        return Optional.empty();
    }

    private static <E> java.util.List<E> nullSafe(java.util.List<E> list) {
        return list == null ? java.util.List.of() : list;
    }

    /**
     * A consultation service recorded on a visit whose checkout is still to come (it never produced a visit invoice,
     * cancelled ones included): its checkout will bill it. The one notion of "pending", for the stay and for every
     * visit the admission ended.
     * Classified as the checkout will post it ({@link BillingLineCategory}): its tariff item's category when the
     * hospital's price list prices it on the visit's day, else the words of its name.
     */
    private boolean consultationRecordedNotYetBilled(Encounter other, UUID hospitalId) {
        if (encounterTreatmentRepository == null) {
            return false;
        }
        // Pending means its checkout is still to come: it never produced a visit invoice, of any status. A visit
        // whose invoice the cashier cancelled was checked out already; its recorded service is no fee to come.
        boolean everInvoiced = invoiceRepository.findByEncounter_Id(other.getId()).stream()
            .anyMatch(invoice -> !invoice.isBesideTheVisitInvoice());
        return !everInvoiced && recordsAConsultation(other, hospitalId);
    }

    /** Whether a consultation service is recorded on the visit, classified as its checkout posts it. */
    private boolean recordsAConsultation(Encounter other, UUID hospitalId) {
        if (encounterTreatmentRepository == null) {
            return false;
        }
        Function<UUID, PriceListCategory> itemCategory = itemCategoryAt(hospitalId);
        java.time.LocalDate day = tariffResolver == null ? null
            : tariffResolver.businessDayOf(other.getCheckoutTimestamp());
        for (com.example.hms.model.EncounterTreatment given : encounterTreatmentRepository.findByEncounter_Id(
                other.getId())) {
            Treatment service = given.getTreatment();
            if (service == null || service.getName() == null) {
                continue;
            }
            PriceListCategory tariffed = tariffResolver == null || service.getId() == null ? null
                : tariffResolver.peek(hospitalId, PriceListLinkType.TREATMENT, service.getId().toString(), day)
                    .map(tariff -> itemCategory.apply(tariff.itemId()))
                    .orElse(null);
            if (BillingLineCategory.ofRecordedService(service, tariffed) == PriceListCategory.CONSULTATION) {
                return true;
            }
        }
        return false;
    }

    /** QA D2701: whether the stay is of a kind that does not begin with a consultation, at this hospital. */
    private boolean plannedAdmission(Admission stay, Encounter visit) {
        UUID hospitalId = visit.getHospital() != null ? visit.getHospital().getId() : null;
        // Policy rule 6: a hospital that chose a default consultation on every admission gets one.
        if (billingPolicy != null && billingPolicy.autoConsultationOnPlannedAdmission(hospitalId)) {
            return false;
        }
        return stay.getAdmissionType() != null && NO_DEFAULT_CONSULTATION.contains(stay.getAdmissionType());
    }

    /** A real visit (not a stay, not a prescription anchor, not ended unseen) of this patient. */
    private static boolean isVisitOfThePatient(Encounter visit, UUID patientId) {
        return visit.getPatient() != null && patientId.equals(visit.getPatient().getId())
            && visit.getAdmissionId() == null && !visit.isPrescriptionAnchor()
            && !EncounterStatus.ENDED_UNSEEN.contains(visit.getStatus());
    }

    /**
     * A visit invoice that is not cancelled (the check-in copay alone is not one) with a consultation line still on
     * it ({@link BillingLineCategory}: a line priced from a CONSULTATION item of the hospital's price list is one,
     * whatever it was posted as). A cancelled invoice, or a line the cashier removed, is no fee: the stay then bills
     * its own.
     */
    private boolean carriesAConsultationFee(UUID visitId, UUID hospitalId) {
        Function<UUID, PriceListCategory> itemCategory = itemCategoryAt(hospitalId);
        return carriesALine(visitId, line -> BillingLineCategory.isConsultation(line, itemCategory));
    }

    /** Whether a live invoice of the visit (the check-in copay alone is not one) has a line that matches. */
    boolean carriesALine(UUID visitId, java.util.function.Predicate<com.example.hms.model.InvoiceItem> matches) {
        for (BillingInvoice invoice : invoiceRepository.findByEncounter_IdAndStatusNot(visitId,
                InvoiceStatus.CANCELLED)) {
            if (invoice.isCheckInCopay() || invoice.getStatus() == InvoiceStatus.CANCELLED
                || invoice.getInvoiceItems() == null) {
                continue;
            }
            if (invoice.getInvoiceItems().stream().anyMatch(matches)) {
                return true;
            }
        }
        return false;
    }

    /** The category of a price-list item of this hospital; null for an unknown item or another hospital's. */
    Function<UUID, PriceListCategory> itemCategoryAt(UUID hospitalId) {
        if (priceListItemRepository == null || hospitalId == null) {
            return id -> null;
        }
        return id -> priceListItemRepository.findById(id)
            .filter(item -> hospitalId.equals(item.getHospitalId()))
            .map(com.example.hms.model.PriceListItem::getCategory)
            .orElse(null);
    }

    /** A consultation recorded on a member of an episode that already has one: billed, and audited (ids only). */
    private void auditRecordedRepeat(Encounter visit, UUID admissionId, UUID carriedByVisitId) {
        auditEpisode(visit, AuditEventType.ENCOUNTER_UPDATE, "Recorded consultation billed on admission " + admissionId
            + " although visit " + carriedByVisitId + " of the episode already carries one");
    }

    private enum Evidence { LIVE_LINE, PENDING, EMERGENCY_INVOICE_ONLY }

    private record EpisodeFee(UUID visitId, String visitCode, Evidence evidence) { }

    private void auditNotRepeatedOnTheEpisode(Encounter visit, EpisodeFee fee) {
        String code = fee.visitCode() == null || fee.visitCode().isBlank() ? "—" : fee.visitCode();
        if (fee.evidence() == Evidence.LIVE_LINE) {
            auditEpisode(visit, AuditEventType.CONSULTATION_FEE_NOT_REPEATED,
                "Consultation fee not repeated: already billed on visit " + code);
        } else {
            auditEpisode(visit, AuditEventType.CONSULTATION_FEE_NOT_REPEATED,
                "Consultation fee not repeated: billing pending on visit " + code);
        }
    }

    private void auditEpisode(Encounter visit, AuditEventType type, String description) {
        if (auditEventLogService == null) {
            return;
        }
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(type)
                .status(AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY_TYPE)
                .resourceId(visit.getId() == null ? null : visit.getId().toString())
                .hospitalId(visit.getHospital() != null ? visit.getHospital().getId() : null)
                .patientId(visit.getPatient() != null ? visit.getPatient().getId() : null)
                .eventDescription(description)
                .build());
        } catch (RuntimeException ex) {
            log.warn("audit emission failed for the consultation fee of encounter {}: {}",
                visit.getId(), ex.getClass().getSimpleName());
        }
    }
}
