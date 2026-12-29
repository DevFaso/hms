package com.example.hms.service.maternity;

import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.mapper.LaborMapper;
import com.example.hms.model.labor.LaborEpisode;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.payload.dto.clinical.labor.LaborAlertDTO;
import com.example.hms.payload.dto.clinical.labor.LabourBoardAlertResponse;
import com.example.hms.payload.dto.clinical.labor.LabourBoardResponse;
import com.example.hms.payload.dto.clinical.labor.LabourBoardRowResponse;
import com.example.hms.repository.LaborEpisodeRepository;
import com.example.hms.repository.LaborPartographEntryRepository;
import com.example.hms.security.chart.RestrictedChartGate;
import com.example.hms.service.safeguarding.MinorLabourSafeguarding;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The labour board: every woman in labour at ONE hospital on one screen, most urgent first.
 *
 * <p>Built on what the labour ward already records, with no clinical rule of its own:
 * <ul>
 *   <li>the rows are the hospital's ACTIVE labour episodes, the ones its maternity labour list shows
 *       ({@code LaborService#getActiveEpisodesAt}); never another hospital's;</li>
 *   <li>the values are the newest charted value of each measure, with the time it was observed;</li>
 *   <li>the alerts are the partograph alerts stored when the entries were charted, kept while they still stand
 *       ({@link LabourStandingAlerts});</li>
 *   <li>the order is the alert level (URGENT, then CAUTION, then none), then the woman nobody has observed for the
 *       longest time (her newest observation, or her admission while nothing is charted).</li>
 * </ul>
 * A woman whose chart is restricted for the caller ({@link RestrictedChartGate}) keeps her row, with who and since
 * when only: she is in labour on the ward, so the board must not look one woman short.
 */
@Service
@RequiredArgsConstructor
public class LabourBoardService {

    private final LaborEpisodeRepository episodeRepository;
    private final LaborPartographEntryRepository entryRepository;
    private final LaborMapper laborMapper;
    private final MinorLabourSafeguarding minorLabourSafeguarding;
    private final ObjectProvider<RestrictedChartGate> restrictedChartGate;

    @Transactional(readOnly = true)
    public LabourBoardResponse boardAt(UUID hospitalId) {
        if (hospitalId == null) {
            // One hospital's board, as its labour list: there is no global one.
            throw new BusinessException("maternity.labor.hospitalRequiredToList");
        }
        List<LaborEpisode> episodes = episodeRepository
            .findByHospital_IdAndStatusOrderByAdmittedAtDesc(hospitalId, LaborStatus.ACTIVE);
        Set<UUID> blocked = blockedAmong(episodes);
        // The blocked charts' partographs are not even read.
        List<UUID> readable = episodes.stream()
            .filter(episode -> !blocked.contains(patientIdOf(episode)))
            .map(LaborEpisode::getId)
            .toList();
        Map<UUID, List<LaborPartographEntry>> entriesByEpisode = new LinkedHashMap<>();
        if (!readable.isEmpty()) {
            for (LaborPartographEntry entry : entryRepository.findBoardEntries(readable)) {
                entriesByEpisode.computeIfAbsent(entry.getEpisode().getId(), id -> new ArrayList<>()).add(entry);
            }
        }
        List<LabourBoardRowResponse> rows = new ArrayList<>();
        for (LaborEpisode episode : episodes) {
            rows.add(blocked.contains(patientIdOf(episode))
                ? restrictedRow(episode)
                : row(episode, entriesByEpisode.getOrDefault(episode.getId(), List.of())));
        }
        rows.sort(MOST_URGENT_FIRST);
        return LabourBoardResponse.builder().generatedAt(LocalDateTime.now()).rows(rows).build();
    }

    /** The alert level, then the woman unobserved for the longest time. */
    static final Comparator<LabourBoardRowResponse> MOST_URGENT_FIRST = Comparator
        .comparingInt(LabourBoardService::severityRank)
        .thenComparing(LabourBoardService::lastSeenAt, Comparator.nullsFirst(Comparator.naturalOrder()));

    private static int severityRank(LabourBoardRowResponse row) {
        if (LaborAlertSeverity.URGENT.name().equals(row.getHighestSeverity())) {
            return 0;
        }
        return LaborAlertSeverity.CAUTION.name().equals(row.getHighestSeverity()) ? 1 : 2;
    }

    private static LocalDateTime lastSeenAt(LabourBoardRowResponse row) {
        return row.getLatestObservationAt() != null ? row.getLatestObservationAt() : row.getAdmittedAt();
    }

    private Set<UUID> blockedAmong(List<LaborEpisode> episodes) {
        RestrictedChartGate gate = restrictedChartGate.getIfAvailable();
        if (gate == null || episodes.isEmpty() || !gate.isSubject() || !gate.anyRestricted()) {
            return Set.of();
        }
        return gate.blockedAmong(episodes.stream().map(LabourBoardService::patientIdOf)
            .filter(Objects::nonNull).toList());
    }

    private static UUID patientIdOf(LaborEpisode episode) {
        return episode.getPatient() != null ? episode.getPatient().getId() : null;
    }

    private static LabourBoardRowResponse identity(LaborEpisode episode) {
        return LabourBoardRowResponse.builder()
            .episodeId(episode.getId())
            .patientId(patientIdOf(episode))
            .patientName(episode.getPatient() != null ? episode.getPatient().getFullName() : null)
            .hospitalId(episode.getHospital() != null ? episode.getHospital().getId() : null)
            .admittedAt(episode.getAdmittedAt())
            .alerts(List.of())
            .build();
    }

    private static LabourBoardRowResponse restrictedRow(LaborEpisode episode) {
        LabourBoardRowResponse row = identity(episode);
        row.setChartRestricted(true);
        return row;
    }

    /** @param entries the episode's entries, oldest first */
    private LabourBoardRowResponse row(LaborEpisode episode, List<LaborPartographEntry> entries) {
        LabourBoardRowResponse row = identity(episode);
        row.setMinorSafeguardingUnderYears(
            minorLabourSafeguarding.coveredThresholdYears(episode.getPatient(), episode.getAdmittedAt()));
        row.setGestationalAgeWeeks(episode.getGestationalAgeWeeks());
        row.setGravida(episode.getGravida());
        row.setPara(episode.getPara());
        row.setEntryCount(entries.size());
        row.setLatestObservationAt(entries.isEmpty() ? null : entries.get(entries.size() - 1).getObservationTime());
        // Newest first: the first entry that charted a measure gives its value and its time.
        for (int i = entries.size() - 1; i >= 0; i--) {
            readInto(row, entries.get(i));
        }
        List<LabourBoardAlertResponse> alerts = standingAlerts(episode, entries);
        row.setAlerts(alerts);
        row.setHighestSeverity(alerts.isEmpty() ? null : alerts.get(0).getSeverity());
        return row;
    }

    /** Each measure the row does not hold yet takes this entry's value, with the entry's time. */
    private static void readInto(LabourBoardRowResponse row, LaborPartographEntry entry) {
        LocalDateTime at = entry.getObservationTime();
        if (row.getFetalHeartRateBpm() == null && entry.getFetalHeartRateBpm() != null) {
            row.setFetalHeartRateBpm(entry.getFetalHeartRateBpm());
            row.setFetalHeartRateAt(at);
        }
        if (row.getCervicalDilationCm() == null && entry.getCervicalDilationCm() != null) {
            row.setCervicalDilationCm(entry.getCervicalDilationCm());
            row.setCervicalDilationAt(at);
        }
        if (row.getContractionsPerTenMinutes() == null && entry.getContractionsPerTenMinutes() != null) {
            row.setContractionsPerTenMinutes(entry.getContractionsPerTenMinutes());
            row.setContractionsAt(at);
        }
        if (row.getSystolicBpMmHg() == null && row.getDiastolicBpMmHg() == null
            && (entry.getSystolicBpMmHg() != null || entry.getDiastolicBpMmHg() != null)) {
            row.setSystolicBpMmHg(entry.getSystolicBpMmHg());
            row.setDiastolicBpMmHg(entry.getDiastolicBpMmHg());
            row.setBloodPressureAt(at);
        }
        if (row.getPulseBpm() == null && entry.getPulseBpm() != null) {
            row.setPulseBpm(entry.getPulseBpm());
            row.setPulseAt(at);
        }
        if (row.getTemperatureCelsius() == null && entry.getTemperatureCelsius() != null) {
            row.setTemperatureCelsius(entry.getTemperatureCelsius());
            row.setTemperatureAt(at);
        }
    }

    /** The standing alerts, each with the sentence the partograph shows for it (the reader's language). */
    private List<LabourBoardAlertResponse> standingAlerts(LaborEpisode episode, List<LaborPartographEntry> entries) {
        // The second stage counts from the first 10 cm charted. An episode continued from another hospital counts
        // from the labour's, which this read does not load: its second-stage alert keeps its stored sentence.
        LocalDateTime fullDilationAt = episode.getTransferredFrom() != null ? null : entries.stream()
            .filter(entry -> entry.getCervicalDilationCm() != null && entry.getObservationTime() != null
                && entry.getCervicalDilationCm() >= LaborAlertArgs.FULL_DILATION_CM)
            .map(LaborPartographEntry::getObservationTime).min(Comparator.naturalOrder()).orElse(null);
        List<LabourBoardAlertResponse> alerts = new ArrayList<>();
        for (LabourStandingAlerts.Standing standing : LabourStandingAlerts.of(entries)) {
            LaborPartographEntry entry = standing.entry();
            // The mapper keeps the entry's alert order: the sentence is read at the alert's own place.
            List<LaborAlertDTO> rendered = laborMapper
                .toEntryResponse(entry, episode.getActivePhaseStartAt(), fullDilationAt).getAlerts();
            int index = entry.getAlerts().indexOf(standing.alert());
            String message = index >= 0 && rendered != null && index < rendered.size()
                ? rendered.get(index).getMessage() : standing.alert().getMessage();
            alerts.add(LabourBoardAlertResponse.builder()
                .type(standing.alert().getType().name())
                .severity(standing.alert().getSeverity().name())
                .code(standing.alert().getCode())
                .message(message)
                .observedAt(entry.getObservationTime())
                .build());
        }
        return alerts;
    }
}
