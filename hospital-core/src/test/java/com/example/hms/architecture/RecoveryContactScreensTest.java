package com.example.hms.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecoveryContactScreensTest {
    @Test
    void existingContactsCanBeVerifiedWithoutOfferingEdits() throws IOException {
        for (String screen : List.of(
                "../patient-android-app/app/src/main/java/com/bitnesttechs/hms/patient/features/account/RecoveryContactsScreen.kt",
                "../patient-ios-app/MediHubPatient/Features/Profile/RecoveryContactsView.swift")) {
            assertThat(Files.readString(Path.of(screen))).as(screen)
                .contains("recovery_confirm")
                .doesNotContain("recovery_add", "recovery_remove", "saveRecoveryContacts(", "service.save(");
        }
    }
}
