package com.example.hms.repository;

import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.testsupport.SourceScan;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S1750-14: a second insurer claim on one dispense is refused because both requests take the dispense row's lock
 * first. {@code PharmacyClaimServiceImplTest} runs one request at a time, so it stays green when the lock is gone.
 * The same holds for every finder whose name promises a lock: its callers rely on it and no mock can see it missing.
 */
@DisplayName("A finder whose name promises a row lock takes one")
class LockingFinderNameGuardTest {

    private static final Path MAIN = Path.of("src/main/java");
    /** findLockedById, findLocked, findWithLockById, findByIdForUpdate, findForUpdate ... */
    private static final Pattern PROMISES_LOCK = Pattern.compile("\\w*(?:Locked|WithLock|ForUpdate)(?![a-z])\\w*");

    @Test
    @DisplayName("S1750-14: the dispense read before an insurer claim or a payment is locked for writing")
    void theDispenseIsLockedForWriting() throws NoSuchMethodException {
        Lock lock = DispenseRepository.class.getMethod("findLockedById", UUID.class).getAnnotation(Lock.class);

        assertThat(lock).as("@Lock on DispenseRepository.findLockedById").isNotNull();
        assertThat(lock.value()).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void everyFinderNamedAsLockingTakesAWriteLock() throws Exception {
        List<String> checked = new ArrayList<>();
        List<String> offenders = new ArrayList<>();
        for (Class<?> repository : repositories()) {
            for (Method method : repository.getDeclaredMethods()) {
                if (method.isSynthetic() || !PROMISES_LOCK.matcher(method.getName()).matches()) {
                    continue;
                }
                String name = repository.getSimpleName() + "." + method.getName();
                checked.add(name);
                if (!takesWriteLock(method)) {
                    offenders.add(name);
                }
            }
        }
        assertThat(checked).as("the scan finds the locking finders").contains(
            "DispenseRepository.findLockedById", "LabOrderRepository.findWithLockById",
            "PrescriptionRepository.findByIdForUpdate");
        assertThat(offenders)
            .as("finders named as locking without @Lock(PESSIMISTIC_WRITE) or a native FOR UPDATE" + SourceScan.MANDATE)
            .isEmpty();
    }

    private static boolean takesWriteLock(Method method) {
        Lock lock = method.getAnnotation(Lock.class);
        if (lock != null) {
            return lock.value() == LockModeType.PESSIMISTIC_WRITE
                || lock.value() == LockModeType.PESSIMISTIC_FORCE_INCREMENT;
        }
        Query query = method.getAnnotation(Query.class);
        return query != null && query.nativeQuery()
            && query.value().toUpperCase(Locale.ROOT).contains("FOR UPDATE");
    }

    private static List<Class<?>> repositories() throws IOException, ClassNotFoundException {
        List<Class<?>> found = new ArrayList<>();
        try (var files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith("Repository.java")).toList()) {
                String name = MAIN.relativize(file).toString().replace('\\', '/').replace('/', '.');
                found.add(Class.forName(name.substring(0, name.length() - ".java".length()), false,
                    LockingFinderNameGuardTest.class.getClassLoader()));
            }
        }
        return found;
    }
}
