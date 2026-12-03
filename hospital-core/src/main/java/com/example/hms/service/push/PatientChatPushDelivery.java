package com.example.hms.service.push;

import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.service.PatientChatPush;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Slf4j
public class PatientChatPushDelivery {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Executor executor;
    private final Map<String, MobilePushTransport> transports;
    private final EncryptedStringConverter encryption = new EncryptedStringConverter();

    public PatientChatPushDelivery(JdbcTemplate jdbc, PlatformTransactionManager manager,
                                   @Qualifier("patientChatPushExecutor") Executor executor,
                                   List<MobilePushTransport> transports) {
        this.jdbc = jdbc;
        this.executor = executor;
        this.transports = transports.stream().collect(Collectors.toUnmodifiableMap(MobilePushTransport::platform, Function.identity()));
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Keep provider I/O bounded and separate from Spring's default application executor.
    @Bean(defaultCandidate = false)
    static ThreadPoolTaskExecutor patientChatPushExecutor() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(2);
        pool.setMaxPoolSize(2);
        pool.setQueueCapacity(128);
        pool.setThreadNamePrefix("patient-chat-push-");
        return pool;
    }

    @TransactionalEventListener
    public void afterCommit(PatientChatPush event) {
        if (transports.isEmpty()) return;
        try {
            executor.execute(() -> deliver(event));
        } catch (RuntimeException unavailable) {
            log.warn("Patient push executor unavailable");
        }
    }

    private void deliver(PatientChatPush event) {
        try {
            var ids = jdbc.queryForList("SELECT installation_id FROM security.mobile_push_devices WHERE user_id = ?",
                    UUID.class, event.recipientId());
            for (UUID installation : ids) {
                if (Thread.currentThread().isInterrupted()) return;
                deliverToInstallation(event, installation);
            }
        } catch (RuntimeException unavailable) {
            log.warn("Patient push registration lookup unavailable");
        }
    }

    private void deliverToInstallation(PatientChatPush event, UUID installation) {
        try {
            transaction.executeWithoutResult(status -> deliverToCurrentOwner(event, installation));
        } catch (RuntimeException unavailable) {
            log.warn("Patient push installation lookup unavailable");
        }
    }

    private record Registration(String platform, String ciphertext) {}

    private void deliverToCurrentOwner(PatientChatPush event, UUID installation) {
        // Rotation, unregister and account switch update this row. Verify ownership and use the
        // current token under the same lock so a queued alert cannot follow a transferred install.
        var registrations = jdbc.query("SELECT platform, token_ciphertext FROM security.mobile_push_devices "
                        + "WHERE installation_id = ? AND user_id = ? FOR UPDATE",
                (row, index) -> new Registration(row.getString(1), row.getString(2)), installation, event.recipientId());
        if (registrations.isEmpty()) return;
        Registration registration = registrations.getFirst();
        MobilePushTransport transport = transports.get(registration.platform());
        if (transport == null) return;
        try {
            transport.send(encryption.convertToEntityAttribute(registration.ciphertext()), event.senderId());
        } catch (MobilePushTransport.UnregisteredDeviceException expired) {
            jdbc.update("DELETE FROM security.mobile_push_devices WHERE installation_id = ? AND user_id = ?",
                    installation, event.recipientId());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException unavailable) {
            // Provider exceptions can contain device tokens or authorization headers.
            log.warn("Patient push provider declined or could not receive a request ({})", transport.platform());
        }
    }
}
