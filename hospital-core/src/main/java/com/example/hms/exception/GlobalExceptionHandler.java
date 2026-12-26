package com.example.hms.exception;

import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.jpa.JpaObjectRetrievalFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@ControllerAdvice
public class GlobalExceptionHandler {

    /** The prefix of a query parameter's own label, read before {@code field.label.<name>} (QA D1377). */
    public static final String PARAMETER_LABEL_PREFIX = "field.label.param.";
    private static final String FIELD_ERRORS = "fieldErrors";

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** Shared response-body field names — kept as constants for Sonar S1192. */
    private static final String FIELD_TIMESTAMP = "timestamp";
    private static final String FIELD_STATUS    = "status";
    private static final String FIELD_ERROR     = "error";
    private static final String FIELD_MESSAGE   = "message";
    private static final String FIELD_PATH      = "path";
    private static final String FIELD_CODE      = "code";
    private static final String FIELD_FIELD     = "field";

    /** Machine-readable codes the portal maps onto its own translated text (D53). */
    static final String CODE_MALFORMED_REQUEST = "MALFORMED_REQUEST";
    static final String CODE_INVALID_PARAMETER = "INVALID_PARAMETER";
    static final String CODE_UNEXPECTED_ERROR  = "UNEXPECTED_ERROR";
    static final String CODE_ACCESS_DENIED     = "ACCESS_DENIED";

    /**
     * Optional so the many tests that build the advice with {@code new} keep
     * working; each lookup has an English default when it is absent.
     */
    private MessageSource messageSource;

    @Autowired(required = false)
    public void setMessageSource(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /** Resolve a user-facing message in the request's locale, falling back to the default text. */
    private String localized(String key, String defaultText, Object... args) {
        if (messageSource == null) {
            return java.text.MessageFormat.format(defaultText.replace("'", "''"), args);
        }
        return messageSource.getMessage(key, args, defaultText.replace("'", "''"), LocaleContextHolder.getLocale());
    }

    /**
     * A message a thrower authored. Many services throw IllegalArgument/
     * IllegalState/Conflict with a bundle KEY rather than a sentence; those
     * exceptions, unlike {@link BusinessException}, never resolve it, so the
     * key (or its English default) reached a French user (D174). A key is
     * resolved in the request locale here; free text passes unchanged.
     */
    private static String passThrough(String message) {
        return com.example.hms.utility.MessageUtil.resolveOrRaw(message);
    }

    /**
     * {@code ResponseStatusException} carries its own status and a reason the
     * controller wrote. It extends RuntimeException, so without this handler
     * the catch-all below turned every intended 400/403/409 into a 500.
     */
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<Object> handleResponseStatus(
            org.springframework.web.server.ResponseStatusException ex, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null || status.is5xxServerError()) {
            return handleRuntimeException(ex, request);
        }
        String reason = ex.getReason();
        return buildErrorResponse(status,
            reason == null ? status.getReasonPhrase() : passThrough(reason), request);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Object> handleResourceNotFoundException(ResourceNotFoundException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage(), request);
    }

    /**
     * The {@code "field:"} prefix of a {@link ConflictException} message: a
     * field name (a lower-case identifier, dots and indexes allowed) touching
     * the colon, and the message touching it on the other side. QA D904: the text before ANY first colon was taken as a field
     * name, so a translated sentence ("Impossible de supprimer l'affectation :
     * elle est encore utilisée...", "Cannot delete assignment: ...") lost its
     * first half and reached the toast as a lower-case fragment. A sentence
     * does not match: it starts with a capital, or has a space or an
     * apostrophe before its colon (French also puts a space before it).
     * ConflictMessagePrefixTest checks every bundle message against this.
     */
    public static final Pattern CONFLICT_FIELD_PREFIX =
        Pattern.compile("^([a-z]\\w*+(?:\\.\\w++|\\[\\d++])*+):(?!\\s)");

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<Object> handleConflictException(ConflictException ex, WebRequest request) {
        // Convention: message may be prefixed with "field:" to identify the offending field.
        // e.g. "email:Email 'x@y.com' is already registered."
        String raw = ex.getMessage();
        String field = null;
        String message = raw;
        Matcher prefix = raw == null ? null : CONFLICT_FIELD_PREFIX.matcher(raw);
        if (prefix != null && prefix.lookingAt()) {
            field = prefix.group(1);
            message = raw.substring(prefix.end()).trim();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_TIMESTAMP, LocalDateTime.now());
        body.put(FIELD_STATUS, HttpStatus.CONFLICT.value());
        body.put(FIELD_ERROR, "Conflict");
        body.put(FIELD_MESSAGE, passThrough(message));
        if (field != null) {
            body.put(FIELD_FIELD, field);
            // QA D1301 / D1338 (round 29): a conflict on a typed value ("this code
            // is taken") is marked on its field, in the shape every form reads.
            body.put(FIELD_ERRORS, Map.of(field, passThrough(message)));
        }
        body.put(FIELD_PATH, com.example.hms.security.SensitivePaths.redact(request.getDescription(false).replace("uri=", "")));
        return new ResponseEntity<>(body, HttpStatus.CONFLICT);
    }

    /**
     * Two writers met on the same row (G15 rule 1): a row lock could not be
     * taken or Postgres broke a deadlock ({@link PessimisticLockingFailureException},
     * {@code CannotAcquireLockException} included), or a {@code @Version}
     * check failed on flush ({@link OptimisticLockingFailureException},
     * {@code ObjectOptimisticLockingFailureException} included). Nothing was
     * written; reloading and retrying is the right answer, so 409 rather than
     * the 500 the RuntimeException catch-all gave. The detail stays in the
     * log: it can name tables and ids.
     */
    @ExceptionHandler({PessimisticLockingFailureException.class, OptimisticLockingFailureException.class})
    public ResponseEntity<Object> handleConcurrentModification(RuntimeException ex, WebRequest request) {
        if (log.isWarnEnabled()) {
            log.warn("Concurrent modification at path {}: {}", logPath(request),
                    ex.getClass().getSimpleName());
        }
        return buildErrorResponse(HttpStatus.CONFLICT,
                com.example.hms.utility.MessageUtil.resolve("concurrent.modification"), request);
    }

    @ExceptionHandler(PatientAlreadyRegisteredException.class)
    public ResponseEntity<Object> handlePatientAlreadyRegistered(PatientAlreadyRegisteredException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage(), request);
    }

    @ExceptionHandler(com.example.hms.cdshooks.CdsCriticalBlockException.class)
    public ResponseEntity<Object> handleCdsCriticalBlock(
            com.example.hms.cdshooks.CdsCriticalBlockException ex, WebRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_TIMESTAMP, LocalDateTime.now());
        body.put(FIELD_STATUS, HttpStatus.BAD_REQUEST.value());
        body.put(FIELD_ERROR, "CDS Critical Advisory");
        body.put(FIELD_MESSAGE, ex.getMessage());
        body.put("cdsAdvisories", ex.getCards());
        if (ex.getField() != null) {
            body.put(FIELD_FIELD, ex.getField());
            body.put(FIELD_ERRORS, Map.of(ex.getField(), ex.getMessage()));
        }
        if (ex.getReviewState() != null) {
            body.put("reviewState", ex.getReviewState());
        }
        body.put(FIELD_PATH, com.example.hms.security.SensitivePaths.redact(request.getDescription(false).replace("uri=", "")));
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /**
     * QA D806/D809: a business rule about one field. The standard body, plus
     * {@code fieldErrors} naming that field (the bean-validation shape), so the
     * form can mark it; the reason is already translated.
     */
    @ExceptionHandler(FieldBusinessException.class)
    public ResponseEntity<Object> handleFieldBusinessException(FieldBusinessException ex, WebRequest request) {
        Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
        // QA D1299 / D1300: every field the refusal names (RequiredFields), in the order checked.
        if (ex.getField() != null && !ex.getFieldErrors().isEmpty()) {
            body.put(FIELD_FIELD, ex.getField());
            body.put(FIELD_ERRORS, ex.getFieldErrors());
        }
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Object> handleBusinessException(BusinessException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    /**
     * A domain rule refused the request. Same status as {@link BusinessException}
     * (the two are the same kind of refusal); without this handler it fell
     * through to {@link #handleRuntimeException} and reached the client as a 500.
     */
    @ExceptionHandler(BusinessRuleException.class)
    public ResponseEntity<Object> handleBusinessRuleException(BusinessRuleException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Object> handleIllegalArgumentException(IllegalArgumentException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, passThrough(ex.getMessage()), request);
    }

    /**
     * A stored value that cannot be encrypted or decrypted is a server fault, not something the caller did:
     * a generic 500, and the reason (a property name or a key id, never a value or a key) stays in the log.
     */
    @ExceptionHandler(com.example.hms.security.crypto.EncryptionKeyRingException.class)
    @SuppressWarnings("java:S2629")
    public ResponseEntity<Object> handleEncryptionKeyRing(
            com.example.hms.security.crypto.EncryptionKeyRingException ex, WebRequest request) {
        log.error("Encryption key ring failure at path {}: {}", logPath(request), ex.getMessage());
        return unexpectedErrorResponse(request);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Object> handleIllegalStateException(IllegalStateException ex, WebRequest request) {
        // Audit failures should never reach here (they are swallowed in the service layer),
        // but as a safety net, treat them as internal errors rather than client errors.
        if (ex.getMessage() != null && ex.getMessage().contains("audit")) {
            log.error("Unexpected audit exception leaked to controller layer: {}", ex.getMessage(), ex);
            return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR,
                    localized("error.internal.mayHaveSucceeded",
                        "An internal error occurred. The operation may have succeeded."), request);
        }
        log.debug("Illegal state (business rule violation): {}", ex.getMessage());
        return buildErrorResponse(HttpStatus.BAD_REQUEST, passThrough(ex.getMessage()), request);
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<Object> handleBadCredentials(BadCredentialsException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.UNAUTHORIZED, passThrough(ex.getMessage()), request);
    }

    /**
     * A token that was valid a moment earlier in the same request and expired
     * (or failed to parse) on a later read: "sign in again", never a 500.
     */
    @ExceptionHandler(io.jsonwebtoken.JwtException.class)
    public ResponseEntity<Object> handleJwt(io.jsonwebtoken.JwtException ex, WebRequest request) {
        if (log.isDebugEnabled()) {
            log.debug("Token no longer valid at path {}", logPath(request));
        }
        return buildErrorResponse(HttpStatus.UNAUTHORIZED, localized("error.session.expired", "Session expired. Please log in again."), request);
    }

    /**
     * {@link UnauthorizedException} carries {@code @ResponseStatus(UNAUTHORIZED)},
     * but a {@code @ResponseStatus} only applies when no handler claims the
     * exception — and {@link #handleRuntimeException} claims every
     * {@code RuntimeException}. So a rejected MFA step-up on the emergency
     * controls, impersonation start or tenant lifecycle came back as a 500
     * reading "An unexpected error occurred: mfa_required: …", logged as an
     * unhandled exception, and shown to the super-admin as a server fault
     * rather than "your code was wrong". Found 2026-09-05 testing the
     * emergency controls on dev.
     */
    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Object> handleUnauthorized(UnauthorizedException ex, WebRequest request) {
        log.debug("Unauthorized at path {}: {}", logPath(request), ex.getMessage());
        return buildErrorResponse(HttpStatus.UNAUTHORIZED, passThrough(ex.getMessage()), request);
    }

    /**
     * Constraint violations from the database.
     *
     * <p>The driver's message is logged in full and <b>not</b> returned. It
     * used to be passed to the caller verbatim, which on a failed nurse-handoff
     * insert meant the response carried the schema name, the table name, every
     * column of the rejected row and the PATIENT'S UUID — clinical identifiers
     * handed to whoever made the request, over a message no user could act on.
     *
     * <p>What the caller gets instead names the constraint family in ordinary
     * words, which is as much as is safely actionable: a duplicate is worth
     * retrying differently, a missing reference is not. Anything more specific
     * is in the log, keyed by the same request path.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Object> handleDataIntegrityViolation(DataIntegrityViolationException ex, WebRequest request) {
        String detail = ex.getMostSpecificCause().getMessage();
        log.error("Data integrity violation at path {}: {}",
            logPath(request), detail, ex);
        String taken = takenAccountIdentifier(detail);
        if (taken != null) {
            // D-SMS-2: the phone or the e-mail of an account, already on another one. Said on its
            // field, in words the desk can act on; never whose account holds it.
            String reason = ACCOUNT_EMAIL_FIELD.equals(taken)
                ? localized("user.update.email.taken", "This email address is already in use.")
                : localized("user.update.phone.taken", "This phone number is already used by another account.");
            Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, reason, request);
            Map<String, String> fieldErrors = new LinkedHashMap<>();
            fieldErrors.put(taken, reason);
            body.put(FIELD_FIELD, taken);
            body.put(FIELD_ERRORS, fieldErrors);
            return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
        }
        return buildErrorResponse(HttpStatus.BAD_REQUEST, describeIntegrityViolation(detail), request);
    }

    /** The unique indexes of an account's sign-in phone and e-mail (V532, and V1_1 for the e-mail), by the field each one guards. */
    private static final Map<String, String> ACCOUNT_IDENTIFIER_INDEXES = accountIdentifierIndexes();

    private static final String ACCOUNT_PHONE_FIELD = "phoneNumber";
    private static final String ACCOUNT_EMAIL_FIELD = "email";

    private static Map<String, String> accountIdentifierIndexes() {
        Map<String, String> indexes = new LinkedHashMap<>();
        indexes.put("uq_user_phone_e164_bidx", ACCOUNT_PHONE_FIELD);
        indexes.put("uq_user_email_bidx", ACCOUNT_EMAIL_FIELD);
        indexes.put("uq_user_email", ACCOUNT_EMAIL_FIELD);
        return indexes;
    }

    /**
     * D-SMS-2: the field ({@code phoneNumber} or {@code email}) when the violated constraint is the unique
     * index of an account's phone or e-mail, else null. The last line of defence behind the checks the
     * services make first (a concurrent write, a writer that forgot the check): the answer is the same field
     * error either way. Matched on the index name alone, so nothing of the row is read.
     */
    static String takenAccountIdentifier(String detail) {
        String lower = detail == null ? "" : detail.toLowerCase(java.util.Locale.ROOT);
        for (Map.Entry<String, String> index : ACCOUNT_IDENTIFIER_INDEXES.entrySet()) {
            int at = lower.indexOf(index.getKey());
            // The whole name: uq_user_email must not answer for uq_user_email_bidx's neighbours.
            while (at >= 0) {
                int end = at + index.getKey().length();
                boolean wholeName = (at == 0 || !isNamePart(lower.charAt(at - 1)))
                    && (end == lower.length() || !isNamePart(lower.charAt(end)));
                if (wholeName) {
                    return index.getValue();
                }
                at = lower.indexOf(index.getKey(), end);
            }
        }
        return null;
    }

    private static boolean isNamePart(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    /**
     * Map a driver message onto a sanitised description. Matching is on the
     * constraint wording rather than on any identifier, so nothing from the
     * row or the schema can leak through this method.
     */
    private String describeIntegrityViolation(String detail) {
        String lower = detail == null ? "" : detail.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("unique") || lower.contains("duplicate key")) {
            return localized("error.integrity.duplicate", "That record already exists.");
        }
        if (lower.contains("foreign key")) {
            return localized("error.integrity.reference", "A referenced record does not exist or is still in use.");
        }
        if (lower.contains("not-null") || lower.contains("not null")) {
            return localized("error.integrity.required",
                "A required value is missing. Please contact support if this persists.");
        }
        return localized("error.integrity.constraint",
            "The request could not be saved because it violates a data constraint.");
    }

    /**
     * Jackson deserialisation failures (unknown enum values, malformed JSON,
     * type-coercion errors) are a 400 — but the parser's own message is never
     * returned (D53). It named Java types and the accepted enum constants
     * ("Cannot deserialize value of type `...PharmacyType` from String ...")
     * and the portal showed it verbatim in a toast. The detail goes to the
     * log; the caller gets a translated sentence naming at most the field,
     * plus {@code code=MALFORMED_REQUEST} for clients that translate locally.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, WebRequest request) {
        if (log.isDebugEnabled()) {
            log.debug("Unreadable request body at path {}: {}",
                logPath(request), ex.getMostSpecificCause().getClass().getSimpleName());
        }
        // QA D1349 (round 30): the values the read already recorded as
        // malformed before it failed for good are named with the failing one.
        java.util.List<String> notAccepted = RequestBodyProblems.notAccepted();
        java.util.List<String> fields = new java.util.ArrayList<>(RequestBodyProblems.finish());
        String field = resolveJacksonField(ex);
        if (field != null && !fields.contains(field)) {
            fields.add(field);
        }
        if (fields.isEmpty()) {
            Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, localized("error.request.malformed",
                "The request could not be read. Check the values entered and try again."), request);
            body.put(FIELD_CODE, CODE_MALFORMED_REQUEST);
            return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
        }
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (String path : fields) {
            fieldErrors.put(path, invalidFieldReason(path));
        }
        for (String path : notAccepted) {
            fieldErrors.putIfAbsent(path, notAcceptedReason(path));
        }
        return malformedBodyResponse(fieldErrors, java.util.List.of(), request);
    }

    /**
     * QA D1349 (round 30): a body with several malformed values, or a
     * malformed value beside blank required fields, named only the first one
     * (Jackson stopped there and bean validation never ran). The read now
     * collects every malformed value ({@link RequestBodyProblems}) and
     * {@link MalformedRequestBodyAdvice} validates the rest of the body: one
     * 400 names every malformed value, then every field validation refuses.
     */
    @ExceptionHandler(MalformedRequestBodyException.class)
    public ResponseEntity<Object> handleMalformedRequestBody(MalformedRequestBodyException ex, WebRequest request) {
        if (log.isDebugEnabled()) {
            log.debug("Malformed request body at path {}: {} value(s)",
                logPath(request), ex.getMalformedPaths().size());
        }
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (String path : ex.getMalformedPaths()) {
            fieldErrors.putIfAbsent(path, invalidFieldReason(path));
        }
        // QA D3753: a search's misspelt criterion (or an action's field) is named as such, with
        // the fields the body accepts.
        com.example.hms.validation.RejectsUnknownFields.Kind kind = strictKind(ex.getBodyType());
        for (String path : ex.getNotAcceptedPaths()) {
            fieldErrors.putIfAbsent(path, kind == com.example.hms.validation.RejectsUnknownFields.Kind.UPDATE
                ? notAcceptedReason(path)
                : listedFieldNotAcceptedReason(path, kind, acceptedFields(ex.getBodyType())));
        }
        java.util.List<String> globalReasons = new java.util.ArrayList<>();
        for (MalformedRequestBodyException.BodyViolation item : ex.getViolations()) {
            jakarta.validation.ConstraintViolation<?> violation = item.violation();
            String property = violation.getPropertyPath().toString();
            if (property.isEmpty() && item.prefix().isEmpty()) {
                globalReasons.add(violation.getMessage());
            } else {
                String path = joinPath(item.prefix(), RequestFieldPaths.toJson(item.beanType(), property));
                fieldErrors.putIfAbsent(path,
                    constraintReason(violation.getMessage(), violation.getMessageTemplate(), path, violation));
            }
        }
        return malformedBodyResponse(fieldErrors, globalReasons, request);
    }

    /**
     * The 400 of an unreadable body: {@code code=MALFORMED_REQUEST}, {@code field}
     * = the first field named, {@code fieldErrors} = every field. One reason is
     * the message as it stands (the round-25 shape); several are joined.
     */
    private ResponseEntity<Object> malformedBodyResponse(Map<String, String> fieldErrors,
                                                         java.util.List<String> globalReasons, WebRequest request) {
        java.util.List<String> reasons = new java.util.ArrayList<>(fieldErrors.values());
        reasons.addAll(globalReasons);
        String message = reasons.size() == 1 ? reasons.get(0) : joinReasons(reasons.stream());
        Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, message, request);
        body.put(FIELD_CODE, CODE_MALFORMED_REQUEST);
        if (!fieldErrors.isEmpty()) {
            body.put(FIELD_FIELD, fieldErrors.keySet().iterator().next());
            // QA D1245 (round 25): an unparsable UUID, enum or date names its
            // field in fieldErrors too, the shape every form marks a field from.
            body.put(FIELD_ERRORS, fieldErrors);
        }
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /**
     * QA D754: the caller-facing sentence named the raw JSON property
     * ("leaveType") in French and Spanish. The label comes from
     * {@code field.label.<last property>} in the request locale; a field with
     * no label keeps its path. The {@code field} entry of the body stays the
     * raw path so clients can still map it to an input.
     */
    private String fieldLabel(String path) {
        String label = existingLabel(path);
        return label == null ? path : label;
    }

    /**
     * The translated {@code field.label.<leaf>} of a request path, or null when
     * no such message exists. QA D1313 (round 29): "no label" is a lookup that
     * finds nothing, never a label that happens to spell its key - English
     * {@code field.label.relationship=relationship} is a real label.
     */
    private String existingLabel(String path) {
        if (path == null || messageSource == null) {
            return null;
        }
        String leaf = path.replaceAll("\\[\\d+]", "");
        int dot = leaf.lastIndexOf('.');
        if (dot >= 0) {
            leaf = leaf.substring(dot + 1);
        }
        if (leaf.isEmpty()) {
            return null;
        }
        String label = messageSource.getMessage("field.label." + leaf, null, null, LocaleContextHolder.getLocale());
        return label == null || label.isBlank() ? null : label;
    }

    /** QA D3753: a field a search or an action does not take, named with the fields it accepts. */
    private String listedFieldNotAcceptedReason(String path, com.example.hms.validation.RejectsUnknownFields.Kind kind,
                                                String acceptedFields) {
        String field = path.length() > 64 ? path.substring(0, 64) : path;
        if (kind == com.example.hms.validation.RejectsUnknownFields.Kind.SEARCH) {
            return localized("error.request.searchFieldNotAccepted",
                "\"{0}\" is not a criterion of this search. Accepted fields: {1}.", field, acceptedFields);
        }
        return localized("error.request.actionFieldNotAccepted",
            "\"{0}\" is not a field of this request. Accepted fields: {1}.", field, acceptedFields);
    }

    /** How a body marked {@code @RejectsUnknownFields} words a refusal; UPDATE when unmarked or unknown. */
    private static com.example.hms.validation.RejectsUnknownFields.Kind strictKind(Class<?> bodyType) {
        com.example.hms.validation.RejectsUnknownFields marker = bodyType == null ? null
            : bodyType.getAnnotation(com.example.hms.validation.RejectsUnknownFields.class);
        return marker == null ? com.example.hms.validation.RejectsUnknownFields.Kind.UPDATE : marker.value();
    }

    /** The fields a body takes, comma-separated: a record's components, else its instance fields. */
    private static String acceptedFields(Class<?> bodyType) {
        if (bodyType.isRecord()) {
            return java.util.Arrays.stream(bodyType.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .collect(java.util.stream.Collectors.joining(", "));
        }
        return java.util.Arrays.stream(bodyType.getDeclaredFields())
            .filter(field -> !java.lang.reflect.Modifier.isStatic(field.getModifiers()) && !field.isSynthetic())
            .map(java.lang.reflect.Field::getName)
            .collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * QA D1312 (round 28): "La valeur saisie pour « copayMethod » n'est pas
     * valide" - a field with no label put its raw property in the sentence.
     * It is named by its label; a field with none gets the sentence without a
     * name (the form still marks it from {@code fieldErrors}). Every parsed
     * request field has a label ({@code FieldLabelCoverageTest}); this keeps a
     * new one from ever printing its property.
     *
     * <p>QA D1313 (round 29): the D1312 test was {@code label.equals(field)},
     * which also dropped every real label that spells its key (EN
     * "relationship", "date", "amount"). The test is now whether the label
     * message exists.
     */
    /**
     * QA D1672: a property the request does not take, named by its label: the
     * change it carried would otherwise have been dropped behind a 200.
     */
    private String notAcceptedReason(String field) {
        String label = labelOrNull(field);
        if (label == null) {
            return localized("error.request.fieldNotAcceptedUnlabelled",
                "This request contains a field that cannot be changed here.");
        }
        return localized("error.request.fieldNotAccepted", "\"{0}\" cannot be changed here.", label);
    }

    private String invalidFieldReason(String field) {
        String label = labelOrNull(field);
        if (label == null) {
            return localized("error.request.invalidUnlabelledField", "A value entered is not valid.");
        }
        return localized("error.request.invalidField", "The value entered for \"{0}\" is not valid.", label);
    }

    /**
     * The label a sentence names a field or parameter by, or null when it has
     * none (the sentence then names nothing rather than the raw property).
     * Without a message source (a bare handler in a unit test) no label can be
     * read: the path is kept.
     */
    private String labelOrNull(String path) {
        return messageSource == null ? path : existingLabel(path);
    }

    /**
     * The label a query-parameter refusal names its parameter by: its own
     * {@code field.label.param.<name>} first, then the shared field label.
     *
     * <p>QA D1377 (round 32, regression of D1374): one key served two meanings.
     * {@code ?to=} is the end of a period and the invoice e-mail body's
     * {@code to} is the recipient; relabelling {@code field.label.to} for the
     * parameter made the recipient read "fin de la période". A parameter whose
     * name a request body also uses with another meaning carries its own key,
     * so neither can rename the other ({@code FieldLabelMeaningTest}).
     */
    private String parameterLabelOrNull(String name) {
        if (messageSource == null || name == null) {
            return name;
        }
        String own = messageSource.getMessage(PARAMETER_LABEL_PREFIX + name, null, null,
            LocaleContextHolder.getLocale());
        return own == null || own.isBlank() ? existingLabel(name) : own;
    }

    /** The JSON property path of the failure ("items[0].dose" style), or null when Jackson gave none. */
    private static String resolveJacksonField(HttpMessageNotReadableException ex) {
        // QA D1245 (round 25): an unreadable date reached here with the
        // DateTimeParseException as the most specific cause, so its field was
        // never named; the path is on the closest Jackson exception of the chain.
        tools.jackson.core.JacksonException jackson = null;
        for (Throwable t = ex.getCause(); t != null && jackson == null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof tools.jackson.core.JacksonException found) {
                jackson = found;
            }
        }
        if (jackson == null) {
            return null;
        }
        StringBuilder path = new StringBuilder();
        for (tools.jackson.core.JacksonException.Reference ref : jackson.getPath()) {
            String name = ref.getPropertyName();
            if (name != null) {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(name);
            } else if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            }
        }
        return path.isEmpty() ? null : path.toString();
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Object> handleValidationException(MethodArgumentNotValidException ex, WebRequest request) {

        // QA D1245 / D1249 / D1250 (round 25): every reason names its field.
        // A binding failure (a blank or unparsable UUID, enum or date bound
        // from a form or query) carried Spring's English conversion text; a
        // constraint with no message of its own said only "ne doit pas être
        // vide"; a class-level rule (one of patientId / patientIdentifier)
        // answered an EMPTY fieldErrors. Order is the binding order.
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        // QA D1317 / D1338 (round 29): each key is the request's JSON path, not
        // the Java property (a renamed field, a cross-field rule's getter).
        Object target = ex.getBindingResult().getTarget();
        Class<?> targetType = target == null ? null : target.getClass();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            String path = RequestFieldPaths.toJson(targetType, error.getField());
            fieldErrors.putIfAbsent(path, fieldReason(error, path));
        }
        java.util.List<String> globalReasons = ex.getBindingResult().getGlobalErrors().stream()
                .map(org.springframework.validation.ObjectError::getDefaultMessage)
                .filter(message -> message != null && !message.isBlank())
                .toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_TIMESTAMP, LocalDateTime.now());
        body.put(FIELD_STATUS, HttpStatus.BAD_REQUEST.value());
        body.put(FIELD_ERROR, "Validation Failed");
        // QA D1037 / D984: the message says what to fix. It was the generic
        // "the request parameters are not valid" whatever the field, and every
        // page that shows err.error.message (130 of them) showed only that.
        // The field reasons (already in the request's language) are the
        // message now; the generic sentence stays the fallback.
        String reasons = joinReasons(java.util.stream.Stream.concat(
                fieldErrors.values().stream(), globalReasons.stream()));
        body.put(FIELD_MESSAGE, reasons.isEmpty()
                ? localized("error.validation.request", "Validation errors in request")
                : reasons);
        body.put(FIELD_ERRORS, fieldErrors);
        body.put(FIELD_PATH, com.example.hms.security.SensitivePaths.redact(request.getDescription(false).replace("uri=", "")));

        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /**
     * QA D1250 (round 25): several reasons read as one run-on sentence
     * ("…est obligatoire La date…"). Each reason is its own sentence, ended by
     * a full stop when it has no closing punctuation of its own.
     */
    static String joinReasons(java.util.stream.Stream<String> reasons) {
        return reasons
                .filter(message -> message != null && !message.isBlank())
                .map(String::trim)
                .distinct()
                .map(GlobalExceptionHandler::asSentence)
                .collect(Collectors.joining(" "));
    }

    private static String asSentence(String reason) {
        char last = reason.charAt(reason.length() - 1);
        return last == '.' || last == '!' || last == '?' || last == '…' ? reason : reason + ".";
    }

    /** Bean-validation's own default templates: they never name the field. */
    private static final java.util.List<String> DEFAULT_TEMPLATE_PREFIXES =
        java.util.List.of("{jakarta.validation.constraints.", "{org.hibernate.validator.constraints.");

    /**
     * The reason of one field error, naming the field (QA D1245 / D1249). A
     * binding failure gets the translated "value not valid for {field}"; a
     * constraint left on its default template is prefixed with the field's
     * label; a reason written for the field passes unchanged.
     */
    private String fieldReason(FieldError error, String path) {
        if (error.isBindingFailure()) {
            return invalidFieldReason(path);
        }
        jakarta.validation.ConstraintViolation<?> violation = error.contains(jakarta.validation.ConstraintViolation.class)
            ? error.unwrap(jakarta.validation.ConstraintViolation.class) : null;
        String template = violation == null ? null : violation.getMessageTemplate();
        return constraintReason(error.getDefaultMessage(), template, path, violation);
    }

    /**
     * A constraint's reason naming its field: one left on bean validation's
     * default template is prefixed with the field's label, one written for the
     * field passes unchanged.
     */
    private String constraintReason(String message, String template, String path,
            jakarta.validation.ConstraintViolation<?> violation) {
        String label = fieldLabel(path);
        if (message == null || message.isBlank()) {
            return localized("error.validation.fieldInvalid", "{0}: invalid value", label);
        }
        if (template != null && DEFAULT_TEMPLATE_PREFIXES.stream().anyMatch(template::startsWith)) {
            String house = houseConstraintReason(template, violation, label);
            if (house != null) return house;
            return localized("error.validation.namedField", "{0}: {1}", label, message);
        }
        return message;
    }

    /** The constraint name of a default template, e.g. "Size" for {jakarta.validation.constraints.Size.message}. */
    static String defaultConstraintName(String template) {
        if (template == null || !template.startsWith("{jakarta.validation.constraints.") || !template.endsWith(".message}")) {
            return null;
        }
        return template.substring("{jakarta.validation.constraints.".length(), template.length() - ".message}".length());
    }

    /**
     * The bean-validation constraints answered in the house wording rather
     * than the validator's own phrase (QA D4158). ValidationWordingGuardTest
     * fails when the code uses a constraint missing from this set.
     */
    public static final java.util.Set<String> HOUSE_WORDED_CONSTRAINTS = java.util.Set.of(
        "NotNull", "NotBlank", "NotEmpty", "Null", "AssertTrue", "AssertFalse",
        "Min", "Max", "DecimalMin", "DecimalMax", "Positive", "PositiveOrZero", "Negative", "NegativeOrZero",
        "Size", "Digits", "Pattern", "Email",
        "Past", "PastOrPresent", "Future", "FutureOrPresent");

    /**
     * QA D4158: a default constraint message in the house wording, naming the
     * field and its limit, or null for a constraint this does not know.
     */
    private String houseConstraintReason(String template, jakarta.validation.ConstraintViolation<?> violation, String label) {
        String name = defaultConstraintName(template);
        if (name == null) return null;
        java.util.Map<String, Object> attributes = violation == null
            ? java.util.Map.of() : violation.getConstraintDescriptor().getAttributes();
        Object value = attributes.get("value");
        boolean inclusive = !Boolean.FALSE.equals(attributes.get("inclusive"));
        java.util.Locale locale = LocaleContextHolder.getLocale();
        switch (name) {
            case "NotNull", "NotBlank", "NotEmpty":
                return localized("error.validation.requiredField", "{0}: please enter a value", label);
            case "Null":
                return localized("error.validation.mustBeEmpty", "{0}: leave this field empty", label);
            case "AssertTrue", "AssertFalse", "Pattern":
                return localized("error.validation.fieldInvalid", "{0}: invalid value", label);
            case "Email":
                return localized("error.validation.emailField", "{0}: enter a valid email address", label);
            case "Min":
                return value == null ? null : localized("error.validation.minimumField", "{0} must be at least {1}", label, value);
            case "Max":
                return value == null ? null : localized("error.validation.maximumField", "{0} must be at most {1}", label, value);
            case "DecimalMin":
                if (value == null) return null;
                return inclusive
                    ? localized("error.validation.minimumField", "{0} must be at least {1}", label,
                        com.example.hms.utility.DisplayNumbers.labValue(value.toString(), locale))
                    : localized("error.validation.greaterField", "{0} must be greater than {1}", label,
                        com.example.hms.utility.DisplayNumbers.labValue(value.toString(), locale));
            case "DecimalMax":
                if (value == null) return null;
                return inclusive
                    ? localized("error.validation.maximumField", "{0} must be at most {1}", label,
                        com.example.hms.utility.DisplayNumbers.labValue(value.toString(), locale))
                    : localized("error.validation.lessField", "{0} must be less than {1}", label,
                        com.example.hms.utility.DisplayNumbers.labValue(value.toString(), locale));
            case "Positive":
                return localized("error.validation.greaterField", "{0} must be greater than {1}", label, 0);
            case "PositiveOrZero":
                return localized("error.validation.minimumField", "{0} must be at least {1}", label, 0);
            case "Negative":
                return localized("error.validation.lessField", "{0} must be less than {1}", label, 0);
            case "NegativeOrZero":
                return localized("error.validation.maximumField", "{0} must be at most {1}", label, 0);
            case "Size":
                return sizeReason(violation, attributes, label);
            case "Digits":
                return localized("error.validation.digitsField",
                    "{0}: at most {1} digits before the decimal point and {2} after it", label,
                    attributes.getOrDefault("integer", 0), attributes.getOrDefault("fraction", 0));
            case "Past":
                return localized("error.validation.pastField", "{0} must be a date in the past", label);
            case "PastOrPresent":
                return localized("error.validation.notFutureField", "{0} cannot be in the future", label);
            case "Future":
                return localized("error.validation.futureField", "{0} must be a date in the future", label);
            case "FutureOrPresent":
                return localized("error.validation.notPastField", "{0} cannot be in the past", label);
            default:
                return null;
        }
    }

    /** A @Size refusal: too long or too short, in characters for text and in items otherwise. */
    private String sizeReason(jakarta.validation.ConstraintViolation<?> violation,
            java.util.Map<String, Object> attributes, String label) {
        Object invalid = violation == null ? null : violation.getInvalidValue();
        int min = attributes.get("min") instanceof Integer i ? i : 0;
        int max = attributes.get("max") instanceof Integer i ? i : Integer.MAX_VALUE;
        int length = -1;
        if (invalid instanceof CharSequence chars) length = chars.length();
        else if (invalid instanceof java.util.Collection<?> items) length = items.size();
        else if (invalid instanceof java.util.Map<?, ?> entries) length = entries.size();
        else if (invalid != null && invalid.getClass().isArray()) length = java.lang.reflect.Array.getLength(invalid);
        boolean text = invalid == null || invalid instanceof CharSequence;
        boolean tooShort = length >= 0 ? length < min : max == Integer.MAX_VALUE;
        if (tooShort) {
            return text
                ? localized("error.validation.sizeMinText", "{0}: at least {1} characters", label, min)
                : localized("error.validation.sizeMinItems", "{0}: at least {1} items", label, min);
        }
        return text
            ? localized("error.validation.sizeMaxText", "{0}: at most {1} characters", label, max)
            : localized("error.validation.sizeMaxItems", "{0}: at most {1} items", label, max);
    }

    /**
     * QA D896: Spring's own method validation, raised for a constraint on a
     * handler parameter that is not a single bound object, such as each
     * element of a {@code @Valid @RequestBody List<…>} or a constrained
     * {@code @RequestParam}. It is a {@code ResponseStatusException}, so it
     * reached {@link #handleResponseStatus} and the caller as Spring's English
     * "Validation failure" with no field. It now answers like a body
     * refusal: the translated reason of the first violation as
     * {@code message}, and every violation under {@code fieldErrors}, keyed by
     * the body path ({@code [0].criticalHigh}) or the parameter name.
     */
    @ExceptionHandler(org.springframework.web.method.annotation.HandlerMethodValidationException.class)
    public ResponseEntity<Object> handleHandlerMethodValidation(
            org.springframework.web.method.annotation.HandlerMethodValidationException ex, WebRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (org.springframework.validation.method.ParameterValidationResult result
                : ex.getParameterValidationResults()) {
            String prefix = parameterPath(result);
            if (result instanceof org.springframework.validation.method.ParameterErrors errors) {
                // QA D1338 (round 29): keyed on the JSON name of each element's
                // property ("[0].testName", not the Java "[0].name").
                Class<?> elementType = elementTypeOf(result);
                for (FieldError error : errors.getFieldErrors()) {
                    // QA D1350 (round 30): "[0].notificationType" left on the
                    // default template read "must not be null" with no name.
                    String path = joinPath(prefix, RequestFieldPaths.toJson(elementType, error.getField()));
                    fieldErrors.putIfAbsent(path, fieldReason(error, path));
                }
                for (org.springframework.validation.ObjectError error : errors.getGlobalErrors()) {
                    fieldErrors.putIfAbsent(prefix, error.getDefaultMessage());
                }
            } else {
                for (org.springframework.context.MessageSourceResolvable error : result.getResolvableErrors()) {
                    jakarta.validation.ConstraintViolation<?> violation = null;
                    try {
                        violation = result.unwrap(error, jakarta.validation.ConstraintViolation.class);
                    } catch (IllegalArgumentException unsupported) {
                        // Some method-validation errors have no bean constraint to unwrap.
                    }
                    String template = violation == null ? null : violation.getMessageTemplate();
                    fieldErrors.putIfAbsent(prefix, constraintReason(error.getDefaultMessage(), template, prefix, violation));
                }
            }
        }
        // QA D1349 (round 30): every reason in the message, as a body refusal says them.
        String reasons = joinReasons(fieldErrors.values().stream());
        Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST,
            reasons.isEmpty() ? localized("error.validation.request", "Validation errors in request") : reasons, request);
        body.put(FIELD_ERRORS, fieldErrors);
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /** The body path of a validated parameter: empty for the request body, else its name; with the element index. */
    private static String parameterPath(org.springframework.validation.method.ParameterValidationResult result) {
        org.springframework.core.MethodParameter parameter = result.getMethodParameter();
        String base = parameter.hasParameterAnnotation(org.springframework.web.bind.annotation.RequestBody.class)
            ? ""
            : java.util.Objects.requireNonNullElse(parameter.getParameterName(), "");
        Integer index = result.getContainerIndex();
        if (index != null) {
            return base + "[" + index + "]";
        }
        Object key = result.getContainerKey();
        return key != null ? base + "[" + key + "]" : base;
    }

    private static String joinPath(String prefix, String field) {
        if (prefix.isEmpty()) {
            return field;
        }
        return field == null || field.isEmpty() ? prefix : prefix + "." + field;
    }

    /** The class of one validated body element: the argument, or the element type of a list parameter. */
    private static Class<?> elementTypeOf(org.springframework.validation.method.ParameterValidationResult result) {
        Object argument = result.getArgument();
        if (argument != null && !(argument instanceof java.util.Collection<?>)) {
            return argument.getClass();
        }
        java.lang.reflect.Type generic = result.getMethodParameter().getGenericParameterType();
        if (generic instanceof java.lang.reflect.ParameterizedType p
                && p.getActualTypeArguments()[0] instanceof Class<?> element) {
            return element;
        }
        return null;
    }

    /**
     * QA D4230 (r81): the path of a violation on a method's parameter without the method's own node
     * ({@code listPayments.size} becomes {@code size}); null when the violation is on a bean.
     */
    static String parameterPath(jakarta.validation.Path propertyPath) {
        StringBuilder out = new StringBuilder();
        boolean onMethod = false;
        for (jakarta.validation.Path.Node node : propertyPath) {
            jakarta.validation.ElementKind kind = node.getKind();
            if (kind == jakarta.validation.ElementKind.METHOD || kind == jakarta.validation.ElementKind.CONSTRUCTOR) {
                onMethod = true;
                continue;
            }
            if (node.getName() == null) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append('.');
            }
            out.append(node.getName());
            if (node.getIndex() != null) {
                out.append('[').append(node.getIndex()).append(']');
            }
        }
        return onMethod && !out.isEmpty() ? out.toString() : null;
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex, WebRequest request) {
        Map<String, String> violations = new LinkedHashMap<>();
        for (jakarta.validation.ConstraintViolation<?> v : ex.getConstraintViolations()) {
            // QA D1338 (round 29): keyed on the request's JSON name ("testName", not "name").
            // QA D4230 (r81): a request parameter is keyed on its own name ("size"), never on the Java method that
            // declares it ("listPayments.size").
            String parameter = parameterPath(v.getPropertyPath());
            String path = parameter != null ? parameter
                : RequestFieldPaths.toJson(v.getRootBeanClass(), v.getPropertyPath().toString());
            violations.putIfAbsent(path, constraintReason(v.getMessage(), v.getMessageTemplate(), path, v));
        }
        String reasons = joinReasons(violations.values().stream());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_TIMESTAMP, LocalDateTime.now());
        body.put(FIELD_STATUS, HttpStatus.BAD_REQUEST.value());
        body.put(FIELD_ERROR, "Validation Failed");
        body.put(FIELD_MESSAGE, reasons.isEmpty()
                ? localized("error.validation.parameters", "Constraint violation in request parameters")
                : reasons);
        body.put(FIELD_ERRORS, violations);
        body.put(FIELD_PATH, com.example.hms.security.SensitivePaths.redact(request.getDescription(false).replace("uri=", "")));
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /**
     * QA round 29 sweep: an entity's own bean constraint failing at flush
     * ({@code POST /permissions} with a field the request body never declared)
     * reached the caller as a 500 "Could not commit JPA transaction". The
     * constraint names the field: it is the same 400, keyed on the property,
     * as a request-body refusal. Anything else stays the error it was.
     */
    @ExceptionHandler(org.springframework.transaction.TransactionSystemException.class)
    public ResponseEntity<Object> handleTransactionSystem(
            org.springframework.transaction.TransactionSystemException ex, WebRequest request) {
        for (Throwable t = ex.getCause(); t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ConstraintViolationException violation) {
                return handleConstraintViolation(violation, request);
            }
        }
        return handleRuntimeException(ex, request);
    }

    @ExceptionHandler({EntityNotFoundException.class, JpaObjectRetrievalFailureException.class})
    @SuppressWarnings("java:S2629")
    public ResponseEntity<Object> handleEntityNotFound(RuntimeException ex, WebRequest request) {
        // A Hibernate proxy tried to load an entity that was deleted from the DB (dangling FK).
        // Log the full detail for ops investigation but return a sanitised message to the caller.
        log.error("Data integrity issue — referenced entity not found at path {}: {}",
            logPath(request), ex.getMessage(), ex);
        return buildErrorResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            localized("error.reference.missing",
                "A referenced record could not be found. This may indicate a data integrity issue. "
                + "Please contact support if this persists."),
            request);
    }

    /**
     * QA D332: a required query parameter left out (a referral completed with
     * no {@code summary}) answered 400 with Spring's empty body, so the portal
     * had nothing to show. The caller is told which value is missing, in its
     * own language.
     */
    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    public ResponseEntity<Object> handleMissingParameter(
            org.springframework.web.bind.MissingServletRequestParameterException ex, WebRequest request) {
        // QA D1350 (round 30): a parameter with no label is not named by its raw name.
        String label = parameterLabelOrNull(ex.getParameterName());
        String message = label == null
            ? localized("error.request.missingUnlabelledParameter", "A required value is missing.")
            : localized("error.request.missingParameter", "A required value is missing: \"{0}\".", label);
        Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, message, request);
        body.put(FIELD_CODE, CODE_MALFORMED_REQUEST);
        body.put(FIELD_FIELD, ex.getParameterName());
        body.put(FIELD_ERRORS, Map.of(ex.getParameterName(), message));
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
    public ResponseEntity<Object> handleMissingPart(
            org.springframework.web.multipart.support.MissingServletRequestPartException ex, WebRequest request) {
        // QA D1470: a missing multipart part answered a bare 400, with no field named.
        String message = localized("error.request.missingPart", "A required file or value is missing.");
        Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, message, request);
        body.put(FIELD_CODE, CODE_MALFORMED_REQUEST);
        body.put(FIELD_FIELD, ex.getRequestPartName());
        body.put(FIELD_ERRORS, Map.of(ex.getRequestPartName(), message));
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /**
     * Parameter-binding failures (e.g. an enum query param the deployed jar
     * does not know, a non-UUID path variable) are client errors. Without
     * this handler they fall through to the RuntimeException catch-all below
     * and surface as 500 — exactly what happened when a stale backend
     * received {@code sources=PLATFORM_CONFIG} on the aggregated audit search.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Object> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, WebRequest request) {
        // The value and the Java type stay in the log (D53): the caller is
        // told which parameter, in its own language, and nothing else.
        if (log.isDebugEnabled()) {
            log.debug("Parameter type mismatch at path {}: parameter {} expected {}",
                logPath(request), ex.getName(),
                ex.getRequiredType() != null ? ex.getRequiredType().getSimpleName() : "value");
        }
        return invalidParameterResponse(ex.getName(), request);
    }

    /**
     * QA D1385 (round 32): a String filter parameter outside its closed list
     * ({@code ?status=BOGUS}) is refused like an unparsable enum parameter,
     * not answered with an empty list.
     */
    @ExceptionHandler(InvalidQueryParameterException.class)
    public ResponseEntity<Object> handleInvalidQueryParameter(InvalidQueryParameterException ex, WebRequest request) {
        if (log.isDebugEnabled()) {
            log.debug("Unknown query parameter value at path {}: parameter {}",
                logPath(request), ex.getParameter());
        }
        return invalidParameterResponse(ex.getParameter(), request);
    }

    private ResponseEntity<Object> invalidParameterResponse(String parameter, WebRequest request) {
        String label = parameterLabelOrNull(parameter);
        String message = label == null
            ? localized("error.request.invalidUnlabelledParameter", "A value supplied is not valid.")
            : localized("error.request.invalidParameter",
                "The value supplied for the parameter \"{0}\" is not valid.", label);
        Map<String, Object> body = errorBody(HttpStatus.BAD_REQUEST, message, request);
        body.put(FIELD_CODE, CODE_INVALID_PARAMETER);
        // QA D1245 (round 25): a blank or unparsable UUID / enum / date parameter is named.
        body.put(FIELD_FIELD, parameter);
        body.put(FIELD_ERRORS, Map.of(parameter, message));
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    /**
     * A channel with no transport behind it is a deployment gap, not a caller
     * mistake — 503, and the message reaches the user's screen unprefixed.
     *
     * <p>This handler is what makes the 503 real: {@code @ResponseStatus} on
     * the exception is dead here, because {@link #handleRuntimeException}
     * below claims every RuntimeException and Spring runs
     * {@code ExceptionHandlerExceptionResolver} before
     * {@code ResponseStatusExceptionResolver}. Without this method the
     * receptionist would read "An unexpected error occurred: SMS
     * verification is unavailable right now" off a 500.
     */
    @ExceptionHandler(NotificationTransportUnavailableException.class)
    public ResponseEntity<Object> handleNotificationTransportUnavailable(
            NotificationTransportUnavailableException ex, WebRequest request) {
        // No stack trace: the gateway already logged which property is missing.
        log.warn("Notification transport unavailable at path {}", logPath(request));
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request);
    }

    /** Review of QA D4308: a request nobody received is said so, never answered as filed. */
    @ExceptionHandler(PlatformInboxUnavailableException.class)
    public ResponseEntity<Object> handlePlatformInboxUnavailable(
            PlatformInboxUnavailableException ex, WebRequest request) {
        log.warn("Platform inbox unavailable at path {}: {}", logPath(request), ex.getMessageKey());
        return buildErrorResponse(ex.getStatus(), ex.getMessage(), request);
    }

    /** A support session whose token could not be revoked has not ended: said so, and worth trying again. */
    @ExceptionHandler(SupportSessionNotEndedException.class)
    public ResponseEntity<Object> handleSupportSessionNotEnded(
            SupportSessionNotEndedException ex, WebRequest request) {
        if (log.isWarnEnabled()) {
            log.warn("Support session not ended at path {}: {}", logPath(request), ex.getMessageKey());
        }
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request);
    }

    @ExceptionHandler(RoiAuditUnavailableException.class)
    public ResponseEntity<Object> handleRoiAuditUnavailable(
            RoiAuditUnavailableException ex, WebRequest request) {
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request);
    }

    /**
     * HAPI's {@code BaseServerResponseException} family carries its own HTTP
     * status, but only HAPI's servlet knows that. Thrown out of a service that
     * a plain Spring MVC controller calls — {@code PatientRecordExportController}
     * → {@code PatientEverythingService} is the live case — nothing matched it
     * and it fell through to {@link #handleRuntimeException}, so every intended
     * 403 and 404 on those endpoints surfaced as a 500 with the raw internal
     * message in the body.
     *
     * <p>Note this does NOT shadow the FHIR servlet's own handling: HAPI
     * intercepts these inside its own dispatch and never lets them reach
     * {@code @ControllerAdvice}. This applies only to the plain-MVC callers.
     *
     * <p>The message is echoed only for client errors, which we author
     * ourselves and word deliberately. Anything 5xx gets the generic text —
     * a HAPI parser or transport failure can carry internals we must not
     * return.
     */
    @ExceptionHandler(BaseServerResponseException.class)
    @SuppressWarnings("java:S2629")
    public ResponseEntity<Object> handleFhirResponseException(
            BaseServerResponseException ex, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        if (status.is4xxClientError()) {
            log.warn("FHIR operation refused at path {} with {}: {}",
                logPath(request), status.value(), ex.getMessage());
            return buildErrorResponse(status, passThrough(ex.getMessage()), request);
        }
        log.error("FHIR operation failed at path {}", logPath(request), ex);
        return buildErrorResponse(status,
            localized("error.unexpected", "An unexpected error occurred. Please try again or contact support."), request);
    }

    @ExceptionHandler(RuntimeException.class)
    @SuppressWarnings("java:S2629")
    public ResponseEntity<Object> handleRuntimeException(RuntimeException ex, WebRequest request) {
    // Log full stack to aid debugging of 500s (safe: message already generic in response)
    log.error("Unhandled runtime exception at path {}: {}", logPath(request), ex.getMessage(), ex);
    // Never echo the exception text: it can carry SQL, class names or row data (D32).
    // The exception text stays in the log (D53): it is an internal Java
    // message ("Cannot invoke ... because ... is null") no user can act on,
    // and it can carry identifiers.
    return unexpectedErrorResponse(request);
    }

    /** The generic 500: the same body whatever went wrong, with the code clients key on. */
    private ResponseEntity<Object> unexpectedErrorResponse(WebRequest request) {
        Map<String, Object> body = errorBody(HttpStatus.INTERNAL_SERVER_ERROR,
            localized("error.unexpected", "An unexpected error occurred. Please try again or contact support."),
            request);
        body.put(FIELD_CODE, CODE_UNEXPECTED_ERROR);
        return new ResponseEntity<>(body, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private ResponseEntity<Object> buildErrorResponse(HttpStatus status, String message, WebRequest request) {
        return new ResponseEntity<>(errorBody(status, message, request), status);
    }

    /** The standard error body; a handler that adds a field (E8 #54's {@code code}) builds on it. */
    private Map<String, Object> errorBody(HttpStatus status, String message, WebRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_TIMESTAMP, LocalDateTime.now(ZoneId.systemDefault()));
        body.put(FIELD_STATUS, status.value());
        body.put(FIELD_ERROR, status.getReasonPhrase());
        body.put(FIELD_MESSAGE, message);
        body.put(FIELD_PATH, com.example.hms.security.SensitivePaths.redact(request.getDescription(false).replace("uri=", "")));
        return body;
    }

    /**
     * E8 #54 — a restricted chart. 403, with a code the portal turns into the
     * break-the-glass declaration prompt; deliberately not the 404 that hides
     * every other refusal, because a restricted chart is meant to be loud.
     */
    @ExceptionHandler(ChartRestrictedException.class)
    public ResponseEntity<Object> handleChartRestricted(ChartRestrictedException ex, WebRequest request) {
        String path = logPath(request);
        log.warn("Restricted chart {} refused at path {}", ex.getPatientId(), path);
        // QA D3864: in the caller's language, pointing to break-the-glass.
        Map<String, Object> body = errorBody(HttpStatus.FORBIDDEN,
            com.example.hms.utility.MessageUtil.resolve(ex.getMessage()), request);
        body.put("code", ChartRestrictedException.CODE);
        body.put("patientId", ex.getPatientId());
        return new ResponseEntity<>(body, HttpStatus.FORBIDDEN);
    }

    /**
     * A provider user without a second factor (provider plan AC-13). 403 with
     * the code the portal turns into MFA enrolment or the challenge. The
     * message is already localised; the log carries the path only.
     */
    @ExceptionHandler(MfaEnrollmentRequiredException.class)
    public ResponseEntity<Object> handleMfaEnrollmentRequired(MfaEnrollmentRequiredException ex,
                                                              WebRequest request) {
        // Neither the caller nor the path (it can carry a patient id): the code only.
        log.debug("Provider request without a second factor refused ({})", MfaEnrollmentRequiredException.CODE);
        Map<String, Object> body = errorBody(HttpStatus.FORBIDDEN, ex.getMessage(), request);
        body.put("code", MfaEnrollmentRequiredException.CODE);
        return new ResponseEntity<>(body, HttpStatus.FORBIDDEN);
    }

    /**
     * A refused MFA step-up. 403 with the reason code, not 401: the session is
     * fine, so the portal shows why instead of signing the user out.
     */
    @ExceptionHandler(MfaStepUpRefusedException.class)
    public ResponseEntity<Object> handleMfaStepUpRefused(MfaStepUpRefusedException ex, WebRequest request) {
        if (log.isWarnEnabled()) {
            log.warn("MFA step-up refused ({}) at path {}", ex.getCode(), logPath(request));
        }
        Map<String, Object> body = errorBody(HttpStatus.FORBIDDEN, ex.getMessage(), request);
        body.put("code", ex.getCode());
        return new ResponseEntity<>(body, HttpStatus.FORBIDDEN);
    }

    /**
     * A hospital scope the request cannot have (design §3.6). 403 with a code
     * and the reason, so the portal re-reads its scope on a stale chip
     * ({@code NO_LONGER_PERMITTED}) instead of showing the forbidden page.
     */
    @ExceptionHandler(HospitalScopeRefusedException.class)
    public ResponseEntity<Object> handleHospitalScopeRefused(HospitalScopeRefusedException ex, WebRequest request) {
        if (log.isWarnEnabled()) {
            log.warn("Hospital scope refused ({}) at path {}", ex.getReason(), logPath(request));
        }
        // QA D258: the message in the caller's language, not the thrower's English.
        Map<String, Object> body = errorBody(HttpStatus.FORBIDDEN,
            com.example.hms.security.tenant.ActingScopeResolver.localizedRefusalMessage(ex.getReason(), ex.getMessage()),
            request);
        body.put("code", HospitalScopeRefusedException.CODE);
        body.put("reason", ex.getReason());
        if (ex.getRefusedHospitalId() != null) {
            body.put("hospitalId", ex.getRefusedHospitalId().toString());
        }
        return new ResponseEntity<>(body, HttpStatus.FORBIDDEN);
    }

    /**
     * {@link UnauthorizedAccessException} carries {@code @ResponseStatus(FORBIDDEN)},
     * but the {@code RuntimeException} catch-all below wins over the annotation,
     * so every one of them answered a 500 "unexpected error" (QA D226). A keyed
     * refusal is resolved in the request locale; a free sentence stays in the
     * log only, since it can carry a username or an id.
     */
    @ExceptionHandler(UnauthorizedAccessException.class)
    public ResponseEntity<Object> handleUnauthorizedAccess(UnauthorizedAccessException ex, WebRequest req) {
        String raw = ex.getMessage();
        if (com.example.hms.utility.MessageUtil.isMessageKey(raw)) {
            log.warn("Access refused: {}", raw);
            return buildErrorResponse(HttpStatus.FORBIDDEN,
                com.example.hms.utility.MessageUtil.resolveOrRaw(raw, ex.getArgs()), req);
        }
        if (log.isWarnEnabled()) {
            log.warn("Access refused at path {}", logPath(req));
        }
        Map<String, Object> body = errorBody(HttpStatus.FORBIDDEN,
            localized("error.access.denied", "Access denied"), req);
        body.put(FIELD_CODE, CODE_ACCESS_DENIED);
        return new ResponseEntity<>(body, HttpStatus.FORBIDDEN);
    }

    /**
     * 403. The message is the literal "Access denied" unless the thrower opted
     * in with {@link ClientSafeAccessDeniedException}, whose contract is that
     * its message is written for the caller and discloses nothing across
     * tenants. Every other message — a {@code @PreAuthorize} refusal, or a
     * sentence composed deep in a service — stays in the log.
     */
    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<Object> handleAccessDenied(AccessDeniedException ex, WebRequest req) {
        log.warn("Access denied: {}", ex.getMessage());
        if (ex instanceof ClientSafeAccessDeniedException && ex.getMessage() != null) {
            // QA D1187 (round 22): a thrower may hand a bundle KEY; it is resolved
            // in the request locale here, and a resolved sentence passes unchanged.
            return buildErrorResponse(HttpStatus.FORBIDDEN, passThrough(ex.getMessage()), req);
        }
        // QA D2120/D2122: when the clinical gate (ClinicalActor.holdsOwnRole) is what refused,
        // say why in the caller's language. The code stays ACCESS_DENIED for every 403.
        String message = clinicalRefusalMessage(req);
        // The opaque default is localized now (D174), so clients that hid it by
        // comparing the English literal key on this code instead.
        Map<String, Object> body = errorBody(HttpStatus.FORBIDDEN, message, req);
        body.put(FIELD_CODE, CODE_ACCESS_DENIED);
        return new ResponseEntity<>(body, HttpStatus.FORBIDDEN);
    }

    /** The request path for a log line, with line breaks removed so a crafted URI cannot forge a log entry. */
    private static String logPath(WebRequest request) {
        return String.valueOf(com.example.hms.security.SensitivePaths.redact(request.getDescription(false))).replaceAll("[\r\n\t]", "_");
    }

    /**
     * QA D2120 review: the sentence of a 403. Only when ClinicalActor.holdsOwnRole is what refused
     * (it leaves its reason on the request) does the caller read why; any other refusal stays opaque.
     */
    private String clinicalRefusalMessage(WebRequest req) {
        String reason = req instanceof org.springframework.web.context.request.RequestAttributes attributes
            ? com.example.hms.security.ClinicalActor.refusalOf(attributes) : null;
        if (com.example.hms.security.ClinicalActor.REFUSED_IMPERSONATION.equals(reason)) {
            return localized("error.access.clinicalImpersonation",
                "A clinical action is not possible during an account takeover.");
        }
        if (com.example.hms.security.ClinicalActor.REFUSED_ROLE.equals(reason)) {
            return localized("error.access.clinicalRoleRequired",
                "This is a clinical action: it needs a clinical role you hold at this hospital.");
        }
        if (com.example.hms.security.ClinicalActor.REFUSED_DISPENSING.equals(reason)) {
            return localized("error.access.dispensingRoleRequired",
                "Dispensing a medicine needs a pharmacy role you hold at this hospital.");
        }
        if (com.example.hms.security.ClinicalActor.REFUSED_IMPERSONATION_ACT.equals(reason)) {
            return localized("error.access.supportSessionAct",
                "This action is not possible during a support session.");
        }
        if (com.example.hms.security.ClinicalActor.REFUSED_OWN_ROLE.equals(reason)) {
            return localized("error.access.ownRoleRequired",
                "This action needs a role you hold at this hospital.");
        }
        return localized("error.access.denied", "Access denied");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Object> handleMaxUploadSize(MaxUploadSizeExceededException ex, WebRequest request) {
        log.debug("File upload too large: {}", ex.getMessage());
        return buildErrorResponse(HttpStatus.PAYLOAD_TOO_LARGE,
            localized("error.upload.tooLarge", "File size exceeds the maximum allowed limit of {0}",
                com.example.hms.service.FileUploadService.maxUploadLabel()), request);
    }

    /**
     * The upload rate or a daily upload allowance is spent: 429 in the caller's
     * language, with Retry-After when a moment can be named. Without this
     * handler the catch-all answered it as a 500.
     */
    @ExceptionHandler(com.example.hms.upload.UploadLimitExceededException.class)
    public ResponseEntity<Object> handleUploadLimit(com.example.hms.upload.UploadLimitExceededException ex,
                                                    WebRequest request) {
        ResponseEntity<Object> refusal = buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(), request);
        if (ex.getRetryAfterSeconds() <= 0) {
            return refusal;
        }
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .header(org.springframework.http.HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
            .body(refusal.getBody());
    }

    /**
     * The malware scanner could not check the upload, so it was refused and
     * nothing was stored: 503 in the caller's language, with Retry-After.
     */
    @ExceptionHandler(com.example.hms.upload.UploadScanUnavailableException.class)
    public ResponseEntity<Object> handleUploadScanUnavailable(com.example.hms.upload.UploadScanUnavailableException ex,
                                                              WebRequest request) {
        ResponseEntity<Object> refusal = buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .header(org.springframework.http.HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
            .body(refusal.getBody());
    }


}
