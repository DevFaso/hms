package com.example.hms.repository;

import com.example.hms.model.OfflineCaptureKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OfflineCaptureKeyRepository extends JpaRepository<OfflineCaptureKey, UUID> {

    Optional<OfflineCaptureKey> findByUserId(UUID userId);
}
