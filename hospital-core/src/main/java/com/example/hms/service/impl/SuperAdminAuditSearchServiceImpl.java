package com.example.hms.service.impl;

import com.example.hms.utility.CsvCells;
import com.example.hms.mapper.AuditEventLogMapper;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.payload.dto.superadmin.AuditSearchFilter;
import com.example.hms.payload.dto.superadmin.AuditSearchPageDTO;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.service.SuperAdminAuditSearchService;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SuperAdminAuditSearchServiceImpl implements SuperAdminAuditSearchService {

    private static final String FIELD_EVENT_TIMESTAMP = "eventTimestamp";
    private static final String FIELD_HOSPITAL_ID = "hospitalId";

    private final AuditEventLogRepository auditEventLogRepository;
    private final AuditEventLogMapper mapper;
    private final com.example.hms.repository.HospitalRepository hospitals;

    private List<AuditEventLogResponseDTO> withHospitalNames(List<AuditEventLog> events,
                                                            List<AuditEventLogResponseDTO> rows) {
        var missing = events.stream().filter(event -> event.getHospitalId() != null
            && (event.getHospitalName() == null || event.getHospitalName().isBlank()))
            .map(AuditEventLog::getHospitalId).distinct().toList();
        if (!missing.isEmpty()) {
            var names = new java.util.HashMap<java.util.UUID, String>();
            hospitals.findAllById(missing).forEach(site -> names.put(site.getId(), site.getName()));
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                if (row.getHospitalName() == null || row.getHospitalName().isBlank()) {
                    row.setHospitalName(names.get(events.get(i).getHospitalId()));
                }
            }
        }
        return rows;
    }

    @Override
    public AuditSearchPageDTO search(AuditSearchFilter filter, Pageable pageable) {
        AuditSearchFilter effective = filter == null ? AuditSearchFilter.empty() : filter;
        Specification<AuditEventLog> spec = buildSpec(effective);

        Pageable sorted = ensureSorted(pageable);
        Page<AuditEventLog> page = auditEventLogRepository.findAll(spec, sorted);

        // PR #228 review — use the lite mapper variant: it skips the
        // per-row PatientRepository.findById lookup that the standard toDto
        // performs for PATIENT events, which would be a textbook N+1 across
        // a paged search result.
        List<AuditEventLogResponseDTO> content = withHospitalNames(page.getContent(), mapper.toDtosLite(page.getContent()));

        return AuditSearchPageDTO.builder()
            .content(content)
            .pageNumber(page.getNumber())
            .pageSize(page.getSize())
            .totalElements(page.getTotalElements())
            .totalPages(page.getTotalPages())
            .build();
    }

    @Override
    public byte[] exportCsv(AuditSearchFilter filter, int maxRows) {
        AuditSearchFilter effective = filter == null ? AuditSearchFilter.empty() : filter;
        Specification<AuditEventLog> spec = buildSpec(effective);
        // Cap the result so a wide-open filter cannot OOM the JVM. The
        // controller passes a sane ceiling; we re-clamp here as defence
        // in depth so a future caller can't bypass it by passing
        // Integer.MAX_VALUE.
        int safeMax = Math.clamp(maxRows, 1, 50_000);
        Pageable bounded = PageRequest.of(
            0, safeMax, Sort.by(Sort.Direction.DESC, FIELD_EVENT_TIMESTAMP));

        List<AuditEventLog> rows = auditEventLogRepository.findAll(spec, bounded).getContent();

        StringBuilder out = new StringBuilder(rows.size() * 256);
        appendCsvHeader(out);
        // One name lookup for the whole export, not one per row.
        for (AuditEventLogResponseDTO dto : withHospitalNames(rows, mapper.toCsvRows(rows))) {
            appendCsvRow(out, dto);
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void appendCsvHeader(StringBuilder out) {
        out.append("eventTimestamp,eventType,userName,roleName,hospitalName,")
           .append("entityType,resourceId,resourceName,status,impersonatorUsername\n");
    }

    private void appendCsvRow(StringBuilder out, AuditEventLogResponseDTO dto) {
        out.append(csvField(dto.getEventTimestamp() == null ? "" : dto.getEventTimestamp().toString())).append(',')
           .append(csvField(dto.getEventType())).append(',')
           .append(csvField(dto.getUserName())).append(',')
           .append(csvField(dto.getRoleName())).append(',')
           .append(csvField(dto.getHospitalName())).append(',')
           .append(csvField(dto.getEntityType())).append(',')
           .append(csvField(dto.getResourceId())).append(',')
           .append(csvField(dto.getResourceName())).append(',')
           .append(csvField(dto.getStatus())).append(',')
           .append(csvField(dto.getImpersonatorUsername())).append('\n');
    }

    /**
     * Minimal RFC 4180-style escape: any field that contains a quote,
     * comma, CR, or LF is wrapped in double-quotes with embedded
     * quotes doubled. Plain fields pass through unwrapped.
     */
    private String csvField(String raw) {
        if (raw == null) {
            return "";
        }
        // A user, resource or hospital name a spreadsheet would run as a formula: the one shared rule.
        String value = CsvCells.safe(raw);
        boolean needsQuote = value.indexOf('"') >= 0
            || value.indexOf(',') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
        if (!needsQuote) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private Pageable ensureSorted(Pageable pageable) {
        if (pageable.getSort().isUnsorted()) {
            return PageRequest.of(
                pageable.getPageNumber(),
                pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, FIELD_EVENT_TIMESTAMP));
        }
        return pageable;
    }

    /**
     * PR #228 SonarCloud review — the lambda body now delegates to small
     * per-filter helpers so the cognitive complexity of the spec builder
     * itself stays under the 15-branch ceiling.
     */
    private Specification<AuditEventLog> buildSpec(AuditSearchFilter f) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            addUserPredicates(predicates, root, cb, f);
            addEventPredicates(predicates, root, cb, f);
            addHospitalAndOrgPredicates(predicates, root, query, cb, f);
            addTargetPredicates(predicates, root, cb, f);
            addDatePredicates(predicates, root, cb, f);
            // distinct() was applied unconditionally before — every join here
            // is many-to-one so AuditEventLog rows can't duplicate. Removed
            // (PR #228 review).
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private void addUserPredicates(
        List<Predicate> predicates, Root<AuditEventLog> root, CriteriaBuilder cb, AuditSearchFilter f
    ) {
        if (f.userId() != null) {
            predicates.add(cb.equal(root.get("user").get("id"), f.userId()));
        }
        if (f.userNameLike() != null && !f.userNameLike().isBlank()) {
            // The row's userName is a display snapshot ("Awa Traoré"), so a
            // search for the sign-in name found nothing (D119): match the
            // actor's username too, through the (nullable) user link.
            String pattern = "%" + f.userNameLike().trim().toLowerCase(Locale.ROOT) + "%";
            Join<AuditEventLog, User> actor = root.join("user", JoinType.LEFT);
            predicates.add(cb.or(
                cb.like(cb.lower(root.get("userName")), pattern),
                cb.like(cb.lower(actor.get("username")), pattern)));
        }
        if (f.impersonatorUserId() != null) {
            predicates.add(cb.equal(root.get("impersonatorUserId"), f.impersonatorUserId()));
        }
    }

    private void addEventPredicates(
        List<Predicate> predicates, Root<AuditEventLog> root, CriteriaBuilder cb, AuditSearchFilter f
    ) {
        if (f.eventTypes() != null && !f.eventTypes().isEmpty()) {
            predicates.add(root.get("displayEventType").in(f.eventTypes()));
        }
        if (f.status() != null) {
            predicates.add(cb.equal(root.get("status"), f.status()));
        }
        if (f.excludeRoutineSuccesses()) {
            // Filter before paging/counting. Failures (including failed reads and refreshes)
            // remain visible, as do every other event type and rows with unknown status.
            Predicate routine = root.get("eventType").in(
                com.example.hms.enums.AuditEventType.DATA_ACCESS,
                com.example.hms.enums.AuditEventType.TOKEN_REFRESH);
            predicates.add(cb.or(cb.isNull(root.get("status")), cb.isNull(root.get("eventType")),
                cb.not(cb.and(cb.equal(root.get("status"), com.example.hms.enums.AuditStatus.SUCCESS), routine))));
        }
    }

    /**
     * Single assignment+hospital join chain shared across the hospital,
     * organization, and tenantRegion filters (PR #228 review — was
     * creating redundant join paths). MVP-9b reuses the same chain by
     * walking one extra hop into hospital.organization.region.
     */
    private void addHospitalAndOrgPredicates(
        List<Predicate> predicates, Root<AuditEventLog> root, CriteriaQuery<?> query, CriteriaBuilder cb,
        AuditSearchFilter f
    ) {
        if (!f.needsHospitalOrOrgJoin()) {
            return;
        }
        Join<?, ?> hospitalJoin = root.join("assignment", JoinType.LEFT)
            .join("hospital", JoinType.LEFT);
        // QA D786: a SYSTEM row has no assignment; it carries its hospital in
        // its own hospitalId, so each filter also matches through that.
        if (f.hospitalId() != null) {
            predicates.add(cb.or(
                cb.equal(hospitalJoin.get("id"), f.hospitalId()),
                cb.equal(root.get(FIELD_HOSPITAL_ID), f.hospitalId())));
        }
        // Both organizationId and tenantRegion live on hospital.organization,
        // so share the join even when only one of the two is set.
        if (f.organizationId() != null || f.tenantRegion() != null) {
            Join<?, ?> orgJoin = hospitalJoin.join("organization", JoinType.LEFT);
            if (f.organizationId() != null) {
                predicates.add(orSystemRowOf(cb.equal(orgJoin.get("id"), f.organizationId()),
                    root, query, cb, "id", f.organizationId()));
            }
            if (f.tenantRegion() != null) {
                // MVP-9b — region is an enum mapped EnumType.STRING; equality
                // works directly without any case folding.
                predicates.add(orSystemRowOf(cb.equal(orgJoin.get("region"), f.tenantRegion()),
                    root, query, cb, "region", f.tenantRegion()));
            }
        }
    }

    /**
     * {@code anchored}, or a SYSTEM row whose own hospitalId is a hospital of
     * an organization whose {@code orgField} equals {@code value} (QA D786).
     */
    private static Predicate orSystemRowOf(Predicate anchored, Root<AuditEventLog> root, CriteriaQuery<?> query,
                                           CriteriaBuilder cb, String orgField, Object value) {
        if (query == null) {
            return anchored;
        }
        Subquery<UUID> ids = query.subquery(UUID.class);
        Root<Hospital> hospital = ids.from(Hospital.class);
        ids.select(hospital.get("id"))
            .where(cb.equal(hospital.get("organization").get(orgField), value));
        return cb.or(anchored, root.get(FIELD_HOSPITAL_ID).in(ids));
    }

    private void addTargetPredicates(
        List<Predicate> predicates, Root<AuditEventLog> root, CriteriaBuilder cb, AuditSearchFilter f
    ) {
        if (f.entityType() != null && !f.entityType().isBlank()) {
            predicates.add(cb.equal(
                cb.lower(root.get("entityType")),
                f.entityType().toLowerCase()));
        }
        if (f.resourceId() != null && !f.resourceId().isBlank()) {
            predicates.add(cb.equal(root.get("resourceId"), f.resourceId()));
        }
    }

    private void addDatePredicates(
        List<Predicate> predicates, Root<AuditEventLog> root, CriteriaBuilder cb, AuditSearchFilter f
    ) {
        if (f.fromDate() != null) {
            predicates.add(cb.greaterThanOrEqualTo(root.get(FIELD_EVENT_TIMESTAMP), f.fromDate()));
        }
        if (f.toDate() != null) {
            predicates.add(cb.lessThanOrEqualTo(root.get(FIELD_EVENT_TIMESTAMP), f.toDate()));
        }
    }
}
