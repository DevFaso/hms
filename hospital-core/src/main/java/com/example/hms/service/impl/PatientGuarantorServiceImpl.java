package com.example.hms.service.impl;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientGuarantor;
import com.example.hms.payload.dto.GuarantorRequestDTO;
import com.example.hms.payload.dto.GuarantorResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientGuarantorRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.service.PatientGuarantorService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Guarantor accounts (P3 #21). Deactivate-never-delete; at most one PRIMARY
 * guarantor per patient+hospital (setting a new primary demotes the old).
 * Linking guarantors onto invoices is a billing-workflow decision this
 * service deliberately does not make.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class PatientGuarantorServiceImpl implements PatientGuarantorService {


    private final PatientGuarantorRepository guarantorRepository;
    private final PatientRepository patientRepository;
    private final PatientChartAccess patientChartAccess;
    private final HospitalRepository hospitalRepository;

    @Override
    public GuarantorResponseDTO add(UUID patientId, UUID hospitalId, GuarantorRequestDTO request) {
        if (hospitalId == null) {
            throw new BusinessException("guarantor.hospital.required");
        }
        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
        if (!patient.isRegisteredInHospital(hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }

        // QA D4227 (r81): the same person is not added twice to the same patient here.
        requireNotDuplicate(patientId, hospitalId, null, request);
        boolean primary = Boolean.TRUE.equals(request.getPrimary());
        if (primary) {
            demoteExistingPrimary(patientId, hospitalId);
        }
        PatientGuarantor guarantor = PatientGuarantor.builder()
            .patient(patient)
            .hospital(hospital)
            .fullName(request.getFullName().trim())
            .relationship(request.getRelationship())
            .phone(request.getPhone())
            .email(request.getEmail())
            .address(request.getAddress())
            .primary(primary)
            .notes(request.getNotes())
            .build();
        PatientGuarantor saved = guarantorRepository.save(guarantor);
        keepOnePrimary(patientId, hospitalId, saved);
        return toDto(saved);
    }

    @Override
    public GuarantorResponseDTO update(UUID patientId, UUID guarantorId, UUID hospitalId,
                                       GuarantorRequestDTO request) {
        PatientGuarantor guarantor = loadScoped(patientId, guarantorId, hospitalId);
        requireNotDuplicate(patientId, guarantor.getHospital().getId(), guarantor.getId(), request);
        boolean wantsPrimary = Boolean.TRUE.equals(request.getPrimary());
        if (wantsPrimary && !guarantor.isPrimary()) {
            demoteExistingPrimary(patientId, guarantor.getHospital().getId());
        }
        guarantor.setFullName(request.getFullName().trim());
        guarantor.setRelationship(request.getRelationship());
        guarantor.setPhone(request.getPhone());
        guarantor.setEmail(request.getEmail());
        guarantor.setAddress(request.getAddress());
        if (request.getPrimary() != null) {
            guarantor.setPrimary(wantsPrimary);
        }
        guarantor.setNotes(request.getNotes());
        PatientGuarantor saved = guarantorRepository.save(guarantor);
        keepOnePrimary(patientId, guarantor.getHospital().getId(), saved);
        return toDto(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<GuarantorResponseDTO> list(UUID patientId, UUID hospitalId) {
        // 404-not-403 and cross-hospital safe — see PatientChartAccess.
        patientChartAccess.require(patientId, hospitalId);
        return guarantorRepository.findForPatient(patientId, hospitalId).stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    public GuarantorResponseDTO deactivate(UUID patientId, UUID guarantorId, UUID hospitalId,
                                           String reason, UUID actorUserId) {
        // QA D1247 (round 25): one click with an empty body deactivated a
        // guarantor; the reason is required (the shared cancellation rule).
        String kept = com.example.hms.service.support.CancelledOrders.requireReason(reason, "reason",
            "guarantor.deactivate.reasonRequired");
        PatientGuarantor guarantor = loadScoped(patientId, guarantorId, hospitalId);
        if (!guarantor.isActive()) {
            throw new BusinessException("guarantor.alreadyInactive");
        }
        guarantor.setActive(false);
        guarantor.setPrimary(false);
        guarantor.setDeactivationReason(kept.length() > 500 ? kept.substring(0, 500) : kept);
        guarantor.setDeactivatedAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
        guarantor.setDeactivatedByUserId(actorUserId);
        PatientGuarantor saved = guarantorRepository.save(guarantor);
        // QA D4227: the primary switched off, another active guarantor takes its place.
        keepOnePrimary(patientId, guarantor.getHospital() != null ? guarantor.getHospital().getId() : hospitalId,
            saved);
        return toDto(saved);
    }

    @Override
    public GuarantorResponseDTO reactivate(UUID patientId, UUID guarantorId, UUID hospitalId) {
        PatientGuarantor guarantor = loadScoped(patientId, guarantorId, hospitalId);
        if (guarantor.isActive()) {
            throw new BusinessException("guarantor.alreadyActive");
        }
        // Review of #1421 (F3): switched back on, it must not be the same person as a guarantor active meanwhile.
        requireNotDuplicate(patientId, guarantor.getHospital() != null ? guarantor.getHospital().getId() : hospitalId,
            guarantor.getId(), GuarantorRequestDTO.builder().fullName(guarantor.getFullName())
                .phone(guarantor.getPhone()).email(guarantor.getEmail()).build());
        guarantor.setActive(true);
        guarantor.setDeactivationReason(null);
        guarantor.setDeactivatedAt(null);
        guarantor.setDeactivatedByUserId(null);
        PatientGuarantor saved = guarantorRepository.save(guarantor);
        keepOnePrimary(patientId, guarantor.getHospital() != null ? guarantor.getHospital().getId() : hospitalId,
            saved);
        return toDto(saved);
    }

    private PatientGuarantor loadScoped(UUID patientId, UUID guarantorId, UUID hospitalId) {
        PatientGuarantor guarantor = guarantorRepository.findById(guarantorId)
            .filter(g -> g.getPatient() != null && Objects.equals(g.getPatient().getId(), patientId))
            .orElseThrow(() -> new ResourceNotFoundException("guarantor.notFound", guarantorId));
        if (hospitalId != null
            && (guarantor.getHospital() == null
                || !Objects.equals(guarantor.getHospital().getId(), hospitalId))) {
            throw new ResourceNotFoundException("guarantor.notFound", guarantorId);
        }
        return guarantor;
    }

    /**
     * QA D4227 (r81): an active guarantor of the same patient here with the same name (case and
     * spacing ignored) and the same phone or e-mail, or with neither on both rows, is the same person: refused.
     */
    private void requireNotDuplicate(UUID patientId, UUID hospitalId, UUID self, GuarantorRequestDTO request) {
        String name = normalised(request.getFullName());
        String phone = digits(request.getPhone());
        String email = normalised(request.getEmail());
        for (PatientGuarantor other : guarantorRepository.findByPatient_IdAndHospital_IdAndActiveTrue(patientId,
                hospitalId)) {
            if (Objects.equals(other.getId(), self) || !name.equals(normalised(other.getFullName()))) {
                continue;
            }
            String otherPhone = digits(other.getPhone());
            String otherEmail = normalised(other.getEmail());
            boolean samePhone = !phone.isEmpty() && phone.equals(otherPhone);
            boolean sameEmail = !email.isEmpty() && email.equals(otherEmail);
            boolean noContact = phone.isEmpty() && email.isEmpty() && otherPhone.isEmpty() && otherEmail.isEmpty();
            if (samePhone || sameEmail || noContact) {
                throw new FieldBusinessException("fullName", "guarantor.duplicate", other.getFullName());
            }
        }
    }

    private static String normalised(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    private static String digits(String phone) {
        return phone == null ? "" : phone.replaceAll("\\D", "");
    }

    /**
     * QA D4227 (r81): while a patient has an active guarantor here, exactly one is primary. When none is (the
     * primary was switched off, or the first one was added without the box ticked), the oldest active one becomes
     * primary.
     */
    private void keepOnePrimary(UUID patientId, UUID hospitalId, PatientGuarantor justSaved) {
        if (hospitalId == null || (justSaved.isActive() && justSaved.isPrimary())) {
            return;
        }
        List<PatientGuarantor> active = guarantorRepository.findByPatient_IdAndHospital_IdAndActiveTrue(patientId,
            hospitalId);
        if (active.isEmpty() || active.stream().anyMatch(PatientGuarantor::isPrimary)) {
            return;
        }
        PatientGuarantor oldest = active.stream()
            .min(java.util.Comparator.comparing(PatientGuarantor::getCreatedAt,
                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                .thenComparing(guarantor -> String.valueOf(guarantor.getId())))
            .orElseThrow();
        oldest.setPrimary(true);
        guarantorRepository.save(oldest);
    }

    private void demoteExistingPrimary(UUID patientId, UUID hospitalId) {
        guarantorRepository.findByPatient_IdAndHospital_IdAndActiveTrue(patientId, hospitalId).stream()
            .filter(PatientGuarantor::isPrimary)
            .forEach(existing -> {
                existing.setPrimary(false);
                guarantorRepository.save(existing);
            });
    }

    private GuarantorResponseDTO toDto(PatientGuarantor guarantor) {
        return GuarantorResponseDTO.builder()
            .id(guarantor.getId())
            .patientId(guarantor.getPatient() != null ? guarantor.getPatient().getId() : null)
            .hospitalId(guarantor.getHospital() != null ? guarantor.getHospital().getId() : null)
            .fullName(guarantor.getFullName())
            .relationship(guarantor.getRelationship())
            .phone(guarantor.getPhone())
            .email(guarantor.getEmail())
            .address(guarantor.getAddress())
            .primary(guarantor.isPrimary())
            .active(guarantor.isActive())
            .deactivationReason(guarantor.getDeactivationReason())
            .deactivatedAt(guarantor.getDeactivatedAt())
            .notes(guarantor.getNotes())
            .createdAt(guarantor.getCreatedAt())
            .updatedAt(guarantor.getUpdatedAt())
            .build();
    }
}
