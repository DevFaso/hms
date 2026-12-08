package com.example.hms.security.rotation;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * One table whose rows carry identifier indexes, as the rebuild run reads it: page by page in id order,
 * each row able to say whether its index is up to date and to write it when it is not.
 */
interface IndexedTable {

    /** The table's name, schema included: what the report and the logs call it. */
    String name();

    /** The next page in id order, after {@code lastId} ({@code null} for the first page). */
    List<IndexedRow> rows(Object lastId, int limit);

    /** One row of the table. Never printed. */
    interface IndexedRow {

        Object id();

        /**
         * The write that brings the row's index up to date, or {@code null} when it already is.
         *
         * @throws com.example.hms.security.crypto.EncryptionKeyRingException when a value of the row cannot be
         *                                                                    read
         */
        IndexWrite pending();
    }

    /** Brings one row's index up to date. */
    interface IndexWrite {

        /**
         * Runs in the caller's transaction: the row's entries where it still holds the values they were
         * made from, then its name search tokens.
         *
         * @return {@code false} when the row no longer holds those values (the application wrote it in
         *         between) and nothing was written
         * @throws org.springframework.dao.DataIntegrityViolationException when another row already holds
         *                                                                 an entry that must be unique
         */
        boolean apply(JdbcTemplate jdbcTemplate);
    }
}
