package com.example.hms.service.offline;

import com.example.hms.model.OfflineCaptureKey;
import com.example.hms.repository.OfflineCaptureKeyRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Offline capture: the key of one account, created the first time the account asks and the same
 * ever after, so what a device kept before a sign-out can be read again after the next sign-in of
 * the same account, and by nobody else.
 */
@Service
public class OfflineCaptureKeyService {

    private static final int KEY_BYTES = 32;

    private final OfflineCaptureKeyRepository repository;
    private final TransactionTemplate newTransaction;
    private final SecureRandom random = new SecureRandom();

    public OfflineCaptureKeyService(OfflineCaptureKeyRepository repository,
                                    PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** The account's key (Base64 of 32 bytes). Not transactional: a lost race re-reads the winner's row. */
    public String keyFor(UUID userId) {
        return repository.findByUserId(userId)
            .map(OfflineCaptureKey::getKeyMaterial)
            .orElseGet(() -> create(userId));
    }

    private String create(UUID userId) {
        byte[] bytes = new byte[KEY_BYTES];
        random.nextBytes(bytes);
        String material = Base64.getEncoder().encodeToString(bytes);
        try {
            return newTransaction.execute(status -> repository
                .saveAndFlush(OfflineCaptureKey.builder().userId(userId).keyMaterial(material).build())
                .getKeyMaterial());
        } catch (DataIntegrityViolationException raced) {
            // Two sessions of the account asked at once: the other one's key is the account's key.
            return repository.findByUserId(userId)
                .map(OfflineCaptureKey::getKeyMaterial)
                .orElseThrow(() -> raced);
        }
    }
}
