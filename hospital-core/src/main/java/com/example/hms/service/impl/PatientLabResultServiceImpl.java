package com.example.hms.service.impl;

import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.service.lab.ClinicalLabResultView;
import com.example.hms.service.lab.PatientLabResultGrade;
import com.example.hms.service.lab.SupersededLabResults;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.service.PatientLabResultService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.security.context.HospitalContextHolder;

@Service
@RequiredArgsConstructor
@Slf4j
public class PatientLabResultServiceImpl implements PatientLabResultService {

    private static final int DEFAULT_LIMIT = 25;
    private static final int MAX_LIMIT = 100;
    /**
     * Resolvable message key, not a sentence, and deliberately the same one
     * {@code PatientChartAccess} throws — a refused staff read must be
     * indistinguishable from "no such patient".
     */
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notFound";

    private final LabResultRepository labResultRepository;
    private final PatientChartAccess patientChartAccess;
    private final HospitalRepository hospitalRepository;
    private final LabResultMapper labResultMapper;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;

    /** The owner (or staff) reads every row the read selected. */
    private static final java.util.function.Predicate<LabResult> EVERY_ROW = r -> true;
    private final com.example.hms.repository.LabSpecimenRepository labSpecimenRepository;
    /** QA D2730: what a proxy may read of the grantor's results. */
    private final com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter;

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getLabResultsForPatient(UUID patientId, UUID hospitalId, int limit) {
        return getLabResults(patientId, hospitalId, limit, false, true, EVERY_ROW);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getLabResultsForPatient(UUID patientId, UUID hospitalId, int limit,
                                                                     boolean includeUnreleasedValues) {
        return getLabResults(patientId, hospitalId, limit, false, includeUnreleasedValues, EVERY_ROW);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getLabResultsForPatientPortal(UUID patientId, UUID hospitalId, int limit) {
        return getLabResults(patientId, hospitalId, limit, true, false, EVERY_ROW);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getLabResultsForProxy(UUID patientId, int limit) {
        return getLabResults(patientId, null, limit, true, false, proxyRecordFilter.labResults());
    }

    /**
     * @param portalView true on the patient-facing path — the patient (or an
     *        authorized proxy) reading their own results, resolved from the
     *        authenticated principal by {@code PatientPortalServiceImpl}. It
     *        governs two things.
     *
     *        <p>B3 — redaction: an
     *        unreleased row keeps its identity (test, order, hospital) and
     *        {@code PENDING} but loses the value, unit, reference range,
     *        notes and performer. A preliminary value is the lab's until
     *        it is released; the patient learns only that one is coming.
     *
     *        <p>And scope: a {@code null} {@code hospitalId} is legitimate
     *        ONLY here. The portal has no hospital scope to offer and the
     *        patient owns every row, so the patient-only query is the right
     *        one. On the staff path a null scope means the scope did not
     *        resolve, and {@link #fetchRows} refuses rather than widening —
     *        see the comment there.
     */
    private List<PatientLabResultResponseDTO> getLabResults(UUID patientId, UUID hospitalId, int limit,
                                                            boolean portalView, boolean includeUnreleasedValues,
                                                            java.util.function.Predicate<LabResult> shown) {
        log.info("Fetching lab results for patient {} in hospital {}", patientId, hospitalId);

        // Staff: the chart gate — cross-hospital safe, and the hospital
        // authorization this read previously relied on the finder for. Portal:
        // the caller already established whose record it is, and the staff
        // gate is the wrong question for the patient themselves (with a scope
        // it refuses a patient their own restricted chart, and with none it
        // refuses a proxy) — see PatientChartAccess.requireOwnRecord.
        Patient patient = portalView
            ? patientChartAccess.requireOwnRecord(patientId)
            : patientChartAccess.require(patientId, hospitalId);

        int effectiveLimit = limit > 0 ? Math.min(limit, MAX_LIMIT) : DEFAULT_LIMIT;
        // Read the caller's limit first. If the pairing then removes rows —
        // and only the patient path can remove any — read again at the cap and
        // resolve once more, so the caller gets the count it asked for rather
        // than a page one short for every pair it happened to contain. Two
        // queries at most, and the second only when a pair was actually found:
        // widening every call to MAX_LIMIT made the staff path read a hundred
        // rows to return one, and a fixed +1 still came up short whenever a
        // page held more than one pair.

        // QA D741: outside the laboratory a superseded result and a legacy
        // duplicate are not current, on the portal and the staff view alike.
        boolean clinicalReader = portalView || !includeUnreleasedValues;
        List<LabResult> results = fetchRows(patient, hospitalId, effectiveLimit, portalView);
        // QA D1213 (round 23): filter first, then cut. resolvePairs used to cut
        // at the limit BEFORE currentFor removed the superseded rows, so a
        // page of 20 showed 17 and the two oldest released results (a
        // critical K 6.8 among them) could never be reached.
        // QA D2730: a proxy's read drops the rows it may not see before the cut.
        List<LabResult> visible = limited(currentFor(clinicalReader, resolvePairs(results, portalView), shown),
            effectiveLimit);
        // Only worth reading again if there are rows we have not seen AND the
        // wider read would actually be wider — at the cap it would repeat the
        // identical query for nothing.
        if (visible.size() < effectiveLimit
            && results.size() >= effectiveLimit
            && effectiveLimit < MAX_LIMIT) {
            results = fetchRows(patient, hospitalId, MAX_LIMIT, portalView);
            visible = limited(currentFor(clinicalReader, resolvePairs(results, portalView), shown), effectiveLimit);
        }

        if (!portalView && hospitalId != null) {
            // Accounted on what the staff caller is actually shown, not on the
            // wider window the pairing needed. Never on the portal: the patient
            // reading their own results, from every hospital, discloses
            // nothing to anyone. On the staff path a row this hospital's
            // laboratory performed for another hospital is its own disclosure
            // reason (#751) and is counted there alone.
            UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
            java.util.function.Predicate<LabResult> performedHere =
                r -> !portalView && CrossHospitalReachRecorder.isPerformedHere(r, hospitalId);
            reachRecorder.recordReach(patient.getId(), hospitalId, requesterUserId, null,
                CrossHospitalReachRecorder.reachOf(
                    visible.stream().filter(performedHere.negate())
                        .map(r -> hospitalIdOf(r.getLabOrder())).toList(), hospitalId),
                "Cross-hospital lab result read on the treatment relationship");
            reachRecorder.recordReach(patient.getId(), hospitalId, requesterUserId, null,
                CrossHospitalReachRecorder.reachOf(
                    visible.stream().filter(performedHere)
                        .map(r -> hospitalIdOf(r.getLabOrder())).toList(), hospitalId),
                CrossHospitalReachRecorder.LAB_RESULT_PERFORMED_HERE_DESCRIPTION);
        }

        Map<UUID, LocalDateTime> collectedAtByOrder = collectionTimesOf(visible);
        return visible.stream()
            .map(result -> toResponse(result, clinicalReader, portalView, collectedAtByOrder))
            .toList();
    }

    private static List<LabResult> shownOf(java.util.function.Predicate<LabResult> shown, List<LabResult> rows) {
        return shown == EVERY_ROW ? rows : rows.stream().filter(shown).toList();
    }

    private static List<LabResult> limited(List<LabResult> rows, int limit) {
        return rows.size() <= limit ? rows : rows.subList(0, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getLabResultsForPatientPortal(UUID patientId, int offset, int limit) {
        return pageOfCurrent(patientId, offset, limit, EVERY_ROW);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getLabResultsForProxy(UUID patientId, int offset, int limit) {
        return pageOfCurrent(patientId, offset, limit, proxyRecordFilter.labResults());
    }

    private List<PatientLabResultResponseDTO> pageOfCurrent(UUID patientId, int offset, int limit,
                                                            java.util.function.Predicate<LabResult> shown) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        int pageSize = limit > 0 ? Math.min(limit, MAX_LIMIT) : DEFAULT_LIMIT;
        int skip = Math.max(offset, 0);
        int needed = (int) Math.min((long) skip + pageSize, Integer.MAX_VALUE / 2);
        // Read a window of the patient's rows, filter it, and widen it until
        // it holds offset + limit current rows or the patient has no more
        // rows: the filter never cuts a page short, and offset skips CURRENT
        // rows only.
        int window = needed;
        List<LabResult> visible;
        while (true) {
            List<LabResult> rows = fetchRows(patient, null, window, true);
            visible = shownOf(shown, ClinicalLabResultView.current(resolvePairs(rows, true)));
            if (visible.size() >= needed || rows.size() < window || window >= Integer.MAX_VALUE / 2) {
                break;
            }
            window = (int) Math.min((long) window * 2, Integer.MAX_VALUE / 2);
        }
        int from = Math.min(skip, visible.size());
        int to = Math.min(from + pageSize, visible.size());
        List<LabResult> slice = visible.subList(from, to);
        Map<UUID, LocalDateTime> collectedAtByOrder = collectionTimesOf(slice);
        return slice.stream()
            .map(result -> toResponse(result, true, true, collectedAtByOrder))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long countLabResultsForPatientPortal(UUID patientId) {
        return countCurrent(patientId, EVERY_ROW);
    }

    @Override
    @Transactional(readOnly = true)
    public long countLabResultsForProxy(UUID patientId) {
        return countCurrent(patientId, proxyRecordFilter.labResults());
    }

    private long countCurrent(UUID patientId, java.util.function.Predicate<LabResult> shown) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        // Every row of the patient, filtered as the paged read filters them:
        // a total that counted superseded rows would promise results the list
        // never shows.
        List<LabResult> rows = fetchRows(patient, null, Integer.MAX_VALUE / 2, true);
        return shownOf(shown, ClinicalLabResultView.current(resolvePairs(rows, true))).size();
    }

    /**
     * The rows a clinical reader is shown (superseded ones removed), and of those the ones this reader
     * may see (QA D2730: a proxy's filter) - both before any cut.
     */
    private static List<LabResult> currentFor(boolean clinicalReader, List<LabResult> rows,
                                              java.util.function.Predicate<LabResult> shown) {
        // Returned results belong only to the lab worklist, even for a chart reader
        // who can otherwise see preliminary values.
        return shownOf(shown, clinicalReader ? ClinicalLabResultView.current(rows)
            : rows.stream().filter(row -> row.getReturnReason() == null).toList());
    }

    /**
     * The newest {@code window} rows for this patient, within the readable
     * hospitals when a hospital scope is in play.
     *
     * <p>The portal (the patient's own record) always reads every row of the
     * patient, whatever hospital id it passes. A staff read is scoped to the
     * readable hospitals, and a staff read with no scope is refused.
     */
    private List<LabResult> fetchRows(Patient patient, UUID hospitalId, int window, boolean portalView) {
        // id breaks resultDate ties: the second, wider read must put the same
        // rows first, or a tie at the boundary could swap between the two.
        Pageable pageable = PageRequest.of(0, window, Sort.by(Sort.Direction.DESC, "resultDate", "id"));
        List<LabResult> results;
        if (portalView) {
            // Patient portal: the caller IS the patient (or a proxy the portal
            // already authorized) and every row belongs to them, from every
            // hospital. The hospital id the portal resolved is deliberately NOT
            // a scope: scoping it made the patient a staff reader of their own
            // chart (foreign rows dropped by consent or restriction). Newest
            // first, limited at the database; resultDate is NOT NULL.
            return labResultRepository.findAllPatientResults(patient.getId(), pageable);
        }
        if (hospitalId != null) {
            Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
            // E9 #59b — results follow the patient across the readable
            // hospitals. A lab row carries no sensitivity tag of its own
            // (V158): it follows the restriction of the visit its order was
            // placed in, in the query. Every foreign row surfaced is accounted.
            UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
            Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patient.getId(), hospital.getId());
            // #751 on the staff path: a result is readable where its order is
            // handled, so staff also see what this hospital's own laboratory
            // performed for another hospital. (Portal already returned above,
            // reading every row the patient has from every hospital,
            // unscoped.)
            RestrictedVisitScope restricted = RestrictedVisitScope.of(
                recordAccessPolicy.withheldVisits(requesterUserId, patient.getId(), hospital.getId()));
            results = restricted.isEmpty()
                ? labResultRepository
                .findPatientResultsReadableAt(patient.getId(), readable, hospital.getId(), false, pageable)
                : labResultRepository.findPatientResultsReadableOutsideVisits(
                    patient.getId(), readable, hospital.getId(), restricted.visitIdsForQuery(), pageable);
        } else {
            // A staff read with no hospital scope. This used to fall through to
            // the patient-only query below, which returns EVERY hospital's rows
            // for the patient: RecordAccessPolicy.readableHospitalIds never ran,
            // and getLabResults' cross-hospital disclosure row is guarded on the
            // same null, so the widened read was not even accounted.
            //
            // PatientChartAccess.require already denies a null scope for anyone
            // but a super-admin, so what reached here was a super-admin in
            // global view — including one acting as an inherited clinical role,
            // since RoleExpansion grants that list before any @PreAuthorize
            // runs. There is no scope for such a caller to be measured against,
            // so widening is the only thing the old code could do. It refuses
            // instead: pick a hospital (the scope picker) and the read is
            // scoped, readable-checked and disclosed like every other.
            //
            // The chart's Labs tab used to send NO hospitalId in global view,
            // which would have turned this refusal into an error card with a
            // Retry that re-issued the same request forever. #731 closed that
            // first: the Labs section now declines to read without a scope and
            // renders the scope hint, so the two changes meet correctly and a
            // super-admin is asked to pick a hospital rather than shown a
            // failure. If a future caller reintroduces an unscoped read, it
            // gets a 404 here — deliberately, because an unaccounted
            // cross-tenant read is not an acceptable way to keep a tab
            // populated.
            //
            // 404, not 403, and the same key PatientChartAccess throws: a
            // caller who could not establish scope learns nothing about whether
            // the patient or the rows exist.
            //
            // Logged, though. The response is deliberately opaque, which makes
            // a scope-resolution failure indistinguishable from a genuine
            // missing patient in the logs too — and those are very different
            // operational events. The patient id only: it is already the
            // subject of this request, and nothing about the caller's own
            // tenancy belongs in a line that a 404 spike will be triaged from.
            log.warn("Staff lab-result read refused: no hospital scope resolved for patient {}",
                patient.getId());
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patient.getId());
        }
        return results;
    }

    /**
     * An analyzer reporting preliminary then final stores two rows — it must,
     * because the message control id is the replay key and a critical value is
     * notified against the row it was raised on. The patient sees the row the
     * analyzer has not superseded; the one it replaced is dropped from their
     * view, never from the record. Order completion applies the same rule, from
     * the same class. The staff path resolves nothing: both rows are the record.
     */
    private List<LabResult> resolvePairs(List<LabResult> results, boolean redactUnreleased) {
        if (!redactUnreleased) {
            return results;
        }
        List<LabResult> known = withSiblingsOfSupersedableRows(results);
        // Judge everything we know, not just the page: a winner that is itself
        // superseded must be recognisable as such before it is folded in.
        Map<UUID, LabResult> replacements = SupersededLabResults.replacements(known, known);
        if (replacements.isEmpty()) {
            return results;
        }

        Set<UUID> present = new java.util.HashSet<>();
        List<LabResult> survivors = new java.util.ArrayList<>(results.stream()
            .filter(result -> !replacements.containsKey(result.getId()) && present.add(result.getId()))
            .toList());
        // Only the rows on this page can pull a survivor in with them; a
        // sibling fetched purely to judge them is not something the patient
        // asked for.
        List<LabResult> pageWinners = results.stream()
            .map(result -> replacements.get(result.getId()))
            .filter(java.util.Objects::nonNull)
            .toList();
        // Removing a superseded row is only half of it: the row that replaced
        // it may be off the page — an observation time shared by the pair puts
        // them adjacent, so a tie can fall either side of the edge — and
        // dropping one without adding the other would take the test out of the
        // patient's view altogether.
        survivors.addAll(pageWinners.stream()
            .filter(winner -> winner.getId() != null
                && !replacements.containsKey(winner.getId())
                && present.add(winner.getId()))
            .toList());
        survivors.sort(NEWEST_FIRST);
        return survivors;
    }

    /**
     * The order the page is read in (resultDate, then id, both descending),
     * applied again once a survivor is folded in. QA D1213: the id tie-break
     * is compared as the database compares a uuid (its text, byte by byte),
     * so a re-sorted page keeps the order the query gave and two results at
     * the same time never swap between pages.
     */
    private static final java.util.Comparator<LabResult> NEWEST_FIRST =
        java.util.Comparator.comparing(LabResult::getResultDate,
                java.util.Comparator.nullsLast(java.util.Comparator.<LocalDateTime>reverseOrder()))
            .thenComparing(r -> r.getId() == null ? "" : r.getId().toString(),
                java.util.Comparator.<String>reverseOrder());

    /**
     * D49: when each order's specimen was actually collected - the earliest
     * collection among its specimens. collectedAt used to be the ORDER time,
     * which is not when anything was drawn; an order with no recorded
     * collection now reports none rather than a time nobody observed.
     */
    private Map<UUID, LocalDateTime> collectionTimesOf(List<LabResult> results) {
        Set<UUID> orderIds = results.stream()
            .map(LabResult::getLabOrder)
            .filter(java.util.Objects::nonNull)
            .map(LabOrder::getId)
            .filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Map<UUID, LocalDateTime> earliest = new java.util.HashMap<>();
        if (orderIds.isEmpty()) {
            return earliest;
        }
        for (com.example.hms.model.LabSpecimen specimen : labSpecimenRepository.findByLabOrder_IdIn(orderIds)) {
            if (specimen.getCollectedAt() == null || specimen.getLabOrder() == null) {
                continue;
            }
            earliest.merge(specimen.getLabOrder().getId(), specimen.getCollectedAt(),
                (a, b) -> a.isBefore(b) ? a : b);
        }
        return earliest;
    }

    /**
     * @param redactUnreleased an unreleased row loses its value (B3); true on the portal and on the
     *        clinical staff reads alike, so it does not say who is reading.
     * @param patientFacing the patient, or a proxy reading for them, is the reader: the laboratory's
     *        internal comment and the technologist's name stay with the staff
     *        ({@link com.example.hms.service.support.PatientSafeView#labResult}).
     */
    private PatientLabResultResponseDTO toResponse(LabResult result, boolean redactUnreleased, boolean patientFacing,
                                                   Map<UUID, LocalDateTime> collectedAtByOrder) {
        PatientLabResultResponseDTO response = toStaffResponse(result, redactUnreleased, collectedAtByOrder);
        return patientFacing ? com.example.hms.service.support.PatientSafeView.labResult(response) : response;
    }

    private PatientLabResultResponseDTO toStaffResponse(LabResult result, boolean redactUnreleased,
                                                        Map<UUID, LocalDateTime> collectedAtByOrder) {
        LabOrder labOrder = result.getLabOrder();
        LabTestDefinition testDefinition = labOrder != null ? labOrder.getLabTestDefinition() : null;
        LabResultResponseDTO mapped = labResultMapper.toResponseDTO(result);

        PatientLabResultResponseDTO.PatientLabResultResponseDTOBuilder response = PatientLabResultResponseDTO.builder()
            .id(result.getId())
            .testName(resolveTestName(labOrder, mapped))
            .testCode(testDefinition != null ? testDefinition.getTestCode() : null)
            .status(PatientLabResultGrade.statusOf(result, result.getResultValue(), mapped))
            .released(result.isReleased())
            // QA D1016: a released correction is marked, so the patient does not
            // read it as a second, unrelated result.
            .corrected(result.isReleased() && com.example.hms.service.lab.LabResultCorrections.isCorrection(result))
            .collectedAt(labOrder != null ? collectedAtByOrder.get(labOrder.getId()) : null)
            .resultedAt(result.getResultDate())
            .orderedBy(resolveStaffName(labOrder != null ? labOrder.getOrderingStaff() : null))
            .category(testDefinition != null ? testDefinition.getCategory() : null)
            .hospitalId(hospitalIdOf(labOrder))
            .hospitalName(labOrder != null && labOrder.getHospital() != null ? labOrder.getHospital().getName() : null);

        if (redactUnreleased && !result.isReleased()) {
            return response.build();
        }
        String unit = resolveUnit(result, testDefinition);
        return response
            .value(result.getResultValue())
            .unit(unit)
            .referenceRange(PatientLabResultGrade.referenceTextOf(
                labResultMapper.gradedReferenceRange(result), testDefinition))
            .unitMismatch(mapped != null && mapped.isUnitMismatch())
            .gradeUnknown(mapped != null && mapped.isGradeUnknown())
            .performedBy(resolveAssignmentUser(result.getAssignment()))
            .notes(result.getNotes())
            .build();
    }

    /**
     * The page, plus every result on the orders whose page rows the analyzer
     * marked preliminary.
     *
     * <p>A row that supersedes a preliminary is newer, and the page is newest
     * first, so it is almost always on the page already — but two rows for one
     * observation usually carry the SAME observation time, and a tie can fall
     * either side of the page edge. Rather than page wider and hope, ask for
     * the handful of siblings that could matter. Only orders that actually
     * carry a preliminary on this page are fetched, so a patient with no
     * analyzer results costs no query at all.
     */
    private List<LabResult> withSiblingsOfSupersedableRows(List<LabResult> page) {
        Set<UUID> ordersToInspect = page.stream()
            .filter(SupersededLabResults::mayBeSuperseded)
            .map(result -> orderIdOf(result.getLabOrder()))
            .filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        if (ordersToInspect.isEmpty()) {
            return page;
        }
        List<LabResult> siblings = labResultRepository.findByLabOrder_IdIn(ordersToInspect);
        List<LabResult> known = new java.util.ArrayList<>(page.size() + siblings.size());
        known.addAll(page);
        known.addAll(siblings);
        return known;
    }

    /**
     * The ORDER's id — named apart from {@link #hospitalIdOf}, which takes the
     * same argument and returns a hospital id. A reader who mistook one for
     * the other would empty the sibling lookup without failing a test.
     */
    private static UUID orderIdOf(LabOrder order) {
        return order == null ? null : order.getId();
    }

    /** Provenance (E9): the hospital that resulted the row, off the order that owns it. */
    private static UUID hospitalIdOf(LabOrder order) {
        return order == null ? null : CrossHospitalReachRecorder.hospitalIdOf(order.getHospital());
    }

    private String resolveUnit(LabResult result, LabTestDefinition definition) {
        String stated = com.example.hms.mapper.LabResultMapper.unitOf(result);
        if (stated != null) {
            return stated;
        }
        if (definition != null && definition.getUnit() != null && !definition.getUnit().isBlank()) {
            return definition.getUnit();
        }
        return null;
    }

    private String resolveTestName(LabOrder order, LabResultResponseDTO mapped) {
        if (order != null && order.getLabTestDefinition() != null
            && order.getLabTestDefinition().getName() != null
            && !order.getLabTestDefinition().getName().isBlank()) {
            return order.getLabTestDefinition().getName();
        }
        // QA D648: a deleted definition reads "deleted test" here as it does in the
        // orders table above; the clinical indication is not a test name.
        if (order != null && order.getLabTestDefinition() == null) {
            return com.example.hms.utility.MessageUtil.resolveOrRaw(
                com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL);
        }
        if (mapped != null && mapped.getLabTestName() != null && !mapped.getLabTestName().isBlank()) {
            return mapped.getLabTestName();
        }
        return "Lab Result";
    }

    private String resolveStaffName(Staff staff) {
        if (staff == null) {
            return null;
        }
        String fullName = staff.getFullName();
        if (fullName != null && !fullName.isBlank()) {
            return fullName;
        }
        if (staff.getName() != null && !staff.getName().isBlank()) {
            return staff.getName();
        }
        return Optional.ofNullable(staff.getUser())
            .map(this::resolveUserDisplay)
            .orElse(null);
    }

    private String resolveAssignmentUser(UserRoleHospitalAssignment assignment) {
        if (assignment == null) {
            return null;
        }
        return resolveUserDisplay(assignment.getUser());
    }

    private String resolveUserDisplay(User user) {
        if (user == null) {
            return null;
        }
        String firstName = user.getFirstName() != null ? user.getFirstName().trim() : "";
        String lastName = user.getLastName() != null ? user.getLastName().trim() : "";
        String full = (firstName + " " + lastName).trim();
        if (!full.isBlank()) {
            return full;
        }
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            return user.getEmail();
        }
        if (user.getUsername() != null && !user.getUsername().isBlank()) {
            return user.getUsername();
        }
        return null;
    }
}
