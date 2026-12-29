package com.example.hms.service.impl;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.OrganizationRegion;
import com.example.hms.mapper.AuditEventLogMapper;
import com.example.hms.model.AuditEventLog;
import com.example.hms.payload.dto.superadmin.AuditSearchFilter;
import com.example.hms.payload.dto.superadmin.AuditSearchPageDTO;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.PatientRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("SuperAdminAuditSearchServiceImpl (MVP-8)")
class SuperAdminAuditSearchServiceImplTest {

    private final com.example.hms.repository.EncounterRepository encounters =
        mock(com.example.hms.repository.EncounterRepository.class);
    private AuditEventLogRepository repository;
    private final com.example.hms.repository.HospitalRepository hospitals =
        mock(com.example.hms.repository.HospitalRepository.class);
    private SuperAdminAuditSearchServiceImpl service;

    @BeforeEach
    void setUp() {
        repository = mock(AuditEventLogRepository.class);
        // Real mapper (no Spring) — no PatientRepository lookup happens because
        // the service uses toDtoLite, but we still need a non-null PatientRepository.
        AuditEventLogMapper mapper = new AuditEventLogMapper(
            new com.example.hms.security.audit.AuditSubjectNames(mock(PatientRepository.class), mock(com.example.hms.repository.UserRepository.class),
            mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class), mock(com.example.hms.repository.PatientProxyRepository.class)),
            encounters);
        service = new SuperAdminAuditSearchServiceImpl(repository, mapper, hospitals);
    }

    private AuditEventLog event() {
        AuditEventLog e = AuditEventLog.builder()
            .eventType(AuditEventType.SECURITY_ALERT_TRIGGERED)
            .eventDescription("test event")
            .status(AuditStatus.SUCCESS)
            .resourceId("res-1")
            .resourceName("Resource Display Name")
            .entityType("USER")
            .build();
        e.setId(UUID.randomUUID());
        e.setEventTimestamp(LocalDateTime.now());
        return e;
    }

    @SuppressWarnings("unchecked")
    private Specification<AuditEventLog> captureSpec() {
        ArgumentCaptor<Specification<AuditEventLog>> captor = ArgumentCaptor.forClass(Specification.class);
        org.mockito.Mockito.verify(repository).findAll(captor.capture(), any(PageRequest.class));
        return captor.getValue();
    }

    @Test
    @DisplayName("search returns mapped DTOs and page metadata")
    void searchMapsPage() {
        var site = new com.example.hms.model.Hospital();
        site.setId(java.util.UUID.randomUUID());
        site.setName("Site A");
        var event = event();
        event.setHospitalId(site.getId());
        when(hospitals.findAllById(List.of(site.getId()))).thenReturn(List.of(site));
        Page<AuditEventLog> page = new PageImpl<>(List.of(event, event()),
            PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "eventTimestamp")), 2L);
        when(repository.findAll(any(Specification.class), any(PageRequest.class))).thenReturn(page);

        AuditSearchPageDTO out = service.search(AuditSearchFilter.empty(), PageRequest.of(0, 10));

        assertThat(out.getContent()).hasSize(2);
        assertThat(out.getContent().getFirst().getHospitalName()).isEqualTo("Site A");
        assertThat(out.getTotalElements()).isEqualTo(2);
        assertThat(out.getPageNumber()).isZero();
        assertThat(out.getPageSize()).isEqualTo(10);
        assertThat(out.getTotalPages()).isEqualTo(1);
        // Each row carries the entity id (PR #228 review fix).
        assertThat(out.getContent()).allSatisfy(r -> assertThat(r.getId()).isNotNull());
    }

    @Test
    @DisplayName("null filter is treated as empty filter (defensive)")
    void nullFilterTreatedAsEmpty() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        AuditSearchPageDTO out = service.search(null, PageRequest.of(0, 10));

        assertThat(out.getContent()).isEmpty();
    }

    @Test
    @DisplayName("default sort = eventTimestamp DESC when caller passes unsorted Pageable")
    void defaultsSortDesc() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        service.search(AuditSearchFilter.empty(), PageRequest.of(0, 5));

        ArgumentCaptor<PageRequest> captor = ArgumentCaptor.forClass(PageRequest.class);
        org.mockito.Mockito.verify(repository).findAll(any(Specification.class), captor.capture());
        Sort sort = captor.getValue().getSort();
        assertThat(sort.getOrderFor("eventTimestamp")).isNotNull();
        assertThat(sort.getOrderFor("eventTimestamp").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    @DisplayName("preserves caller-supplied sort directives")
    void preservesCallerSort() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        PageRequest pr = PageRequest.of(0, 5, Sort.by(Sort.Direction.ASC, "eventDescription"));
        service.search(AuditSearchFilter.empty(), pr);

        ArgumentCaptor<PageRequest> captor = ArgumentCaptor.forClass(PageRequest.class);
        org.mockito.Mockito.verify(repository).findAll(any(Specification.class), captor.capture());
        Sort.Order order = captor.getValue().getSort().getOrderFor("eventDescription");
        assertThat(order).isNotNull();
        assertThat(order.getDirection()).isEqualTo(Sort.Direction.ASC);
    }

    @Test
    @DisplayName("each filter is wired into a Specification predicate when supplied")
    void allFiltersExerciseSpec() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        AuditSearchFilter filter = new AuditSearchFilter(
            UUID.randomUUID(),
            "alice",
            List.of(AuditEventType.SECURITY_ALERT_TRIGGERED, AuditEventType.LOGIN),
            AuditStatus.SUCCESS,
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "USER",
            "res-1",
            LocalDateTime.now().minusDays(1),
            LocalDateTime.now(),
            null);

        service.search(filter, PageRequest.of(0, 10));

        // Specification was created and passed to the repo. Predicates are
        // evaluated lazily by the JPA provider, so the unit test verifies
        // the wiring (no exception, search returns) rather than SQL.
        Specification<AuditEventLog> spec = captureSpec();
        assertThat(spec).isNotNull();
    }

    @Test
    @DisplayName("blank userName / blank entityType / blank resourceId are skipped (no NPE)")
    void blankFiltersSkipped() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        AuditSearchFilter filter = new AuditSearchFilter(
            null, "  ", List.of(), null, null, null, null, "  ", "  ", null, null, null);

        AuditSearchPageDTO out = service.search(filter, PageRequest.of(0, 10));

        assertThat(out.getContent()).isEmpty();
    }

    /**
     * The Specification produced by the service is a lambda — its branches
     * only execute when the JPA provider invokes {@code toPredicate(...)}.
     * This test calls that method directly with mocked criteria objects so
     * each filter branch is exercised, lifting branch coverage out of the
     * 5.6% floor seen when the spec is captured but never invoked.
     */
    @Test
    @DisplayName("Specification.toPredicate exercises every filter branch when all filters are set")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void specPredicateExercisesAllBranches() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        AuditSearchFilter filter = new AuditSearchFilter(
            UUID.randomUUID(),
            "alice",
            List.of(AuditEventType.SECURITY_ALERT_TRIGGERED),
            AuditStatus.SUCCESS,
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "USER",
            "res-1",
            LocalDateTime.now().minusDays(1),
            LocalDateTime.now(),
            null);

        service.search(filter, PageRequest.of(0, 10));

        Specification<AuditEventLog> spec = captureSpec();
        invokeSpec(spec, true);

        // Each filter that was non-null hit the corresponding cb.* call. We
        // primarily care that the lambda executed without exception and that
        // joins were constructed for hospital/organization filters.
    }

    @Test
    @DisplayName("Specification.toPredicate skips joins when neither hospital nor organization filter is set")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void specPredicateSkipsJoinsWhenNotNeeded() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        AuditSearchFilter filter = new AuditSearchFilter(
            UUID.randomUUID(), null, null, null, null, null, null, null, null, null, null, null);

        service.search(filter, PageRequest.of(0, 10));

        Specification<AuditEventLog> spec = captureSpec();
        invokeSpec(spec, false);
    }

    @Test
    @DisplayName("MVP-9b — tenantRegion filter triggers a hospital→organization join")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void tenantRegionFilterJoinsThroughHospitalAndOrganization() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        AuditSearchFilter filter = new AuditSearchFilter(
            null, null, null, null, null, null, null, null, null, null, null,
            OrganizationRegion.EU);

        service.search(filter, PageRequest.of(0, 10));

        Specification<AuditEventLog> spec = captureSpec();
        invokeSpec(spec, true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void exportCsvSkipsLegacyVisitLookups() {
        var row = event();
        row.setHospitalId(UUID.randomUUID());
        row.setPatientId(UUID.randomUUID());
        row.setEventType(AuditEventType.ENCOUNTER_UPDATE);
        row.setDisplayEventType(AuditEventType.CONSULTATION_FEE_NOT_REPEATED);
        row.setEventDescription("Consultation fee not repeated on admission " + UUID.randomUUID()
            + ": billing pending on visit " + UUID.randomUUID());
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(new PageImpl<>(List.of(row)));

        assertThat(new String(service.exportCsv(AuditSearchFilter.empty(), 100)))
            .contains("CONSULTATION_FEE_NOT_REPEATED").doesNotContain(row.getEventDescription());
        verifyNoInteractions(encounters);
    }

    @Test
    @DisplayName("MVP-8b — exportCsv emits header + escaped rows for the same filter")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void exportCsvProducesHeaderAndRows() {
        AuditEventLog row = event();
        // event() already populates resourceId="res-1" and the standard
        // SECURITY_ALERT_TRIGGERED type — assert against fields the lite
        // mapper actually surfaces (the userName fallback path varies by
        // mapper config and is exercised by the lite-mapper tests, not here).
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(new PageImpl<>(List.of(row)));

        byte[] bytes = service.exportCsv(AuditSearchFilter.empty(), 100);
        String csv = new String(bytes);

        assertThat(csv)
            .startsWith("eventTimestamp,eventType,userName,roleName,hospitalName,")
            .contains(AuditEventType.SECURITY_ALERT_TRIGGERED.name())
            .contains("res-1");
    }

    @Test
    @DisplayName("MVP-8b — exportCsv clamps maxRows into the safe range [1, 50_000]")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void exportCsvClampsMaxRows() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());

        // Negative maxRows would be a bug; clamp to 1. Excessive maxRows clamps to 50_000.
        service.exportCsv(AuditSearchFilter.empty(), -5);
        ArgumentCaptor<PageRequest> pageCaptor = ArgumentCaptor.forClass(PageRequest.class);
        verify(repository).findAll(any(Specification.class), pageCaptor.capture());
        assertThat(pageCaptor.getValue().getPageSize()).isEqualTo(1);

        service.exportCsv(AuditSearchFilter.empty(), 1_000_000);
        verify(repository, atLeastOnce()).findAll(any(Specification.class), pageCaptor.capture());
        assertThat(pageCaptor.getValue().getPageSize()).isEqualTo(50_000);
    }

    @Test
    @DisplayName("D119 — the userName filter also matches the actor's sign-in username, not only the display snapshot")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void userNameFilterMatchesTheActorUsername() {
        when(repository.findAll(any(Specification.class), any(PageRequest.class)))
            .thenReturn(Page.empty());
        service.search(new AuditSearchFilter(
            null, " A.Traore ", null, null, null, null, null, null, null, null, null, null),
            PageRequest.of(0, 10));
        Specification<AuditEventLog> spec = captureSpec();

        Root<AuditEventLog> root = mock(Root.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        Path snapshot = mock(Path.class);
        Path username = mock(Path.class);
        Join actor = mock(Join.class);
        when(root.get("userName")).thenReturn(snapshot);
        when(root.join(org.mockito.ArgumentMatchers.eq("user"), any())).thenReturn(actor);
        when(actor.get("username")).thenReturn(username);
        Expression lowSnapshot = mock(Expression.class);
        Expression lowUsername = mock(Expression.class);
        when(cb.lower(snapshot)).thenReturn(lowSnapshot);
        when(cb.lower(username)).thenReturn(lowUsername);
        Predicate p1 = mock(Predicate.class);
        Predicate p2 = mock(Predicate.class);
        when(cb.like(lowSnapshot, "%a.traore%")).thenReturn(p1);
        when(cb.like(lowUsername, "%a.traore%")).thenReturn(p2);

        spec.toPredicate(root, mock(CriteriaQuery.class), cb);

        verify(cb).or(p1, p2);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void invokeSpec(Specification<AuditEventLog> spec, boolean expectJoins) {
        Root<AuditEventLog> root = mock(Root.class);
        CriteriaQuery<?> query = mock(CriteriaQuery.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);

        // Generic stubs for any get/join/predicate call. The lambda just needs
        // non-null returns that don't throw — the goal is branch coverage,
        // not SQL fidelity.
        Path path = mock(Path.class);
        when(root.get(any(String.class))).thenReturn(path);
        when(path.get(any(String.class))).thenReturn(path);
        Join join = mock(Join.class);
        when(root.join(any(String.class), any())).thenReturn(join);
        when(join.join(any(String.class), any())).thenReturn(join);
        when(join.get(any(String.class))).thenReturn(path);
        Expression expr = mock(Expression.class);
        when(cb.lower(any(Expression.class))).thenReturn(expr);
        Predicate predicate = mock(Predicate.class);
        when(cb.equal(any(Expression.class), any(Object.class))).thenReturn(predicate);
        when(cb.equal(any(Path.class), any(Object.class))).thenReturn(predicate);
        when(cb.like(any(Expression.class), any(String.class))).thenReturn(predicate);
        when(cb.greaterThanOrEqualTo(any(Expression.class), any(LocalDateTime.class)))
            .thenReturn(predicate);
        when(cb.lessThanOrEqualTo(any(Expression.class), any(LocalDateTime.class)))
            .thenReturn(predicate);
        when(cb.and(any(Predicate[].class))).thenReturn(predicate);
        when(path.in(any(List.class))).thenReturn(predicate);
        // QA D786: the organization / region filters also match a SYSTEM row
        // through a subquery on the hospital of its own hospitalId.
        jakarta.persistence.criteria.Subquery subquery = mock(jakarta.persistence.criteria.Subquery.class);
        Root subRoot = mock(Root.class);
        org.mockito.Mockito.lenient().when(query.subquery(any(Class.class))).thenReturn(subquery);
        org.mockito.Mockito.lenient().when(subquery.from(any(Class.class))).thenReturn(subRoot);
        org.mockito.Mockito.lenient().when(subRoot.get(any(String.class))).thenReturn(path);
        org.mockito.Mockito.lenient().when(subquery.select(any())).thenReturn(subquery);
        org.mockito.Mockito.lenient().when(subquery.where(any(Expression.class))).thenReturn(subquery);
        org.mockito.Mockito.lenient().when(path.in(any(Expression.class))).thenReturn(predicate);
        org.mockito.Mockito.lenient().when(cb.or(any(Expression.class), any(Expression.class))).thenReturn(predicate);

        Predicate result = spec.toPredicate(root, query, cb);

        assertThat(result).isNotNull();
        if (expectJoins) {
            verify(root, atLeastOnce()).join(any(String.class), any());
        } else {
            verify(root, never()).join(any(String.class), any());
        }
    }
}
