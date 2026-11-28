package com.example.hms.repository.platform;

import com.example.hms.model.platform.PlatformRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/** QA D4704: a hospital's requests to the platform. Every read names the hospital. */
public interface PlatformRequestRepository extends JpaRepository<PlatformRequest, UUID> {

    Page<PlatformRequest> findByHospitalIdOrderByCreatedAtDesc(UUID hospitalId, Pageable pageable);

    Optional<PlatformRequest> findByIdAndHospitalId(UUID id, UUID hospitalId);
}
