package com.example.hms.architecture;

import com.example.hms.controller.DrugInteractionAdminController;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The drug-interaction list has no hospital column: it is one list for every hospital. A write endpoint added
 * to {@link DrugInteractionAdminController} must be the platform administrator's alone; a hospital role
 * writing here would change what every other hospital is warned about.
 *
 * <p>Fails when a write endpoint carries no {@code @PreAuthorize}, or one other than the platform-only
 * expression, and when a request mapping is not a plain GET (a bare {@code @RequestMapping} answers every verb).
 */
class DrugInteractionWriteRolesGuardTest {

    private static final String PLATFORM_ONLY = "hasAuthority('ROLE_SUPER_ADMIN')";

    @Test
    void everyWriteEndpointIsPlatformOnly() {
        List<String> offenders = new ArrayList<>();
        int writes = 0;
        for (Method method : DrugInteractionAdminController.class.getDeclaredMethods()) {
            if (!isWrite(method)) {
                continue;
            }
            writes++;
            PreAuthorize gate = method.getAnnotation(PreAuthorize.class);
            if (gate == null || !PLATFORM_ONLY.equals(gate.value().strip())) {
                offenders.add(method.getName() + " -> " + (gate == null ? "no @PreAuthorize" : gate.value()));
            }
        }
        assertThat(writes).as("create, update, deactivate and reactivate are found").isGreaterThanOrEqualTo(4);
        assertThat(offenders)
            .as("write endpoints of the shared interaction list must be %s", PLATFORM_ONLY)
            .isEmpty();
    }

    @Test
    void theClassGrantsNothingOfItsOwn() {
        // A class-level gate would be the one a new method without its own annotation inherits.
        assertThat(DrugInteractionAdminController.class.getAnnotation(PreAuthorize.class)).isNull();
    }

    private static boolean isWrite(Method method) {
        if (method.isAnnotationPresent(PostMapping.class) || method.isAnnotationPresent(PutMapping.class)
            || method.isAnnotationPresent(PatchMapping.class) || method.isAnnotationPresent(DeleteMapping.class)) {
            return true;
        }
        RequestMapping mapping = method.getAnnotation(RequestMapping.class);
        if (mapping != null) {
            RequestMethod[] verbs = mapping.method();
            return verbs.length == 0 || Arrays.stream(verbs).anyMatch(v -> v != RequestMethod.GET);
        }
        return false;
    }
}
