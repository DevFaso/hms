package com.example.hms.service.maternity;

import com.example.hms.payload.dto.LabourEpisodeLink;
import com.example.hms.payload.dto.OpenStayRow;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Where a labour is now (review of #1800). A labour handed from hospital to hospital is a chain of episodes, each
 * continuing the one before ({@code transferredFrom}); the hospital at the end of the chain holds it. Two rules read
 * that one answer, so they cannot disagree:
 * <ul>
 *   <li>the open-stay rule: another hospital's open stay does not refuse an admission at the hospital that holds
 *       the labour she left that stay for, and only there ({@code OpenStayRule});</li>
 *   <li>the sending hospital's notice: its open stay is still to be closed for as long as she has not come back
 *       ({@code AdmissionService.getOpenStaysLeftInLabour}).</li>
 * </ul>
 * A stay was left in labour when the LATEST episode of the patient at the stay's hospital is one that went on to
 * another hospital, since the stay began. A later episode there (she came back by transfer, or a new labour began
 * there) is the latest one, so an old departure says nothing any more; a departure from before the stay never did.
 * Pure functions.
 */
public final class LabourWhereabouts {

    /**
     * @param holderHospitalId        the hospital that holds the labour now: the end of the chain
     * @param destinationHospitalName the hospital the stay's own hospital handed her to (the first link, the one it
     *                                already knows), not the holder further down the chain
     * @param leftAt                  when her episode at the stay's hospital closed
     * @param handedOver              a transfer with a handover; false when she arrived elsewhere without one
     */
    public record Departure(UUID holderHospitalId, String destinationHospitalName, LocalDateTime leftAt,
                            boolean handedOver) {
    }

    private LabourWhereabouts() {
    }

    /**
     * The departure in labour that leaves {@code stay} open behind her, or nothing when she has not left it in
     * labour, or has come back.
     *
     * @param episodes every labour episode of the stay's patient, at every hospital
     */
    public static Optional<Departure> departureOf(OpenStayRow stay, Collection<LabourEpisodeLink> episodes) {
        if (stay == null || stay.hospitalId() == null || stay.admittedAt() == null || episodes == null) {
            return Optional.empty();
        }
        Optional<LabourEpisodeLink> latestHere = episodes.stream()
            .filter(episode -> stay.patientId() == null || stay.patientId().equals(episode.patientId()))
            .filter(episode -> stay.hospitalId().equals(episode.hospitalId()))
            .max(LATEST);
        if (latestHere.isEmpty() || !latestHere.get().left() || latestHere.get().transferredAt() == null
                || latestHere.get().transferredAt().isBefore(stay.admittedAt())) {
            return Optional.empty();
        }
        LabourEpisodeLink departure = latestHere.get();
        UUID holder = holderOf(departure, episodes);
        if (holder == null || holder.equals(stay.hospitalId())) {
            return Optional.empty();
        }
        return Optional.of(new Departure(holder, departure.transferHospitalName(), departure.transferredAt(),
            departure.status() == com.example.hms.enums.LaborStatus.TRANSFERRED_OUT));
    }

    /**
     * The hospital at the end of the chain that starts at {@code from}: the hospital of the last episode that
     * continues it. A last episode that itself went on, with no continuation recorded, names its destination.
     */
    static UUID holderOf(LabourEpisodeLink from, Collection<LabourEpisodeLink> episodes) {
        LabourEpisodeLink current = from;
        Set<UUID> seen = new HashSet<>();
        while (seen.add(current.id())) {
            UUID id = current.id();
            Optional<LabourEpisodeLink> next = episodes.stream()
                .filter(episode -> id.equals(episode.transferredFromId()))
                .max(LATEST);
            if (next.isEmpty()) {
                break;
            }
            current = next.get();
        }
        return current.left() ? current.transferHospitalId() : current.hospitalId();
    }

    /**
     * The later episode: admitted later; of two admitted at the same time, the one that did not go on (she is
     * there), then the one that went on later.
     */
    private static final Comparator<LabourEpisodeLink> LATEST = Comparator
        .comparing(LabourEpisodeLink::admittedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(episode -> !episode.left())
        .thenComparing(LabourEpisodeLink::transferredAt, Comparator.nullsFirst(Comparator.naturalOrder()));
}
