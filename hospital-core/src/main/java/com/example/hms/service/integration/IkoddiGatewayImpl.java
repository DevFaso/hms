package com.example.hms.service.integration;

import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.utility.PhoneNumbers;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link IkoddiGateway} backed by Spring {@link RestClient}, following the
 * {@code DhisHttpClient} conventions: timeouts from properties, secrets from
 * env-injected config keys, package-private test constructor so unit tests can
 * bind a {@code MockRestServiceServer}. Remote failures surface as
 * {@link IllegalStateException} for callers to translate to business errors;
 * a channel with no credentials behind it surfaces as
 * {@link NotificationTransportUnavailableException} (503) instead, so a
 * deployment gap never reads to the user as a bad request.
 */
@Component
public class IkoddiGatewayImpl implements IkoddiGateway {

    private static final Logger LOG = LoggerFactory.getLogger(IkoddiGatewayImpl.class);

    // Fixed IKODDI v1 REST contract paths (the base URL is the configurable part).
    @SuppressWarnings("java:S1075")
    private static final String OTP_SEND_PATH = "/groups/{organizationId}/otp/{otpAppId}/{type}/{identity}";

    @SuppressWarnings("java:S1075")
    private static final String OTP_VERIFY_PATH = "/groups/{organizationId}/otp/{otpAppId}/verify";

    @SuppressWarnings("java:S1075")
    private static final String SMS_SEND_PATH = "/groups/{organizationId}/sms";

    private static final String API_KEY_HEADER = "x-api-key";

    private final RestClient restClient;
    private final boolean enabled;
    private final String apiKey;
    private final String organizationId;
    private final String otpAppId;
    private final String smsSender;
    private final String countryStringCode;
    private final String countryNumberCode;
    /** Non-production safety net: when set, only these numbers are texted (see {@link SmsRecipientAllowlist}). */
    private final SmsRecipientAllowlist allowlist;
    /** Dev-only QA switch: listed numbers fail as unreachable without a request (see {@link SmsSimulatedFailures}). */
    private final SmsSimulatedFailures simulatedFailures;

    @org.springframework.beans.factory.annotation.Autowired
    public IkoddiGatewayImpl(
        RestClient.Builder restClientBuilder,
        @Value("${app.ikoddi.enabled:false}") boolean enabled,
        @Value("${app.ikoddi.api-key:}") String apiKey,
        @Value("${app.ikoddi.base-url:https://api.ikoddi.com/api/v1}") String baseUrl,
        @Value("${app.ikoddi.organization-id:}") String organizationId,
        @Value("${app.ikoddi.otp-app-id:}") String otpAppId,
        @Value("${app.ikoddi.sms-sender:HMS}") String smsSender,
        @Value("${app.ikoddi.country-string-code:BF}") String countryStringCode,
        @Value("${app.ikoddi.country-number-code:226}") String countryNumberCode,
        @Value("${app.ikoddi.connect-timeout-ms:5000}") int connectTimeoutMs,
        @Value("${app.ikoddi.read-timeout-ms:15000}") int readTimeoutMs,
        @Value("${app.sms.recipient-allowlist:}") String recipientAllowlist,
        @Value("${app.sms.simulated-failure-recipients:}") String simulatedFailureRecipients,
        org.springframework.core.env.Environment environment
    ) {
        this.allowlist = SmsRecipientAllowlist.parse(recipientAllowlist, "IKODDI");
        this.simulatedFailures = SmsSimulatedFailures.parse(simulatedFailureRecipients, allowlist,
            environment.getActiveProfiles(), "IKODDI");
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        this.restClient = restClientBuilder.baseUrl(baseUrl).requestFactory(requestFactory).build();
        this.enabled = enabled;
        this.apiKey = apiKey;
        this.organizationId = organizationId;
        this.otpAppId = otpAppId;
        this.smsSender = smsSender;
        this.countryStringCode = countryStringCode;
        this.countryNumberCode = countryNumberCode;
    }

    /** Package-private test constructor: bind a MockRestServiceServer to the injected client. */
    IkoddiGatewayImpl(RestClient restClient, boolean enabled, String apiKey,
                      String organizationId, String otpAppId, String smsSender,
                      String countryStringCode, String countryNumberCode) {
        this(restClient, enabled, apiKey, organizationId, otpAppId, smsSender, countryStringCode, countryNumberCode,
            SmsRecipientAllowlist.unrestricted());
    }

    /** Package-private test constructor with a recipient allowlist. */
    @SuppressWarnings("java:S107")
    IkoddiGatewayImpl(RestClient restClient, boolean enabled, String apiKey,
                      String organizationId, String otpAppId, String smsSender,
                      String countryStringCode, String countryNumberCode, SmsRecipientAllowlist allowlist) {
        this(restClient, enabled, apiKey, organizationId, otpAppId, smsSender, countryStringCode, countryNumberCode,
            allowlist, SmsSimulatedFailures.none());
    }

    /** Package-private test constructor with a recipient allowlist and simulated failures. */
    @SuppressWarnings("java:S107")
    IkoddiGatewayImpl(RestClient restClient, boolean enabled, String apiKey,
                      String organizationId, String otpAppId, String smsSender,
                      String countryStringCode, String countryNumberCode, SmsRecipientAllowlist allowlist,
                      SmsSimulatedFailures simulatedFailures) {
        this.allowlist = allowlist;
        this.simulatedFailures = simulatedFailures == null ? SmsSimulatedFailures.none() : simulatedFailures;
        this.restClient = restClient;
        this.enabled = enabled;
        this.apiKey = apiKey;
        this.organizationId = organizationId;
        this.otpAppId = otpAppId;
        this.smsSender = smsSender;
        this.countryStringCode = countryStringCode;
        this.countryNumberCode = countryNumberCode;
    }

    /** The parsed simulation, shared with the Orange gateway so it is validated and logged once. */
    SmsSimulatedFailures simulatedFailures() {
        return simulatedFailures;
    }

    @Override
    public boolean simulatesFailure(String recipient) {
        if (recipient == null || recipient.isBlank() || simulatedFailures.size() == 0) {
            return false;
        }
        String e164 = "+" + toIkoddiIdentity(recipient);
        return allowlist.permits(e164) && simulatedFailures.simulates(e164);
    }

    @Override
    public boolean isConfigured() {
        return enabled
            && StringUtils.hasText(apiKey)
            && StringUtils.hasText(organizationId)
            && StringUtils.hasText(otpAppId);
    }

    @Override
    public OtpDispatch sendOtp(String identityE164, OtpChannel channel) {
        requireOtpConfigured();
        String identity = toIkoddiIdentity(identityE164);
        if (!allowlist.permits("+" + identity)) {
            allowlist.logRefused("IKODDI");
            throw new SmsRecipientNotAllowedException();
        }
        simulatedFailures.failIfAnySimulated(List.of("+" + identity), "IKODDI");
        try {
            IkoddiOtpResponse response = restClient
                .post()
                .uri(OTP_SEND_PATH, organizationId, otpAppId, channel.wireToken(), identity)
                .headers(headers -> headers.set(API_KEY_HEADER, apiKey))
                .retrieve()
                .body(IkoddiOtpResponse.class);
            if (response == null) {
                throw new IllegalStateException("IKODDI returned an empty OTP send response");
            }
            return new OtpDispatch(response.status(), response.otpToken());
        } catch (RestClientResponseException ex) {
            throw requestFailure("OTP send", ex);
        }
    }

    @Override
    public OtpVerification verifyOtp(String identityE164, String code, String verificationKey) {
        requireOtpConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("verificationKey", verificationKey);
        body.put("otp", code);
        body.put("identity", toIkoddiIdentity(identityE164));
        try {
            IkoddiOtpVerifyResponse response = restClient
                .post()
                .uri(OTP_VERIFY_PATH, organizationId, otpAppId)
                .headers(headers -> headers.set(API_KEY_HEADER, apiKey))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(IkoddiOtpVerifyResponse.class);
            if (response == null) {
                throw new IllegalStateException("IKODDI returned an empty OTP verify response");
            }
            return new OtpVerification(response.status(), response.message());
        } catch (RestClientResponseException ex) {
            throw requestFailure("OTP verify", ex);
        }
    }

    @Override
    public SmsDispatch sendSms(List<String> recipientsE164, String message, String campaignName) {
        requireSmsConfigured();
        // Recipient allowlist (dev/uat): a number not on it is never sent, whoever the caller is.
        List<String> recipients = new java.util.ArrayList<>();
        int refused = 0;
        for (String raw : recipientsE164) {
            String identity = toIkoddiIdentity(raw);
            if (allowlist.permits("+" + identity)) {
                recipients.add(identity);
            } else {
                allowlist.logRefused("IKODDI");
                refused++;
            }
        }
        if (recipients.isEmpty()) {
            throw new SmsRecipientNotAllowedException();
        }
        // Dev QA only, after the allowlist: a simulated number fails the send as unreachable, unsent.
        simulatedFailures.failIfAnySimulated(recipients.stream().map(identity -> "+" + identity).toList(), "IKODDI");
        boolean allSent = refused == 0;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sentTo", recipients);
        body.put("message", smsSafe(SmsTextNormalizer.normalize(message)));
        body.put("from", smsSender);
        if (StringUtils.hasText(campaignName)) {
            body.put("smsBroadCast", campaignName);
        }
        body.put("countryStringCode", countryStringCode);
        body.put("countryNumberCode", countryNumberCode);
        body.put("messageType", "sms");
        try {
            String response = restClient
                .post()
                .uri(SMS_SEND_PATH, organizationId)
                .headers(headers -> headers.set(API_KEY_HEADER, apiKey))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
            // Not all accepted when the allowlist held some recipients back.
            return new SmsDispatch(allSent, response);
        } catch (RestClientResponseException ex) {
            throw smsSendFailure(ex);
        } catch (RestClientException ex) {
            // A timeout or a broken connection: the request may have reached IKODDI and been
            // accepted and charged. Classified like Orange: the outcome is unknown, never resent.
            LOG.warn("IKODDI SMS send got no usable answer ({}); acceptance is unknown and it is not resent",
                ex.getClass().getSimpleName());
            throw new IllegalStateException(SmsFailureKeys.UNKNOWN_OUTCOME);
        }
    }

    /**
     * A send IKODDI answered with an error status, classified exactly like Orange's
     * ({@link SmsFailureKeys#ofStatus}): 401/403 refused credentials, 5xx an unknown outcome (the
     * message may have gone out), any other 4xx a refusal. No cause is attached: Spring's message
     * quotes the response body, which can hold the number.
     */
    private IllegalStateException smsSendFailure(RestClientResponseException ex) {
        LOG.warn("IKODDI SMS refused with HTTP status {}", ex.getStatusCode().value());
        int status = ex.getStatusCode().value();
        return new SmsFailureKeys.ProviderFailure(SmsFailureKeys.ofStatus(status), status);
    }

    /**
     * The missing-property list goes to the log, not to the caller: this used
     * to throw IllegalStateException, which the global handler renders as a
     * 400 carrying the exception message verbatim — so a receptionist who
     * pressed "Send code" was shown "Set app.ikoddi.enabled plus api-key,
     * organization-id and otp-app-id".
     */
    private void requireOtpConfigured() {
        if (!isConfigured()) {
            LOG.warn("IKODDI OTP unavailable — enabled={}, api-key={}, organization-id={}, otp-app-id={}. "
                    + "Set app.ikoddi.enabled=true plus the three credentials to enable phone verification.",
                enabled, present(apiKey), present(organizationId), present(otpAppId));
            throw new NotificationTransportUnavailableException(
                "SMS verification is unavailable right now. Continue without verifying the phone, "
                    + "or contact your administrator.");
        }
    }

    private void requireSmsConfigured() {
        if (!enabled || !StringUtils.hasText(apiKey) || !StringUtils.hasText(organizationId)) {
            LOG.warn("IKODDI SMS unavailable — enabled={}, api-key={}, organization-id={}. "
                    + "Set app.ikoddi.enabled=true plus the credentials to enable outbound SMS.",
                enabled, present(apiKey), present(organizationId));
            throw new NotificationTransportUnavailableException(
                "Text messaging is unavailable right now.");
        }
    }

    /** Log-safe presence marker — never the credential itself. */
    private static String present(String value) {
        return StringUtils.hasText(value) ? "set" : "MISSING";
    }

    private IllegalStateException requestFailure(String operation, RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        LOG.warn("IKODDI {} request refused with HTTP status {}", operation, status);
        return new IllegalStateException("IKODDI " + operation + " request failed with status " + status);
    }

    /**
     * IKODDI addresses recipients by the international number without the leading
     * {@code +} (its examples use {@code 22670707070}). HMS stores phone numbers
     * exactly as typed at the desk ("70 70 70 70", "0022670707070", …), so the
     * gateway is the one place that guarantees wire format: digits only, {@code 00}
     * prefix stripped, and local-format numbers (≤ 10 digits) given the configured
     * country code.
     */
    private String toIkoddiIdentity(String rawPhone) {
        if (rawPhone == null) {
            return null;
        }
        // Shared with the inbound side (PartnerExchangeService): a reply from
        // the number this sent to must compare equal to the stored number.
        return PhoneNumbers.toInternationalDigits(rawPhone, countryNumberCode);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record IkoddiOtpResponse(int status, String otpToken) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record IkoddiOtpVerifyResponse(int status, String message) {}

    /**
     * Operator-safe text. « à » is the last slot (0x7F) of the GSM-7 alphabet,
     * which some operators' SMS centres treat as DEL and drop: a test text
     * through Ikoddi arrived as « Patient(e)  Centre Médical » (2026-12-01).
     * Texts write it « a »; every other accent arrives intact.
     */
    static String smsSafe(String message) {
        return message == null ? null : message.replace('à', 'a').replace('À', 'A');
    }
}
