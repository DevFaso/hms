package com.example.hms.upload;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.ClientAddress;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.AuditEventLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The one place an upload's malware verdict becomes a decision.
 *
 * <p>{@link UploadAdmissionInterceptor} calls {@link #admit} for every file of
 * every multipart request, before the handler runs, so a refused file is never
 * stored, parsed or linked. {@link UploadLedger#record} calls
 * {@link #verdictForStored} for every stored upload: a file already cleared in
 * this request (same SHA-256) is not scanned twice; one that reached the store
 * another way is scanned there, and removed when it is refused.
 *
 * <p>With a scanner that {@linkplain UploadScanner#enforced() enforces}:
 * <ul>
 *   <li>infected: refused (400, {@code file.upload.blocked}) and audited as a
 *       {@link AuditEventType#SECURITY_ALERT_TRIGGERED} with the kind, the size
 *       and a hash of the file name, never the content nor the signature;</li>
 *   <li>longer than the scanner's stream limit: refused (400,
 *       {@code file.upload.tooLargeToScan});</li>
 *   <li>no answer (unreachable, timeout, error reply): refused (503,
 *       {@link UploadScanUnavailableException}), fail closed.</li>
 * </ul>
 * With the stand-in {@link NoOpUploadScanner} nothing is refused.
 */
@Slf4j
@Component
public class UploadScanGate {

    static final String CLEARED_ATTRIBUTE = UploadScanGate.class.getName() + ".cleared";
    static final String TOO_LARGE_KEY = "file.upload.tooLargeToScan";
    static final String BLOCKED_KEY = "file.upload.blocked";

    /** What a scan came to. */
    public enum Outcome { CLEAN, INFECTED, TOO_LARGE, UNAVAILABLE }

    private final UploadScanner scanner;
    private final ObjectProvider<AuditEventLogService> audit;

    public UploadScanGate(UploadScanner scanner, ObjectProvider<AuditEventLogService> audit) {
        this.scanner = scanner;
        this.audit = audit;
    }

    public boolean enforced() {
        return scanner.enforced();
    }

    public String engine() {
        return scanner.engine();
    }

    /**
     * Scan an uploaded file before anything reads or stores it.
     *
     * @throws UploadRefusedException when it is infected or too long to scan
     * @throws UploadScanUnavailableException when the scanner gave no answer
     */
    public void admit(MultipartFile file, UploadKind kind) {
        if (!scanner.enforced()) {
            return;
        }
        String sha256;
        try {
            sha256 = sha256Of(file);
        } catch (IOException unreadable) {
            log.warn("[UPLOAD] an uploaded {} file could not be read for the malware scan: {}", kind,
                unreadable.getMessage());
            throw new UploadScanUnavailableException();
        }
        Outcome outcome = scan(new UploadScanner.Upload(null, file.getContentType(), file.getSize(),
            file::getInputStream));
        if (outcome == Outcome.CLEAN) {
            rememberCleared(sha256);
            return;
        }
        throw refusal(outcome, kind, hashOf(file.getOriginalFilename()), file.getSize());
    }

    /**
     * The verdict on a file already in the store: clean when this request
     * cleared the same bytes, else the scanner's.
     *
     * @param sha256 the stored bytes' SHA-256 (hex), or {@code null} when unknown
     */
    public Outcome verdictForStored(UploadScanner.Upload stored, String sha256) {
        if (sha256 != null && clearedInThisRequest(sha256)) {
            return Outcome.CLEAN;
        }
        return scan(stored);
    }

    /**
     * The refusal for an outcome other than {@link Outcome#CLEAN}, audited
     * when the file is infected.
     *
     * @param nameHash a SHA-256 of the file's name (or storage key), never the name itself
     */
    public RuntimeException refusal(Outcome outcome, UploadKind kind, String nameHash, long sizeBytes) {
        return switch (outcome) {
            case INFECTED -> {
                auditInfected(kind, nameHash, sizeBytes);
                yield new UploadRefusedException(BLOCKED_KEY);
            }
            case TOO_LARGE -> new UploadRefusedException(TOO_LARGE_KEY);
            case UNAVAILABLE -> new UploadScanUnavailableException();
            case CLEAN -> throw new AssertionError(outcome);
        };
    }

    /** A SHA-256 (hex) of a text such as a file name, so the audit can match it without holding it. */
    public static String hashOf(String text) {
        if (text == null) {
            return null;
        }
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private Outcome scan(UploadScanner.Upload upload) {
        try {
            UploadScanner.Verdict verdict = scanner.scan(upload);
            if (verdict == UploadScanner.Verdict.CLEAN) {
                return Outcome.CLEAN;
            }
            if (verdict == UploadScanner.Verdict.INFECTED) {
                return Outcome.INFECTED;
            }
            log.warn("[UPLOAD] the {} scanner gave no verdict", scanner.engine());
            return Outcome.UNAVAILABLE;
        } catch (ClamAvClient.ScanLimitExceededException tooLong) {
            log.warn("[UPLOAD] a file of {} bytes is longer than the {} scanner accepts", upload.sizeBytes(),
                scanner.engine());
            return Outcome.TOO_LARGE;
        } catch (IOException | RuntimeException failed) {
            log.warn("[UPLOAD] the {} scanner could not answer: {}", scanner.engine(), failed.getMessage());
            return Outcome.UNAVAILABLE;
        }
    }

    private void auditInfected(UploadKind kind, String nameHash, long sizeBytes) {
        AuditEventLogService sink = audit != null ? audit.getIfAvailable() : null;
        if (sink == null) {
            return;
        }
        try {
            HospitalContext context = HospitalContextHolder.getContextOrEmpty();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("check", "upload-malware-scan");
            details.put("engine", scanner.engine());
            details.put("uploadKind", kind != null ? kind.name() : null);
            details.put("sizeBytes", sizeBytes);
            details.put("fileNameSha256", nameHash);
            sink.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.SECURITY_ALERT_TRIGGERED)
                .eventDescription("Upload refused by the malware scan")
                .status(AuditStatus.FAILURE)
                .userId(context.getPrincipalUserId())
                .hospitalId(ActingScopeResolver.pinnedHospitalIdOf(context))
                .entityType("UPLOAD")
                .ipAddress(ClientAddress.current())
                .details(details)
                .build());
        } catch (RuntimeException notRecorded) {
            log.warn("[UPLOAD] the refused upload could not be audited: {}", notRecorded.getMessage());
        }
    }

    private static boolean clearedInThisRequest(String sha256) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request == null) {
            return false;
        }
        Object cleared = request.getAttribute(CLEARED_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return cleared instanceof Set<?> set && set.contains(sha256);
    }

    @SuppressWarnings("unchecked")
    private static void rememberCleared(String sha256) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request == null) {
            return;
        }
        Object cleared = request.getAttribute(CLEARED_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        Set<String> set;
        if (cleared instanceof Set<?> existing) {
            set = (Set<String>) existing;
        } else {
            set = new HashSet<>();
            request.setAttribute(CLEARED_ATTRIBUTE, set, RequestAttributes.SCOPE_REQUEST);
        }
        set.add(sha256);
    }

    private static String sha256Of(MultipartFile file) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = file.getInputStream()) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
