package com.example.hms.service.push;

import com.example.hms.service.PatientChatPush;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatientChatPushDeliveryTest {
    @Test void deliveryStartsWithoutAnApplicationTaskExecutor() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));
            context.register(PatientChatPushDelivery.class);
            context.refresh();
            assertNotNull(context.getBean(PatientChatPushDelivery.class));
        }
    }

    @Test void recipientDevicesAreResolvedAfterCommitUsingCurrentOwnershipAndTokens() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("create schema security");
        jdbc.execute("create table security.mobile_push_devices (installation_id uuid primary key, user_id uuid, "
                + "platform varchar(8), token_ciphertext varchar(100))");
        UUID recipient = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        UUID android = UUID.randomUUID();
        UUID ios = UUID.randomUUID();
        UUID removed = UUID.randomUUID();
        UUID transferred = UUID.randomUUID();
        String insert = "insert into security.mobile_push_devices values (?, ?, ?, ?)";
        jdbc.update(insert, android, recipient, "ANDROID", "old");
        jdbc.update(insert, ios, recipient, "IOS", "ios-fixture");
        jdbc.update(insert, transferred, recipient, "IOS", "transferred");
        jdbc.update(insert, removed, recipient, "ANDROID", "removed");
        var queue = new ArrayDeque<Runnable>();
        var received = new ArrayList<String>();
        var manager = new DataSourceTransactionManager(source);
        var delivery = new PatientChatPushDelivery(jdbc, manager, queue::add,
                List.of(simulated("ANDROID", received, sender), simulated("IOS", received, sender)));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(PatientChatPushDelivery.class, () -> delivery);
            context.refresh();
            var transaction = new TransactionTemplate(manager);
            var event = new PatientChatPush(recipient, sender);
            transaction.executeWithoutResult(status -> {
                context.publishEvent(event);
                status.setRollbackOnly();
            });
            assertTrue(queue.isEmpty());
            transaction.executeWithoutResult(status -> {
                context.publishEvent(event);
                assertTrue(queue.isEmpty());
            });
            assertEquals(1, queue.size());
        }
        assertTrue(received.isEmpty());
        jdbc.update("update security.mobile_push_devices set token_ciphertext='new' where installation_id=?", android);
        jdbc.update("update security.mobile_push_devices set user_id=? where installation_id=?", sender, transferred);
        jdbc.update("delete from security.mobile_push_devices where installation_id=?", removed);
        queue.remove().run();
        assertEquals(List.of("ANDROID/new", "IOS/ios-fixture"), received.stream().sorted().toList());
    }

    @Test void anUnavailableWorkerCannotFailTheCommittedChat() {
        var jdbc = mock(JdbcTemplate.class);
        var manager = mock(PlatformTransactionManager.class);
        var provider = simulated("IOS", new ArrayList<>(), UUID.randomUUID());
        var event = new PatientChatPush(UUID.randomUUID(), UUID.randomUUID());
        var submissions = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.Executor full = work -> {
            submissions.incrementAndGet();
            throw new java.util.concurrent.RejectedExecutionException();
        };
        new PatientChatPushDelivery(jdbc, manager, full, List.of()).afterCommit(event);
        assertEquals(0, submissions.get());
        new PatientChatPushDelivery(jdbc, manager, full, List.of(provider)).afterCommit(event);
        assertEquals(1, submissions.get());
        verifyNoInteractions(jdbc, manager);
    }

    @Test void unavailableRegistrationStoreDoesNotPropagateIntoChat() {
        var jdbc = mock(JdbcTemplate.class);
        var event = new PatientChatPush(UUID.randomUUID(), UUID.randomUUID());
        var provider = mock(MobilePushTransport.class);
        when(provider.platform()).thenReturn("IOS");
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(event.recipientId())))
                .thenThrow(new org.springframework.jdbc.CannotGetJdbcConnectionException("offline"));
        var manager = mock(PlatformTransactionManager.class);
        var delivery = new PatientChatPushDelivery(jdbc, manager, Runnable::run, List.of(provider));
        assertDoesNotThrow(() -> delivery.afterCommit(event));
        verify(jdbc).queryForList(anyString(), eq(UUID.class), eq(event.recipientId()));
        verifyNoInteractions(manager);
    }

    private MobilePushTransport simulated(String platform, List<String> received, UUID expectedSender) {
        return new MobilePushTransport() {
            @Override public String platform() { return platform; }
            @Override public void send(String token, UUID sender) {
                assertEquals(expectedSender, sender);
                received.add(platform + "/" + token);
            }
        };
    }

    @Test void providerPayloadsContainOnlyGenericChatPreviewAndRoutingData() {
        UUID sender = UUID.randomUUID();
        var route = Map.of("type", "CHAT_MESSAGE", "senderId", sender.toString());
        assertEquals(Map.of("message", Map.of("token", "test-device", "data", route,
                "android", Map.of("priority", "HIGH", "ttl", "0s"))), FcmChatTransport.payload("test-device", sender));
        assertEquals(Map.of("type", "CHAT_MESSAGE", "senderId", sender.toString(), "aps", Map.of("sound", "default",
                "alert", Map.of("title-loc-key", "push_new_message_title", "loc-key", "push_new_message_body"))),
                ApnsChatTransport.payload(sender));
    }
}
