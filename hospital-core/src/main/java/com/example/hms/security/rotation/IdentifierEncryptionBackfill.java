package com.example.hms.security.rotation;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.service.AuditEventLogService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Changes only switch-controlled identifier mappings. Each CAS compares the complete original cell. */
@Service
@Slf4j
public class IdentifierEncryptionBackfill {
    private static final int PAGE = 200;
    private final EncryptedColumnRegistry registry;
    private final JdbcTemplate jdbc;
    private final IdentifierIndexUsageScanner indexes;
    private final AuditEventLogService audit;
    private final TransactionTemplate transaction;
    private final EncryptedIdentifierConverter converter = new EncryptedIdentifierConverter();
    private final AtomicBoolean running = new AtomicBoolean();

    public IdentifierEncryptionBackfill(EncryptedColumnRegistry registry, JdbcTemplate jdbc,
            IdentifierIndexUsageScanner indexes, AuditEventLogService audit, PlatformTransactionManager manager) {
        this.registry = registry;
        this.jdbc = jdbc;
        this.indexes = indexes;
        this.audit = audit;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public enum Outcome { COMPLETE, INCOMPLETE, ALREADY_RUNNING, NOT_READY, FAILED }
    public record Report(Outcome outcome, int examined, int converted, int changed, int unreadable, int conflicts) { }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (IdentifierEncryptionSwitch.isOn()) {
            Thread.ofVirtual().name("identifier-encryption-backfill").start(() -> {
                Report report;
                do {
                    report = run(false, KeyRingReEncryptionService.DEFAULT_MAX_ROWS, null);
                } while (report.outcome() == Outcome.INCOMPLETE && report.converted() > 0);
                log.info("Identifier backfill completed with status {}", report.outcome());
            });
        }
    }

    public Report run(boolean reverse, int maxRows, UUID actor) {
        if (!running.compareAndSet(false, true)) return new Report(Outcome.ALREADY_RUNNING, 0, 0, 0, 0, 0);
        try {
            Report report = convert(reverse, Math.clamp(maxRows, 1, KeyRingReEncryptionService.HARD_MAX_ROWS));
            audit.logEvent(AuditEventRequestDTO.builder().eventType(AuditEventType.CONFIGURATION_CHANGED)
                .status(report.outcome() == Outcome.COMPLETE ? AuditStatus.SUCCESS : AuditStatus.FAILURE)
                .entityType("ENCRYPTION_KEY_RING").eventDescription("Identifier storage conversion")
                .userId(actor).details(Map.of("reverse", reverse, "outcome", report.outcome().name(),
                    "examined", report.examined(), "converted", report.converted(), "changed", report.changed(),
                    "unreadable", report.unreadable(), "conflicts", report.conflicts())).build());
            return report;
        } finally {
            running.set(false);
        }
    }

    private Report convert(boolean reverse, int limit) {
        Progress progress = new Progress();
        try {
            if (reverse == IdentifierEncryptionSwitch.isOn() || !EncryptionKeyHolder.isConfigured()
                    || !registry.unsupported().isEmpty() || (!reverse && !indexesReady())) {
                return progress.report(Outcome.NOT_READY);
            }
            var columns = registry.identifiers().stream().map(c -> new IdentifierStorageColumn(c, reverse)).toList();
            for (IdentifierStorageColumn target : columns) {
                convertColumn(target, limit, progress);
                if (progress.examined >= limit || Thread.currentThread().isInterrupted()) break;
            }
            boolean remaining = columns.stream().anyMatch(target -> Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM " + target.column().table() + " WHERE " + target.predicate() + ")", Boolean.class)));
            return progress.report(remaining ? Outcome.INCOMPLETE : Outcome.COMPLETE);
        } catch (DataAccessException failure) {
            // Driver diagnostics may contain a stored value. Preserve only counts from committed batches.
            log.warn("Identifier storage conversion stopped ({})", failure.getClass().getSimpleName());
            return progress.report(Outcome.FAILED);
        }
    }

    private void convertColumn(IdentifierStorageColumn target, int limit, Progress progress) {
        Object after = null;
        while (progress.examined < limit) {
            int size = Math.min(PAGE, limit - progress.examined);
            List<Cell> page = read(target, after, size);
            if (page.isEmpty()) return;
            Batch batch = writePage(target, page, target.reverse());
            progress.examined += page.size();
            progress.converted += batch.converted();
            progress.changed += batch.changed();
            progress.unreadable += batch.unreadable();
            progress.conflicts += batch.conflicts();
            if (page.size() < size) return;
            after = page.getLast().id();
            if (progress.examined < limit) {
                java.util.concurrent.locks.LockSupport.parkNanos(java.time.Duration.ofMillis(25).toNanos());
                if (Thread.currentThread().isInterrupted()) return;
            }
        }
    }

    private static final class Progress {
        int examined;
        int converted;
        int changed;
        int unreadable;
        int conflicts;

        Report report(Outcome outcome) {
            return new Report(outcome, examined, converted, changed, unreadable, conflicts);
        }
    }

    private boolean indexesReady() {
        if (!BlindIndex.isConfigured()) return false;
        var tables = indexes.scan(BlindIndex.activeKeyId()).tables();
        return !tables.isEmpty() && tables.stream().allMatch(IdentifierIndexUsage::isCurrent);
    }

    private record Cell(Object id, String stored, String payload) {
        @Override public String toString() { return "Cell[]"; }
    }
    private record Batch(int converted, int changed, int unreadable, int conflicts) { }

    private List<Cell> read(IdentifierStorageColumn target, Object after, int limit) {
        EncryptedColumn c = target.column();
        String sql = "SELECT " + c.idColumn() + ", CAST(" + c.column() + " AS text), " + target.payload()
            + " FROM " + c.table() + " WHERE " + target.predicate()
            + (after == null ? "" : " AND " + c.idColumn() + " > ?") + " ORDER BY " + c.idColumn() + " LIMIT ?";
        return jdbc.query(sql, (rs, index) -> new Cell(rs.getObject(1), rs.getString(2), rs.getString(3)),
            after == null ? new Object[]{limit} : new Object[]{after, limit});
    }

    private Batch writePage(IdentifierStorageColumn target, List<Cell> page, boolean reverse) {
        try {
            return transaction.execute(status -> update(target, page, reverse));
        } catch (DataIntegrityViolationException conflict) {
            // The batch transaction rolled back. Isolate each conflicting value without losing its neighbours.
            if (page.size() == 1) return new Batch(0, 0, 0, 1);
            int split = page.size() / 2;
            Batch left = writePage(target, page.subList(0, split), reverse);
            Batch right = writePage(target, page.subList(split, page.size()), reverse);
            return new Batch(left.converted() + right.converted(), left.changed() + right.changed(),
                left.unreadable() + right.unreadable(), left.conflicts() + right.conflicts());
        }
    }

    private Batch update(IdentifierStorageColumn target, List<Cell> page, boolean reverse) {
        int converted = 0;
        int changed = 0;
        int unreadable = 0;
        for (Cell cell : page) {
            String value;
            try {
                value = reverse ? converter.convertToEntityAttribute(cell.payload()) : converter.convertToDatabaseColumn(cell.payload());
            } catch (EncryptionKeyRingException invalid) {
                unreadable++;
                continue;
            }
            if (jdbc.update(target.update(), value, cell.id(), cell.stored()) == 1) converted++;
            else changed++;
        }
        return new Batch(converted, changed, unreadable, 0);
    }
}
