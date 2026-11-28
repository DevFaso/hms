package com.example.hms.service.platform;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.RequiredFields;
import com.example.hms.model.Hospital;
import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.User;
import com.example.hms.model.platform.PlatformRequest;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.platform.PlatformRequestRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * QA D4308: a hospital administrator writes to the platform. The request is
 * filed in every platform administrator's inbox, with the hospital it comes
 * from and who sent it; nothing is sent by SMS or e-mail.
 *
 * <p>QA D4704 (r82): the request is also kept ({@link PlatformRequest}, V470)
 * so the hospital's administrators can list what was sent and follow it. Every
 * administrator of the sending hospital sees the hospital's requests, not only
 * their sender: a request speaks for the hospital, and a colleague must be able
 * to follow it up while the sender is away. Each request's status is read from
 * the platform administrators' copies of it: handled once one of them
 * acknowledged it, read once one opened it, otherwise sent.
 *
 * <p>Each administrator may send {@value #MAX_REQUESTS_PER_HOUR} requests an
 * hour, and the same request sent again within {@link #DUPLICATE_WINDOW}
 * (a second press, a retry) answers the first one's reference and files
 * nothing. Both are kept in memory per instance, like the sign-in buckets.
 */
@Service
@RequiredArgsConstructor
public class PlatformRequestService {

    public static final int MAX_SUBJECT_LENGTH = 120;
    public static final int MAX_MESSAGE_LENGTH = 2000;
    public static final int MAX_REQUESTS_PER_HOUR = 10;
    public static final Duration DUPLICATE_WINDOW = Duration.ofMinutes(10);
    private static final Duration RATE_WINDOW = Duration.ofHours(1);

    private final PlatformInbox platformInbox;
    private final HospitalRepository hospitalRepository;
    private final UserRepository userRepository;
    private final PlatformRequestRepository requestRepository;
    private final InBasketItemRepository inBasketItemRepository;

    /** The requests each administrator filed in the last hour, oldest first. */
    private final Map<UUID, Deque<Sent>> sentByRequester = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    private record Sent(Instant at, UUID hospitalId, String subject, String message, UUID id) { }

    /** For tests: the clock the hourly limit and the duplicate window read. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** QA D4704: how far the platform got with a request. */
    public enum Status {
        /** Filed in the platform administrators' inbox; nobody opened it yet. */
        SENT,
        /** A platform administrator opened it. */
        READ,
        /** A platform administrator acknowledged it as handled. */
        HANDLED
    }

    /** QA D4704: a request as its hospital's administrators see it. */
    public record SentRequest(UUID id, String reference, String subject, String message, String requesterName,
                              boolean sentByMe, LocalDateTime sentAt, Status status, LocalDateTime readAt,
                              LocalDateTime handledAt) { }

    /** A page of the acting hospital's requests, the newest first. */
    public record SentRequestPage(List<SentRequest> items, long total, int page, int size) { }

    public static final int MAX_PAGE_SIZE = 50;

    /** Files the request and answers its reference. */
    @Transactional
    public UUID send(UUID requesterId, String subject, String message) {
        String cleanSubject = subject == null ? "" : subject.trim();
        String cleanMessage = message == null ? "" : message.trim();
        RequiredFields.check()
            .require(!cleanSubject.isEmpty(), "subject", "platformRequest.subject.required")
            .require(!cleanMessage.isEmpty(), "message", "platformRequest.message.required")
            .orThrow();
        if (cleanSubject.length() > MAX_SUBJECT_LENGTH) {
            throw new FieldBusinessException("subject", "platformRequest.subject.tooLong",
                MAX_SUBJECT_LENGTH, cleanSubject.length());
        }
        if (cleanMessage.length() > MAX_MESSAGE_LENGTH) {
            throw new FieldBusinessException("message", "platformRequest.message.tooLong",
                MAX_MESSAGE_LENGTH, cleanMessage.length());
        }
        UUID hospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        Hospital hospital = hospitalId == null ? null : hospitalRepository.findClinicalById(hospitalId).orElse(null);
        if (hospital == null) {
            // A request comes from one hospital: the one the administrator is working at.
            throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
        }
        Deque<Sent> sent = sentByRequester.computeIfAbsent(requesterId, id -> new ArrayDeque<>());
        // One request at a time per administrator: a double press waits for the first and is answered by it.
        synchronized (sent) {
            Instant now = clock.instant();
            sent.removeIf(s -> !s.at().isAfter(now.minus(RATE_WINDOW)));
            for (Sent earlier : sent) {
                if (earlier.at().isAfter(now.minus(DUPLICATE_WINDOW))
                        && Objects.equals(earlier.hospitalId(), hospital.getId())
                        && earlier.subject().equals(cleanSubject) && earlier.message().equals(cleanMessage)) {
                    return earlier.id();
                }
            }
            if (sent.size() >= MAX_REQUESTS_PER_HOUR) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "platformRequest.tooMany");
            }
            String requester = userRepository.findById(requesterId).map(PlatformRequestService::nameOf).orElse(null);
            // Kept first, so the items carry its id; if no item can be filed the refusal rolls it back.
            PlatformRequest kept = requestRepository.save(PlatformRequest.builder()
                .hospitalId(hospital.getId()).requesterUserId(requesterId).requesterName(requester)
                .subject(cleanSubject).message(cleanMessage).build());
            UUID requestId = kept.getId();
            platformInbox.hospitalRequest(requestId, hospital.getId(), hospital.getName(), requester,
                cleanSubject, cleanMessage);
            sent.addLast(new Sent(now, hospital.getId(), cleanSubject, cleanMessage, requestId));
            return requestId;
        }
    }

    /**
     * QA D4704: the acting hospital's requests, the newest first. Only the hospital the
     * administrator is working at: a request of another hospital is never listed.
     */
    @Transactional(readOnly = true)
    public SentRequestPage sentRequests(UUID callerId, int page, int size) {
        UUID hospitalId = actingHospitalId();
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        Page<PlatformRequest> found = requestRepository.findByHospitalIdOrderByCreatedAtDesc(hospitalId,
            PageRequest.of(Math.max(0, page), safeSize));
        List<SentRequest> items = withStatus(found.getContent(), callerId);
        return new SentRequestPage(items, found.getTotalElements(), found.getNumber(), found.getSize());
    }

    /** QA D4704: one of the acting hospital's requests; another hospital's is not found (404). */
    @Transactional(readOnly = true)
    public SentRequest sentRequest(UUID callerId, UUID requestId) {
        UUID hospitalId = actingHospitalId();
        PlatformRequest request = requestRepository.findByIdAndHospitalId(requestId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("platformRequest.notFound"));
        return withStatus(List.of(request), callerId).get(0);
    }

    private static UUID actingHospitalId() {
        UUID hospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        if (hospitalId == null) {
            throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
        }
        return hospitalId;
    }

    private List<SentRequest> withStatus(List<PlatformRequest> requests, UUID callerId) {
        if (requests.isEmpty()) {
            return List.of();
        }
        Map<UUID, StateSoFar> states = new HashMap<>();
        for (InBasketItemRepository.ReferenceItemState copy : inBasketItemRepository.findStatesForReferences(
                PlatformInbox.PLATFORM_REQUEST, requests.stream().map(PlatformRequest::getId).toList())) {
            states.computeIfAbsent(copy.getReferenceId(), id -> new StateSoFar()).add(copy);
        }
        return requests.stream().map(r -> {
            StateSoFar state = states.getOrDefault(r.getId(), new StateSoFar());
            return new SentRequest(r.getId(), referenceOf(r.getId()), r.getSubject(), r.getMessage(),
                r.getRequesterName(), Objects.equals(r.getRequesterUserId(), callerId), r.getCreatedAt(),
                state.status(), state.readAt, state.handledAt);
        }).toList();
    }

    /** The short reference quoted when following a request up: the first eight characters of its id. */
    public static String referenceOf(UUID id) {
        return id.toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }

    /** The furthest any platform administrator got with one request, and when one first got there. */
    private static final class StateSoFar {
        private LocalDateTime readAt;
        private LocalDateTime handledAt;

        void add(InBasketItemRepository.ReferenceItemState copy) {
            if (copy.getStatus() == InBasketItemStatus.ACKNOWLEDGED) {
                handledAt = earliest(handledAt, copy.getAcknowledgedAt());
            }
            if (copy.getStatus() != InBasketItemStatus.UNREAD) {
                readAt = earliest(readAt, copy.getReadAt() != null ? copy.getReadAt() : copy.getAcknowledgedAt());
            }
        }

        Status status() {
            if (handledAt != null) {
                return Status.HANDLED;
            }
            return readAt != null ? Status.READ : Status.SENT;
        }

        private static LocalDateTime earliest(LocalDateTime current, LocalDateTime candidate) {
            if (candidate == null) {
                return current;
            }
            return current == null || candidate.isBefore(current) ? candidate : current;
        }
    }

    private static String nameOf(User user) {
        String name = ((user.getFirstName() == null ? "" : user.getFirstName()) + " "
            + (user.getLastName() == null ? "" : user.getLastName())).trim();
        return name.isEmpty() ? user.getUsername() : name;
    }
}
