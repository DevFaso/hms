package com.example.hms.repository;

import com.example.hms.enums.ProxyStatus;
import com.example.hms.model.PatientProxy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PatientProxyRepository extends JpaRepository<PatientProxy, UUID> {

    /** Proxies granted BY a patient (I granted others access to my data) */
    Page<PatientProxy> findByGrantorPatient_IdAndStatus(UUID grantorPatientId, ProxyStatus status, Pageable pageable);

    List<PatientProxy> findByGrantorPatient_IdAndStatus(UUID grantorPatientId, ProxyStatus status);

    /** QA D6405: a patient's grants in any of these states (the ended ones, for their history). */
    List<PatientProxy> findByGrantorPatient_IdAndStatusIn(UUID grantorPatientId,
                                                          java.util.Collection<ProxyStatus> statuses);

    /** Proxies granted TO a user (I can view someone else's data) */
    Page<PatientProxy> findByProxyUser_IdAndStatus(UUID proxyUserId, ProxyStatus status, Pageable pageable);

    List<PatientProxy> findByProxyUser_IdAndStatus(UUID proxyUserId, ProxyStatus status);

    /** Check for duplicate active proxy */
    Optional<PatientProxy> findByGrantorPatient_IdAndProxyUser_IdAndStatus(
            UUID grantorPatientId, UUID proxyUserId, ProxyStatus status);

    /** Delete all proxies granted BY a patient (used during patient deletion) */
    void deleteByGrantorPatient_Id(UUID grantorPatientId);

    /**
     * The account each of these family grants was given to, as {@code [grant id, user id]} pairs: what an
     * audit row about a grant is checked against before its text is read as naming that account.
     */
    @org.springframework.data.jpa.repository.Query(
        "select p.id, p.proxyUser.id from PatientProxy p where p.id in :ids")
    List<Object[]> findProxyUserIdsByIdIn(
        @org.springframework.data.repository.query.Param("ids") java.util.Collection<UUID> ids);
}
