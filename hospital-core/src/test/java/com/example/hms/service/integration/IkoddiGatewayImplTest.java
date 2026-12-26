package com.example.hms.service.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import com.example.hms.exception.NotificationTransportUnavailableException;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.POST;

@DisplayName("IkoddiGatewayImpl")
class IkoddiGatewayImplTest {

    private MockRestServiceServer server;
    private IkoddiGatewayImpl gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new IkoddiGatewayImpl(builder.build(), true, "key-123",
            "org-1", "otp-app-1", "HMS", "BF", "226");
    }

    @Test
    @DisplayName("sendOtp posts to the sms channel path with the api key and strips the leading +")
    void sendOtpPostsWithApiKey() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/otp/otp-app-1/sms/22670707070"))
            .andExpect(method(POST))
            .andExpect(header("x-api-key", "key-123"))
            .andRespond(withSuccess("{\"status\":0,\"otpToken\":\"tok-1\"}", MediaType.APPLICATION_JSON));

        IkoddiGateway.OtpDispatch dispatch = gateway.sendOtp("+22670707070", IkoddiGateway.OtpChannel.SMS);

        assertThat(dispatch.accepted()).isTrue();
        assertThat(dispatch.otpToken()).isEqualTo("tok-1");
        server.verify();
    }

    @Test
    @DisplayName("verifyOtp posts verificationKey + code and reports a non-zero status as no match")
    void verifyOtpReportsMismatch() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/otp/otp-app-1/verify"))
            .andExpect(method(POST))
            .andExpect(header("x-api-key", "key-123"))
            .andExpect(jsonPath("$.verificationKey").value("tok-1"))
            .andExpect(jsonPath("$.otp").value("123456"))
            .andExpect(jsonPath("$.identity").value("22670707070"))
            .andRespond(withSuccess("{\"status\":1,\"message\":\"OTP mismatch\"}", MediaType.APPLICATION_JSON));

        IkoddiGateway.OtpVerification verification = gateway.verifyOtp("+22670707070", "123456", "tok-1");

        assertThat(verification.matched()).isFalse();
        server.verify();
    }

    @Test
    @DisplayName("sendSms normalizes desk-typed local formats to the IKODDI identity")
    void sendSmsNormalizesLocalFormats() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andExpect(method(POST))
            .andExpect(jsonPath("$.sentTo[0]").value("22670707070"))
            .andExpect(jsonPath("$.sentTo[1]").value("22670707070"))
            .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        // "70 70 70 70" (local, spaced) and "00226-70-70-70-70" (00-prefixed, dashed)
        gateway.sendSms(List.of("70 70 70 70", "00226-70-70-70-70"), "Bonjour", null);

        server.verify();
    }

    @Test
    @DisplayName("sendSms posts recipients, sender and country routing fields")
    void sendSmsPostsRoutingFields() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andExpect(method(POST))
            .andExpect(jsonPath("$.sentTo[0]").value("22670707070"))
            .andExpect(jsonPath("$.from").value("HMS"))
            .andExpect(jsonPath("$.countryStringCode").value("BF"))
            .andExpect(jsonPath("$.countryNumberCode").value("226"))
            .andExpect(jsonPath("$.messageType").value("sms"))
            .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        IkoddiGateway.SmsDispatch dispatch = gateway.sendSms(List.of("+22670707070"), "Bonjour", null);

        assertThat(dispatch.delivered()).isTrue();
        server.verify();
    }

    @Test
    @DisplayName("unconfigured gateway refuses OTP calls without leaking property names to the caller")
    void unconfiguredGatewayRefuses() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        IkoddiGatewayImpl unconfigured = new IkoddiGatewayImpl(builder.build(), false, "",
            "", "", "HMS", "BF", "226");

        assertThat(unconfigured.isConfigured()).isFalse();
        // 503, not 400: the deployment is incomplete, the caller did nothing
        // wrong. And the message reaches a receptionist's screen verbatim, so
        // it must read as guidance — never "Set app.ikoddi.enabled plus
        // api-key, organization-id and otp-app-id", which is what it used to say.
        assertThatThrownBy(() -> unconfigured.sendOtp("+22670707070", IkoddiGateway.OtpChannel.SMS))
            .isInstanceOf(NotificationTransportUnavailableException.class)
            .hasMessageContaining("unavailable")
            .hasMessageNotContaining("app.ikoddi")
            .hasMessageNotContaining("api-key");
    }

    @Test
    @DisplayName("unconfigured gateway refuses SMS sends the same way")
    void unconfiguredGatewayRefusesSms() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        IkoddiGatewayImpl unconfigured = new IkoddiGatewayImpl(builder.build(), false, "",
            "", "", "HMS", "BF", "226");

        assertThatThrownBy(() ->
            unconfigured.sendSms(java.util.List.of("+22670707070"), "hello", null))
            .isInstanceOf(NotificationTransportUnavailableException.class)
            .hasMessageNotContaining("app.ikoddi");
    }

    @Test
    @DisplayName("A refused SMS preserves the provider status without the response body")
    void aRefusedSmsKeepsItsStatus() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withBadRequest()
                .body("{\"message\":\"Sender HMS is not approved\",\"sentTo\":[\"22670000101\"]}")
                .contentType(MediaType.APPLICATION_JSON));

        List<String> recipients = List.of("+22670000101");
        assertThatThrownBy(() -> gateway.sendSms(recipients, "code 123456", null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(SmsFailureKeys.REJECTED)
            .hasMessageNotContaining("22670000101")
            .isInstanceOfSatisfying(SmsFailureKeys.ProviderFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        server.verify();
    }

    @Test
    @DisplayName("a 5xx answer is an unknown outcome: the message may have gone out, it is never resent")
    void serverErrorIsAnUnknownOutcome() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());

        List<String> recipients = List.of("+22670000101");
        assertThatThrownBy(() -> gateway.sendSms(recipients, "Bonjour", null))
            .isInstanceOf(IllegalStateException.class).hasMessage(SmsFailureKeys.UNKNOWN_OUTCOME);
        server.verify();
    }

    @Test
    @DisplayName("a timeout is an unknown outcome")
    void timeoutIsAnUnknownOutcome() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withException(new java.net.SocketTimeoutException("Read timed out")));

        List<String> recipients = List.of("+22670000101");
        assertThatThrownBy(() -> gateway.sendSms(recipients, "Bonjour", null))
            .isInstanceOf(IllegalStateException.class).hasMessage(SmsFailureKeys.UNKNOWN_OUTCOME);
        server.verify();
    }

    @Test
    @DisplayName("a 401 is refused credentials: nothing was accepted")
    void unauthorizedIsAuthFailed() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(org.springframework.http.HttpStatus.UNAUTHORIZED));

        List<String> recipients = List.of("+22670000101");
        assertThatThrownBy(() -> gateway.sendSms(recipients, "Bonjour", null))
            .isInstanceOf(IllegalStateException.class).hasMessage(SmsFailureKeys.AUTH_FAILED);
        server.verify();
    }

    @Test
    void otpRefusalDoesNotExposeProviderResponseBodyOrCause() {
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/otp/otp-app-1/verify"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest()
                .body("Recipient +22670000101 code 123456"));
        assertThatThrownBy(() -> gateway.verifyOtp("+22670000101", "123456", "example"))
            .hasMessage("IKODDI OTP verify request failed with status 400").hasNoCause();
        server.verify();
    }

    @Test
    @DisplayName("credentials present but the switch left off still counts as unavailable")
    void enabledFlagIsRequired() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        IkoddiGatewayImpl offSwitch = new IkoddiGatewayImpl(builder.build(), false, "key",
            "org", "otp-app", "HMS", "BF", "226");

        // The exact deployment state on dev and prod when this was written:
        // every credential set, IKODDI_ENABLED never added.
        assertThat(offSwitch.isConfigured()).isFalse();
        assertThatThrownBy(() -> offSwitch.sendOtp("+22670707070", IkoddiGateway.OtpChannel.SMS))
            .isInstanceOf(NotificationTransportUnavailableException.class);
    }

    @Test
    @DisplayName("recipient allowlist: IKODDI sends neither an SMS nor a remote code to an unlisted number")
    void allowlistRefusesUnlisted() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer noCalls = MockRestServiceServer.bindTo(builder).build();
        IkoddiGatewayImpl restricted = new IkoddiGatewayImpl(builder.build(), true, "key-123", "org-1", "otp-app-1",
            "HMS", "BF", "226", SmsRecipientAllowlist.parse("+22670707070", "IKODDI"));

        assertThatThrownBy(() -> restricted.sendSms(List.of("+22670707071"), "Bonjour", null))
            .isInstanceOf(SmsRecipientNotAllowedException.class)
            .hasMessage(SmsRecipientAllowlist.KEY_NOT_ALLOWLISTED);
        assertThatThrownBy(() -> restricted.sendOtp("70 70 70 71", IkoddiGateway.OtpChannel.SMS))
            .isInstanceOf(SmsRecipientNotAllowedException.class)
            .hasMessage(SmsRecipientAllowlist.KEY_NOT_ALLOWLISTED);
        noCalls.verify();
    }

    @Test
    @DisplayName("recipient allowlist: IKODDI keeps only the listed numbers of a batch and reports the rest")
    void allowlistFiltersBatch() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer one = MockRestServiceServer.bindTo(builder).build();
        one.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andExpect(jsonPath("$.sentTo.length()").value(1))
            .andExpect(jsonPath("$.sentTo[0]").value("22670707070"))
            .andRespond(withSuccess("{\"status\":0}", MediaType.APPLICATION_JSON));
        IkoddiGatewayImpl restricted = new IkoddiGatewayImpl(builder.build(), true, "key-123", "org-1", "otp-app-1",
            "HMS", "BF", "226", SmsRecipientAllowlist.parse("+22670707070", "IKODDI"));

        IkoddiGateway.SmsDispatch dispatch = restricted.sendSms(List.of("+22670707070", "+22670707071"), "a", null);

        assertThat(dispatch.delivered()).isFalse();
        one.verify();
    }

    @Test
    @DisplayName("simulated failure (dev QA): no request to IKODDI, the send fails as provider-unreachable")
    void simulatedFailureSendsNothing() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer noCalls = MockRestServiceServer.bindTo(builder).build();
        SmsRecipientAllowlist allowlist = SmsRecipientAllowlist.parse("+22600000001,+22600000002", "IKODDI");
        IkoddiGatewayImpl simulating = simulatingGateway(builder, allowlist);
        List<String> recipients = List.of("+226 00 00 00 01");

        assertThatThrownBy(() -> simulating.sendSms(recipients, "Bonjour", null))
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessage(SmsFailureKeys.UNREACHABLE);
        assertThatThrownBy(() -> simulating.sendOtp("+22600000001", IkoddiGateway.OtpChannel.SMS))
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessage(SmsFailureKeys.UNREACHABLE);
        noCalls.verify();
    }

    @Test
    @DisplayName("simulated failure (dev QA): the allowlist is checked first, and an allowlisted number is unaffected")
    void simulatedFailureKeepsTheAllowlistFirst() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer one = MockRestServiceServer.bindTo(builder).build();
        one.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andExpect(jsonPath("$.sentTo[0]").value("22600000002"))
            .andRespond(withSuccess("{\"status\":0}", MediaType.APPLICATION_JSON));
        SmsRecipientAllowlist allowlist = SmsRecipientAllowlist.parse("+22600000002", "IKODDI");
        // +22600000001 is simulated but NOT allowlisted: the allowlist refuses it, nothing fails as unreachable.
        IkoddiGatewayImpl simulating = simulatingGateway(builder, allowlist);
        List<String> refused = List.of("+22600000001");

        assertThatThrownBy(() -> simulating.sendSms(refused, "a", null))
            .isInstanceOf(SmsRecipientNotAllowedException.class);
        assertThat(simulating.sendSms(List.of("+22600000002"), "a", null).delivered()).isTrue();
        one.verify();
    }

    @Test
    @DisplayName("simulated failure (dev QA): simulatesFailure answers true exactly for a number the send would fail")
    void simulatesFailureMatchesTheSend() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        SmsRecipientAllowlist allowlist = SmsRecipientAllowlist.parse("+22600000001,+22600000002", "IKODDI");
        IkoddiGatewayImpl simulating = simulatingGateway(builder, allowlist);

        assertThat(simulating.simulatesFailure("+22600000001")).isTrue();
        assertThat(simulating.simulatesFailure("+226 00 00 00 01")).as("same normalisation as the send").isTrue();
        assertThat(simulating.simulatesFailure("+22600000002")).as("allowlisted, not simulated").isFalse();
        assertThat(simulating.simulatesFailure("")).isFalse();
        assertThat(simulating.simulatesFailure(null)).isFalse();
        // Simulated but not allowlisted: the allowlist refuses the send, it is not a simulated failure.
        IkoddiGatewayImpl notAllowlisted = simulatingGateway(builder,
            SmsRecipientAllowlist.parse("+22600000002", "IKODDI"));
        assertThat(notAllowlisted.simulatesFailure("+22600000001")).isFalse();
        // The switch off: nothing is simulated.
        assertThat(new IkoddiGatewayImpl(builder.build(), true, "key-123", "org-1", "otp-app-1", "HMS", "BF", "226",
            allowlist, SmsSimulatedFailures.none()).simulatesFailure("+22600000001")).isFalse();
    }

    /** A gateway on {@code builder} where +22600000001 is simulated as failing. */
    private static IkoddiGatewayImpl simulatingGateway(RestClient.Builder builder, SmsRecipientAllowlist allowlist) {
        return new IkoddiGatewayImpl(builder.build(), true, "key-123", "org-1", "otp-app-1", "HMS", "BF", "226",
            allowlist, SmsSimulatedFailures.parse("+22600000001", allowlist, new String[] {"dev"}, "IKODDI"));
    }

    @Test
    @DisplayName("D5800: IKODDI only receives normalised text, never an ô or a guillemet")
    void providerReceivesNormalisedText() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://ikoddi.test/api/v1/groups/org-1/sms"))
            .andExpect(jsonPath("$.message").value("Contactez l'hopital. Répondez \" 1 \" a Gué"))
            .andRespond(withSuccess("{\"status\":0}", MediaType.APPLICATION_JSON));
        IkoddiGatewayImpl gateway = new IkoddiGatewayImpl(builder.build(), true, "key-123", "org-1", "otp-app-1",
            "HMS", "BF", "226", SmsRecipientAllowlist.unrestricted());

        gateway.sendSms(List.of("+22670707070"), "Contactez l’hôpital. Répondez « 1 » à Gué", null);

        server.verify();
    }

    @org.junit.jupiter.api.Test
    void textsWriteTheGraveAOperatorsDrop() {
        org.assertj.core.api.Assertions.assertThat(
                IkoddiGatewayImpl.smsSafe("inscrit(e) comme Patient(e) à Centre. À bientôt, envoyé à : +226"))
            .isEqualTo("inscrit(e) comme Patient(e) a Centre. A bientôt, envoyé a : +226");
        org.assertj.core.api.Assertions.assertThat(IkoddiGatewayImpl.smsSafe(null)).isNull();
    }
}
