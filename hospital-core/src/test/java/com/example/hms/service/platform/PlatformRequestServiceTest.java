package com.example.hms.service.platform;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.platform.PlatformRequest;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.platform.PlatformRequestRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D4704 (r82): a hospital administrator could not see the requests they sent to the platform.
 * Each request is now kept, listed to the sending hospital's administrators with how far the
 * platform got with it, and never to another hospital.
 */
@DisplayName("D4704: a hospital's requests to the platform are kept and followed")
class PlatformRequestServiceTest {

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID otherHospitalId = UUID.randomUUID();
    private final UUID me = UUID.randomUUID();
    private final UUID colleague = UUID.randomUUID();

    private PlatformInbox inbox;
    private PlatformRequestRepository requests;
    private InBasketItemRepository items;
    private PlatformRequestService service;

    @BeforeEach
    void setUp() {
        inbox = mock(PlatformInbox.class);
        HospitalRepository hospitals = mock(HospitalRepository.class);
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Clinique A");
        when(hospitals.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        UserRepository users = mock(UserRepository.class);
        User admin = new User();
        admin.setId(me);
        admin.setFirstName("Fatou");
        admin.setLastName("Sawadogo");
        when(users.findById(me)).thenReturn(Optional.of(admin));
        requests = PlatformInboxTest.keptRequests();
        items = mock(InBasketItemRepository.class);
        service = new PlatformRequestService(inbox, hospitals, users, requests, items);
        actAt(hospitalId);
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.clear();
    }

    private static void actAt(UUID hospital) {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .activeHospitalId(hospital).permittedHospitalIds(Set.of(hospital)).build());
    }

    private PlatformRequest kept(UUID id, UUID requester, String subject, LocalDateTime at) {
        PlatformRequest request = PlatformRequest.builder().hospitalId(hospitalId).requesterUserId(requester)
            .requesterName("Fatou Sawadogo").subject(subject).message("Texte").build();
        request.setId(id);
        request.setCreatedAt(at);
        return request;
    }

    private static InBasketItemRepository.ReferenceItemState copy(UUID reference, InBasketItemStatus status,
                                                                    LocalDateTime readAt, LocalDateTime ackAt) {
        return new InBasketItemRepository.ReferenceItemState() {
            @Override public UUID getReferenceId() { return reference; }
            @Override public InBasketItemStatus getStatus() { return status; }
            @Override public LocalDateTime getReadAt() { return readAt; }
            @Override public LocalDateTime getAcknowledgedAt() { return ackAt; }
        };
    }

    @Test
    @DisplayName("a request sent is kept with its hospital, its sender and the text as typed, under the id the inbox items carry")
    void aSentRequestIsKept() {
        UUID id = service.send(me, " Plan ", " Dix comptes de plus. ");

        ArgumentCaptor<PlatformRequest> saved = ArgumentCaptor.forClass(PlatformRequest.class);
        verify(requests).save(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo(id);
        assertThat(saved.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(saved.getValue().getRequesterUserId()).isEqualTo(me);
        assertThat(saved.getValue().getRequesterName()).isEqualTo("Fatou Sawadogo");
        assertThat(saved.getValue().getSubject()).isEqualTo("Plan");
        assertThat(saved.getValue().getMessage()).isEqualTo("Dix comptes de plus.");
        verify(inbox).hospitalRequest(eq(id), eq(hospitalId), eq("Clinique A"), eq("Fatou Sawadogo"),
            eq("Plan"), eq("Dix comptes de plus."));
    }

    @Test
    @DisplayName("the list is the acting hospital's, each request with its reference and how far the platform got")
    void theListShowsEachRequestsStatus() {
        LocalDateTime t0 = LocalDateTime.parse("2026-11-28T08:00:00");
        UUID sent = UUID.fromString("0a1b2c3d-0000-0000-0000-000000000001");
        UUID read = UUID.randomUUID();
        UUID handled = UUID.randomUUID();
        when(requests.findByHospitalIdOrderByCreatedAtDesc(eq(hospitalId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(kept(handled, colleague, "C", t0.plusHours(2)),
                kept(read, me, "B", t0.plusHours(1)), kept(sent, me, "A", t0)), PageRequest.of(0, 20), 3));
        when(items.findStatesForReferences(eq(PlatformInbox.PLATFORM_REQUEST), anyCollection())).thenReturn(List.of(
            copy(sent, InBasketItemStatus.UNREAD, null, null),
            copy(sent, InBasketItemStatus.UNREAD, null, null),
            copy(read, InBasketItemStatus.UNREAD, null, null),
            copy(read, InBasketItemStatus.READ, t0.plusHours(3), null),
            copy(handled, InBasketItemStatus.READ, t0.plusHours(4), null),
            copy(handled, InBasketItemStatus.ACKNOWLEDGED, t0.plusHours(5), t0.plusHours(6))));

        PlatformRequestService.SentRequestPage page = service.sentRequests(me, 0, 20);

        assertThat(page.total()).isEqualTo(3);
        assertThat(page.items()).extracting(PlatformRequestService.SentRequest::status).containsExactly(
            PlatformRequestService.Status.HANDLED, PlatformRequestService.Status.READ, PlatformRequestService.Status.SENT);
        assertThat(page.items().get(0).handledAt()).isEqualTo(t0.plusHours(6));
        assertThat(page.items().get(0).readAt()).isEqualTo(t0.plusHours(4));
        assertThat(page.items().get(0).sentByMe()).isFalse();
        assertThat(page.items().get(1).readAt()).isEqualTo(t0.plusHours(3));
        assertThat(page.items().get(1).sentByMe()).isTrue();
        assertThat(page.items().get(2).reference()).isEqualTo("0A1B2C3D");
        assertThat(page.items().get(2).readAt()).isNull();
    }

    @Test
    @DisplayName("a page is never larger than the limit")
    void thePageSizeIsCapped() {
        when(requests.findByHospitalIdOrderByCreatedAtDesc(eq(hospitalId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));
        service.sentRequests(me, 0, 10_000);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(requests).findByHospitalIdOrderByCreatedAtDesc(eq(hospitalId), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(PlatformRequestService.MAX_PAGE_SIZE);
    }

    @Test
    @DisplayName("another hospital's request is not found, and the lookup names the acting hospital")
    void anotherHospitalsRequestIsNotFound() {
        UUID theirs = UUID.randomUUID();
        when(requests.findByIdAndHospitalId(theirs, otherHospitalId))
            .thenReturn(Optional.of(kept(theirs, colleague, "Leur demande", LocalDateTime.now())));
        when(requests.findByIdAndHospitalId(theirs, hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sentRequest(me, theirs))
            .isInstanceOf(ResourceNotFoundException.class);

        actAt(otherHospitalId);
        assertThat(service.sentRequest(colleague, theirs).subject()).isEqualTo("Leur demande");
    }

    @Test
    @DisplayName("without an acting hospital nothing is listed")
    void noActingHospitalListsNothing() {
        HospitalContextHolder.clear();
        assertThatThrownBy(() -> service.sentRequests(me, 0, 20)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.sentRequest(me, UUID.randomUUID())).isInstanceOf(BusinessException.class);
    }
}
