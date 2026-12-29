package com.example.hms.repository;

import com.example.hms.model.labor.LaborPartographEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface LaborPartographEntryRepository extends JpaRepository<LaborPartographEntry, UUID> {

    List<LaborPartographEntry> findByEpisode_IdOrderByObservationTimeAsc(UUID episodeId);

    long countByEpisode_Id(UUID episodeId);

    /** Latest observation per already-authorized episode, in one query for the ward. */
    @Query("select e.episode.id, max(e.observationTime) from LaborPartographEntry e "
        + "where e.episode.id in :episodeIds group by e.episode.id")
    List<Object[]> latestObservations(@Param("episodeIds") List<UUID> episodeIds);

    /**
     * QA R101-03: when full dilatation (10 cm) was first observed on the episodes of one labour (the episode
     * and those it continues), the start of the second stage; null when it never was.
     */
    @Query("select min(e.observationTime) from LaborPartographEntry e "
        + "where e.episode.id in :episodeIds and e.cervicalDilationCm >= 10")
    java.time.LocalDateTime fullDilationFirstObservedAtIn(@Param("episodeIds") java.util.Collection<UUID> episodeIds);

    /**
     * The labour board: every entry of these episodes (already authorized: one hospital's active labours), oldest
     * first, with their alerts, in ONE query for the whole ward.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"alerts"})
    @Query("select e from LaborPartographEntry e where e.episode.id in :episodeIds "
        + "order by e.observationTime asc, e.createdAt asc")
    List<LaborPartographEntry> findBoardEntries(@Param("episodeIds") java.util.Collection<UUID> episodeIds);

    /** QA D605: the latest charted entry of an episode, to tell whether an urgent alert still stands. */
    java.util.Optional<LaborPartographEntry> findFirstByEpisode_IdOrderByObservationTimeDesc(UUID episodeId);

    /** Rex on #1140: the episode's first observation (a birth declared before her arrival precedes it). */
    java.util.Optional<LaborPartographEntry> findFirstByEpisode_IdOrderByObservationTimeAsc(UUID episodeId);

    /** QA D658: the episode's entries after the one that raised an alert, newest first. */
    List<LaborPartographEntry> findByEpisode_IdAndObservationTimeAfterOrderByObservationTimeDesc(
        UUID episodeId, java.time.LocalDateTime after);
}
