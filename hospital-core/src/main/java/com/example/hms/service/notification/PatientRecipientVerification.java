package com.example.hms.service.notification;

import com.example.hms.enums.NotificationChannel;
import com.example.hms.model.Patient;
import com.example.hms.service.integration.SimulatedSmsFailureCheck;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import java.util.Locale;

/**
 * Fail closed for every external patient notice, including generic result-available notices.
 *
 * <p>Every SMS verification decision goes through {@link #allows}: the message gate (now and
 * after commit, through {@link PatientRecipientCurrentCheck}), the delivery-ledger renderer and
 * the verification status view.
 */
@Component
public class PatientRecipientVerification {

    /**
     * The active SMS gateway's read-only view of its dev-only simulated-failure list (no send
     * capability); absent in unit tests.
     */
    private final ObjectProvider<SimulatedSmsFailureCheck> smsGateway;

    @Autowired
    public PatientRecipientVerification(ObjectProvider<SimulatedSmsFailureCheck> smsGateway) {
        this.smsGateway = smsGateway;
    }

    /** Without an SMS gateway: no number is simulated, only real verification counts. */
    public PatientRecipientVerification() {
        this.smsGateway = null;
    }

    public boolean allows(Patient patient, NotificationChannel channel, String recipient) {
        if (patient == null || !StringUtils.hasText(recipient)) return false;
        if (channel == NotificationChannel.SMS && simulatedFailure(patient, recipient)) return true;
        String proof = channel == NotificationChannel.SMS ? patient.getVerifiedSmsRecipient()
            : channel == NotificationChannel.EMAIL ? patient.getVerifiedEmailRecipient() : null;
        String current = channel == NotificationChannel.SMS ? patient.getPhoneNumberPrimary() : patient.getEmail();
        return StringUtils.hasText(proof) && normalize(proof, channel).equals(normalize(recipient, channel))
            && normalize(proof, channel).equals(normalize(current, channel));
    }

    /**
     * Dev QA (go-live K3): the patient's own current number is on the active
     * {@code app.sms.simulated-failure-recipients} list. Verification texts a code to the number,
     * which can never arrive at a simulated number, so without this every notice to it would be
     * SKIPPED as RECIPIENT_UNVERIFIED and QA could never reach RETRYING, FAILED or the operator
     * retry.
     *
     * <p>Counting it as verified is safe only because nothing is ever delivered to a simulated
     * number: the gateway answers true only for a number that passes its recipient allowlist and
     * then fails every send as provider-unreachable before any request to the provider. The list is
     * read from the gateway itself (parsed once there), so this and the send agree on the number.
     * It is empty outside dev: startup is refused when it is set under a production profile or with
     * an empty allowlist. A number not on the list still needs real verification, and e-mail is
     * unaffected.
     */
    private boolean simulatedFailure(Patient patient, String recipient) {
        if (smsGateway == null) return false;
        String current = patient.getPhoneNumberPrimary();
        if (!normalize(recipient, NotificationChannel.SMS).equals(normalize(current, NotificationChannel.SMS))) {
            return false;
        }
        // The @Primary gateway (Orange) or the only one (IKODDI); none or an ambiguous set: not simulated.
        SimulatedSmsFailureCheck gateway = smsGateway.getIfUnique();
        return gateway != null && gateway.simulatesFailure(recipient);
    }

    static String normalize(String value, NotificationChannel channel) {
        if (value == null) return "";
        // Exact identity except presentation whitespace/case; never guess a phone's country.
        return channel == NotificationChannel.EMAIL ? value.strip().toLowerCase(Locale.ROOT)
            : value.replaceAll("[\\s()\\-]", "");
    }
}
