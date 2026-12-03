package com.example.hms.service;

import com.example.hms.controller.MobilePushDeviceController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import static org.junit.jupiter.api.Assertions.*;

class MobileRegistrationPolicyTest {
    @Test void registeringAnInstallationRequiresPatientAuthority() {
        var method = Arrays.stream(MobilePushDeviceController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("register")).findFirst().orElseThrow();
        var rule = method.getAnnotation(PreAuthorize.class);
        assertNotNull(rule);
        assertEquals("hasAuthority('ROLE_PATIENT')", rule.value());
    }

    @Test void mobileDeviceChangeSetIsDeclaredOnlyOnceInTheChangelogText() throws Exception {
        var path = Path.of("src/main/resources/db/migration/changelog.xml");
        String xml = Files.readString(path);
        assertEquals(1, xml.split("id=\"V506-mobile-push-devices\"", -1).length - 1);
    }
}
