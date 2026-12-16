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
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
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
 *       The patient was seen once; the episode is billed one consultation.</li>
 * </ul>
 *
 * <p><b>Not a duplicate</b>, so the stay bills as before: a visit already checked out before the admission (it is
 * never the originating visit); a visit entered after the admission was recorded (a back-dated entry never led to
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
        if (admissionId == null || admissionRepository == null) {
            // Not a stay: one consultation per visit where it took place, except that the visits one admission
            // ended are members of its episode and share one fee with it.
            if (admissionRepository == null || visit.getLedToAdmissionId() == null) {
                return true;
            }
            lockEpisode(visit.getLedToAdmissionId());
            Optional<UUID> carriedBy = otherMemberCarriesTheFee(visit, visit.getLedToAdmissionId(), null, true);
            carriedBy.ifPresent(member -> auditNotRepeatedOnTheEpisode(visit, visit.getLedToAdmissionId(), member));
            return carriedBy.isEmpty();
        }
        lockEpisode(admissionId);
        Admission stay = stayOf(visit, admissionId);
        if (stay == null) {
            return true;
        }
        if (plannedAdmission(stay, visit)) {
            return false;
        }
        Optional<UUID> billedOn = otherMemberCarriesTheFee(visit, admissionId, stay, true);
        if (billedOn.isEmpty() && emergencyEpisode != null) {
            billedOn = emergencyEpisode.billedEmergencyVisit(stay);
        }
        if (billedOn.isPresent()) {
            auditNotRepeated(visit, stay, billedOn.get());
            return false;
        }
        return true;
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
        // A repeat only of a fee already billed: the first recorded consultation billed is the episode's fee.
        otherMemberCarriesTheFee(visit, episodeId, null, false)
            .ifPresent(member -> auditRecordedRepeat(visit, episodeId, member));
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
     * Owner decision 2026-12-12: THE one question of the episode, asked by every member of it (the stay's own
     * visits, and every visit the admission ended, V675/V690): does any OTHER member already carry a live
     * consultation line, or ({@code orWillBill}) have a consultation recorded and not billed yet (its checkout will
     * bill it)? Lines and
     * services are read by {@link BillingLineCategory}. Asked under the episode lock, so whichever member is checked
     * out first carries the fee, and the others never add a default one.
     *
     * <p>Read inside the visit's hospital and patient, never across. A visit the admission ended counts only if it
     * was entered no later than the admission was recorded ({@link EpisodeOrigin}); without the admission at hand
     * (a visit's own checkout, which never loads it) the V690 link itself is that guarantee, since only the
     * admission makes it, under the same rule.
     */
    private Optional<UUID> otherMemberCarriesTheFee(Encounter visit, UUID episodeId, Admission stay,
                                                    boolean orWillBill) {
        if (episodeId == null || visit.getId() == null || encounterRepository == null || invoiceRepository == null
            || visit.getHospital() == null || visit.getHospital().getId() == null
            || visit.getPatient() == null || visit.getPatient().getId() == null) {
            return Optional.empty();
        }
        UUID hospitalId = visit.getHospital().getId();
        UUID patientId = visit.getPatient().getId();
        java.util.Map<UUID, Encounter> members = new java.util.LinkedHashMap<>();
        // The visits the admission ended (the V675 link on the admission, then every V690 link).
        if (stay != null && stay.getOriginatingEncounterId() != null) {
            encounterRepository.findByIdAndHospital_Id(stay.getOriginatingEncounterId(), hospitalId)
                .filter(origin -> EpisodeOrigin.enteredByTheAdmission(origin, stay))
                .ifPresent(origin -> members.put(origin.getId(), origin));
        }
        for (Encounter origin : nullSafe(encounterRepository.findByLedToAdmissionIdAndHospital_Id(episodeId,
                hospitalId))) {
            if (origin != null && origin.getId() != null && (stay == null
                    || EpisodeOrigin.enteredByTheAdmission(origin, stay))) {
                members.putIfAbsent(origin.getId(), origin);
            }
        }
        java.util.Set<UUID> origins = new java.util.HashSet<>(members.keySet());
        // The stay's own visits.
        for (Encounter stayVisit : nullSafe(encounterRepository.findByAdmissionIdAndHospital_Id(episodeId,
                hospitalId))) {
            if (stayVisit != null && stayVisit.getId() != null) {
                members.putIfAbsent(stayVisit.getId(), stayVisit);
            }
        }
        for (Encounter member : members.values()) {
            if (member.getId().equals(visit.getId()) || member.getPatient() == null
                || !patientId.equals(member.getPatient().getId())) {
                continue;
            }
            if (origins.contains(member.getId()) && !isVisitOfThePatient(member, patientId)) {
                continue;
            }
            if (carriesAConsultationFee(member.getId(), hospitalId)
                || (orWillBill && consultationRecordedNotYetBilled(member, hospitalId))) {
                return Optional.of(member.getId());
            }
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
        for (BillingInvoice invoice : invoiceRepository.findByEncounter_IdAndStatusNot(visitId,
                InvoiceStatus.CANCELLED)) {
            if (invoice.isCheckInCopay() || invoice.getStatus() == InvoiceStatus.CANCELLED
                || invoice.getInvoiceItems() == null) {
                continue;
            }
            if (invoice.getInvoiceItems().stream()
                    .anyMatch(line -> BillingLineCategory.isConsultation(line, itemCategory))) {
                return true;
            }
        }
        return false;
    }

    /** The category of a price-list item of this hospital; null for an unknown item or another hospital's. */
    private Function<UUID, PriceListCategory> itemCategoryAt(UUID hospitalId) {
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
        auditEpisode(visit, "Recorded consultation billed on admission " + admissionId
            + " although visit " + carriedByVisitId + " of the episode already carries one");
    }

    /** The visit of an episode whose fee another visit of it carries: ids only, from the visit itself. */
    private void auditNotRepeatedOnTheEpisode(Encounter visit, UUID admissionId, UUID billedOnVisitId) {
        auditEpisode(visit, "Consultation fee not repeated on admission " + admissionId
            + ": already billed on visit " + billedOnVisitId);
    }

    /** Ids only, from the visit itself; the audit never fails the invoice. */
    private void auditEpisode(Encounter visit, String description) {
        if (auditEventLogService == null) {
            return;
        }
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.ENCOUNTER_UPDATE)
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

    /** Ids only: no name, no amount. The audit never fails the invoice. */
    private void auditNotRepeated(Encounter stayVisit, Admission stay, UUID billedOnVisitId) {
        if (auditEventLogService == null) {
            return;
        }
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.ENCOUNTER_UPDATE)
                .status(AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY_TYPE)
                .resourceId(stayVisit.getId() == null ? null : stayVisit.getId().toString())
                .hospitalId(stay.getHospital() != null ? stay.getHospital().getId() : null)
                .patientId(stay.getPatient() != null ? stay.getPatient().getId() : null)
                .eventDescription("Consultation fee not repeated on admission " + stay.getId()
                    + ": already billed on visit " + billedOnVisitId)
                .build());
        } catch (RuntimeException ex) {
            log.warn("audit emission failed for the consultation fee not repeated on encounter {}: {}",
                stayVisit.getId(), ex.getClass().getSimpleName());
        }
    }
}
