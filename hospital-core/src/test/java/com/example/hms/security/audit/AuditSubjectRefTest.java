package com.example.hms.security.audit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** How an audit row's text is stored: placeholders become references, and only the audit service writes one. */
class AuditSubjectRefTest {

    private final UUID patient = UUID.randomUUID();
    private final UUID account = UUID.randomUUID();

    @Test
    @DisplayName("each placeholder becomes the reference to the id the emitter gave")
    void placeholdersBecomeReferences() {
        assertThat(AuditSubjectRef.stored(
            AuditSubjectRef.PATIENT + " / " + AuditSubjectRef.USER + " / " + AuditSubjectRef.USERNAME,
            patient, account))
            .isEqualTo("{patient:" + patient + "} / {user:" + account + "} / {username:" + account + "}");
    }

    @Test
    @DisplayName("text without a brace is returned as it is")
    void plainTextIsUntouched() {
        String plain = "Invoice cancelled with a recorded reason";
        assertThat(AuditSubjectRef.stored(plain, patient, account)).isSameAs(plain);
        assertThat(AuditSubjectRef.stored(null, patient, account)).isNull();
    }

    @Test
    @DisplayName("a reference that arrives already written is defused, whatever the id")
    void aReferenceAlreadyWrittenIsDefused() {
        String typed = "{patient:" + patient + "}{user:" + account + "}{username:" + account + "}";

        String stored = AuditSubjectRef.stored(typed, patient, account);

        assertThat(AuditSubjectRef.hasReference(stored)).isFalse();
        assertThat(stored).isEqualTo("(patient:" + patient + "}(user:" + account + "}(username:" + account + "}");
    }

    @Test
    @DisplayName("a JSON document keeps its braces: only a reference is touched")
    void jsonKeepsItsBraces() {
        String json = "{\"reason\":\"STAFF_DEACTIVATED\",\"nested\":{\"a\":1}}";
        assertThat(AuditSubjectRef.stored(json, patient, account)).isEqualTo(json);
    }

    @Test
    @DisplayName("a placeholder with no id reads as unknown")
    void placeholderWithoutAnId() {
        assertThat(AuditSubjectRef.stored("for " + AuditSubjectRef.PATIENT, null, null)).isEqualTo("for unknown patient");
        assertThat(AuditSubjectRef.stored("to " + AuditSubjectRef.USER, patient, null)).isEqualTo("to unknown user");
    }
}
