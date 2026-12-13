package com.example.hms.security.rotation;

import com.example.hms.security.index.EmpiIdentifierIndexWriter;
import com.example.hms.security.index.EmpiIdentifierIndexWriter.Kind;
import com.example.hms.security.index.EmpiIdentifierIndexWriter.Row;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded CAS pass for EMPI aliases or national-ID entries, with counts only in the report. */
final class EmpiIdentifierIndexPass {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Kind kind;
    private final int allowance;
    private final int cap;
    private final Runnable pause;
    private long examined;
    private long indexed;
    private long changed;
    private long unreadable;
    private long failed;
    private long conflicts;
    private boolean stopped;
    private boolean cutShort;

    EmpiIdentifierIndexPass(JdbcTemplate jdbc, TransactionTemplate transaction, Kind kind, int allowance,
                            int cap, Runnable pause) {
        this.jdbc = jdbc; this.transaction = transaction; this.kind = kind;
        this.allowance = Math.max(0, allowance); this.cap = cap; this.pause = pause;
    }

    void run() {
        UUID after = null;
        try {
            List<Row> page;
            do {
                UUID cursor = after;
                page = jdbc.execute((ConnectionCallback<List<Row>>) connection ->
                    EmpiIdentifierIndexWriter.page(connection, kind, cursor, IdentifierIndexRebuildService.BATCH_SIZE));
                for (Row row : page) if (!handle(row)) { cutShort = true; return; }
                if (!page.isEmpty()) after = page.getLast().id();
                if (page.size() == IdentifierIndexRebuildService.BATCH_SIZE) pause.run();
            } while (page.size() == IdentifierIndexRebuildService.BATCH_SIZE);
        } catch (RuntimeException error) { stopped = true; }
    }

    private boolean handle(Row row) {
        boolean current;
        try { current = EmpiIdentifierIndexWriter.current(row); }
        catch (RuntimeException unreadableValue) {
            if (examined >= cap) return false;
            examined++; unreadable++; return true;
        }
        if (current) return true;
        if (indexed + changed + conflicts >= allowance || examined >= cap) return false;
        examined++;
        try {
            var result = transaction.execute(status -> jdbc.execute((ConnectionCallback<EmpiIdentifierIndexWriter.Result>)
                connection -> EmpiIdentifierIndexWriter.rebuild(connection, row)));
            if (result == EmpiIdentifierIndexWriter.Result.UPDATED) indexed++;
            else if (result == EmpiIdentifierIndexWriter.Result.CHANGED) changed++;
            else if (result == EmpiIdentifierIndexWriter.Result.CONFLICT) conflicts++;
        } catch (DataIntegrityViolationException conflict) { conflicts++; }
        catch (RuntimeException writeFailure) { failed++; }
        return true;
    }

    boolean cutShort() { return cutShort; }
    long used() { return indexed + changed + conflicts; }
    IdentifierIndexReport.TableResult result() {
        return new IdentifierIndexReport.TableResult(kind.table(), examined, indexed, changed, unreadable, failed, conflicts, stopped);
    }

    static IdentifierIndexUsage usage(JdbcTemplate jdbc, Kind kind, String activeKeyId, Set<String> keys) {
        UUID after = null;
        long total = 0, active = 0, other = 0, missing = 0, outdated = 0;
        List<Row> page;
        do {
            UUID cursor = after;
            page = jdbc.execute((ConnectionCallback<List<Row>>) connection ->
                EmpiIdentifierIndexWriter.page(connection, kind, cursor, IdentifierIndexRebuildService.BATCH_SIZE));
            for (Row row : page) {
                if (row.owner() != null) continue;
                total++;
                int separator = row.entry() == null ? -1 : row.entry().indexOf('.');
                if (separator < 1) missing++;
                else {
                    String key = row.entry().substring(0, separator);
                    keys.add(key);
                    if (key.equals(activeKeyId)) active++; else other++;
                }
                if (activeKeyId != null) {
                    try { if (!EmpiIdentifierIndexWriter.current(row)) outdated++; }
                    catch (RuntimeException unreadableValue) { outdated++; }
                }
            }
            if (!page.isEmpty()) after = page.getLast().id();
        } while (page.size() == IdentifierIndexRebuildService.BATCH_SIZE);
        String column = kind == Kind.ALIAS ? "alias_value" : "national_unique_id";
        return new IdentifierIndexUsage(kind.table(), total, active, other, missing, outdated,
            List.of(new IdentifierIndexUsage.ColumnUsage(column, total, total - missing)), null, 0, 0);
    }
}
