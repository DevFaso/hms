package com.example.hms.service.analytics;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.analytics.HospitalVisitsDTO;
import com.example.hms.payload.dto.analytics.HospitalVisitsDTO.HospitalVisits;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.Scope;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Visits per hospital, scoped to whoever is asking.
 *
 * <p>The scope rule is {@link MorbidityAnalyticsServiceImpl}'s, line for line: it is derived from
 * {@link RoleValidator#requireActiveHospitalId()} ({@code null} = a verified super-admin in global
 * view), a scoped caller reads the hospital the request acts at and no other, and a
 * {@code hospitalFilter} naming another hospital answers exactly as one that does not exist.
 *
 * <p><strong>What counts as a visit.</strong> An encounter dated ({@code encounterDate}) in the
 * period, except:
 * <ul>
 *   <li>a prescription's anchor ({@link EncounterRepository#NOT_PRESCRIPTION_ANCHOR}): bookkeeping,
 *       not a visit, left out of every visit count in the product;</li>
 *   <li>{@code SCHEDULED}: planned, the patient has not arrived;</li>
 *   <li>{@code CANCELLED} and {@code LEFT_WITHOUT_BEING_SEEN}
 *       ({@link EncounterStatus#ENDED_UNSEEN}): closed without a consultation.</li>
 * </ul>
 * A visit still open (arrived, in triage, in progress...) counts: the patient came.
 *
 * <p>Totals only, never a visit or a patient row.
 */
@Service
@RequiredArgsConstructor
public class VisitVolumeAnalyticsServiceImpl implements VisitVolumeAnalyticsService {

    /** The statuses that are not a visit received: not arrived yet, or closed without a consultation. */
    static final Set<EncounterStatus> NOT_A_VISIT;

    static {
        EnumSet<EncounterStatus> excluded = EnumSet.copyOf(EncounterStatus.ENDED_UNSEEN);
        excluded.add(EncounterStatus.SCHEDULED);
        NOT_A_VISIT = Collections.unmodifiableSet(excluded);
    }

    private final EncounterRepository encounterRepository;
    private final HospitalRepository hospitalRepository;
    private final RoleValidator roleValidator;

    @Override
    @Transactional(readOnly = true)
    public HospitalVisitsDTO visitsByHospital(SurveillancePeriod period, UUID hospitalFilter) {
        // null == "global", the resolver's contract for an unscoped super-admin.
        UUID acting = roleValidator.requireActiveHospitalId();
        if (hospitalFilter == null) {
            return acting == null ? networkView(period) : hospitalView(acting, period);
        }
        if (acting == null) {
            // A verified super-admin in global view reaches every hospital; an unknown id is not found.
            return hospitalView(hospitalFilter, period);
        }
        if (!hospitalFilter.equals(acting)) {
            // Another hospital answers exactly as one that does not exist, whether or not the
            // caller works there too.
            throw new ResourceNotFoundException("morbidity.hospital.notFound");
        }
        return hospitalView(acting, period);
    }

    @Override
    @Transactional(readOnly = true)
    public long receivedVisitsAt(UUID hospitalId, java.time.LocalDateTime from, java.time.LocalDateTime to) {
        return encounterRepository.countReceivedVisitsAtHospital(hospitalId, from, to, NOT_A_VISIT);
    }

    private HospitalVisitsDTO networkView(SurveillancePeriod period) {
        List<HospitalVisits> rows = encounterRepository
            .countReceivedVisitsByHospital(period.from(), period.to(), NOT_A_VISIT).stream()
            .map(row -> new HospitalVisits(row.getHospitalId(), row.getHospitalName(), row.getHospitalCode(), row.getTotal()))
            .toList();
        long total = rows.stream().mapToLong(HospitalVisits::visits).sum();
        return new HospitalVisitsDTO(period.label(), period.type(), Scope.NETWORK, total, rows);
    }

    private HospitalVisitsDTO hospitalView(UUID hospitalId, SurveillancePeriod period) {
        // Read before counting: a pharmacy, a laboratory or an unknown id is not a hospital here.
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("morbidity.hospital.notFound"));
        long visits = receivedVisitsAt(hospitalId, period.from(), period.to());
        return new HospitalVisitsDTO(period.label(), period.type(), Scope.HOSPITAL, visits,
            List.of(new HospitalVisits(hospital.getId(), hospital.getName(), hospital.getCode(), visits)));
    }
}
