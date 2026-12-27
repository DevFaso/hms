package com.example.hms.repository;

import com.example.hms.model.ImagingStudyImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ImagingStudyImageRepository extends JpaRepository<ImagingStudyImage, UUID> {

    String VIEW_ORDER = " order by case when i.caption is null or trim(i.caption) = '' then 1 else 0 end, "
        + "lower(trim(i.caption)), i.createdAt, i.id";

    @Query("select i from ImagingStudyImage i where i.imagingOrder.id = :orderId" + VIEW_ORDER)
    List<ImagingStudyImage> findByImagingOrder_IdOrderByCreatedAtAsc(@Param("orderId") UUID imagingOrderId);

    long countByImagingOrder_Id(UUID imagingOrderId);

    /**
     * Per-order image counts for the chart's imaging rows and the record PDF: {orderId, count}.
     * QA D2468 / D2464 (r64): what the record shows, so neither a withdrawn image nor one on an
     * addendum still waiting for its signature (on a study already signed) is counted.
     */
    @Query("select i.imagingOrder.id, count(i) from ImagingStudyImage i left join i.imagingReport r "
        + "where i.imagingOrder.id in :orderIds and i.withdrawnAt is null "
        + "and (r is null or r.signedAt is not null or not exists ("
        + "select s.id from ImagingReport s where s.imagingOrder = i.imagingOrder and s.signedAt is not null)) "
        + "group by i.imagingOrder.id")
    List<Object[]> countByOrderIds(@Param("orderIds") Collection<UUID> orderIds);

    /*
     * r94: the worklist's visible-image counts, aggregated in the database: {orderId, count}.
     * Each query is one reader's rule of ImagingStudyImageService.readable(), applied to images
     * that are not withdrawn. "Released" is ImagingReport.isReleasedToPatient(): signed, and
     * neither cancelled nor in error. The caller binds at most WORKLIST_COUNT_CHUNK ids.
     */
    String WORKLIST_COUNT_BASE = "select i.imagingOrder.id, count(i) from ImagingStudyImage i "
        + "left join i.imagingReport r where i.imagingOrder.id in :orderIds and i.withdrawnAt is null ";
    String REPORT_RELEASED = "(r.signedAt is not null and (r.reportStatus is null or r.reportStatus not in ("
        + "com.example.hms.enums.ImagingReportStatus.CANCELLED, com.example.hms.enums.ImagingReportStatus.ERROR)))";
    String WORKLIST_COUNT_GROUP = " group by i.imagingOrder.id";

    /** The care team: every image that is not withdrawn. */
    @Query(WORKLIST_COUNT_BASE + WORKLIST_COUNT_GROUP)
    List<Object[]> countWorklistAll(@Param("orderIds") Collection<UUID> orderIds);

    /** A technician who performed the exam, or beside an administrative role: the study's images and released reports'. */
    @Query(WORKLIST_COUNT_BASE + "and (r is null or " + REPORT_RELEASED + ")" + WORKLIST_COUNT_GROUP)
    List<Object[]> countWorklistStudyOrReleasedReport(@Param("orderIds") Collection<UUID> orderIds);

    /** A technician who did not perform the exam: the study's own images only. */
    @Query(WORKLIST_COUNT_BASE + "and r is null" + WORKLIST_COUNT_GROUP)
    List<Object[]> countWorklistStudyOnly(@Param("orderIds") Collection<UUID> orderIds);

    /**
     * An administrator (or the patient): an image on a report once that report is released; an
     * image on the study once the study has a released report.
     */
    @Query(WORKLIST_COUNT_BASE + "and ((r is not null and " + REPORT_RELEASED + ") or (r is null and exists ("
        + "select s.id from ImagingReport s where s.imagingOrder = i.imagingOrder and s.signedAt is not null "
        + "and (s.reportStatus is null or s.reportStatus not in (com.example.hms.enums.ImagingReportStatus.CANCELLED, "
        + "com.example.hms.enums.ImagingReportStatus.ERROR)))))" + WORKLIST_COUNT_GROUP)
    List<Object[]> countWorklistReleased(@Param("orderIds") Collection<UUID> orderIds);

    /** D2342: the key images of several studies at once (the patient's imaging page). */
    @Query("select i from ImagingStudyImage i where i.imagingOrder.id in :orderIds" + VIEW_ORDER)
    List<ImagingStudyImage> findByImagingOrder_IdInOrderByCreatedAtAsc(@Param("orderIds") Collection<UUID> imagingOrderIds);
}
