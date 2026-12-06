package com.example.hms.security.rotation;

import java.util.regex.Pattern;

/**
 * One database column that holds values encrypted under a key ring.
 *
 * @param family   which key ring and stored format the column uses
 * @param table    the table, schema-qualified when the mapping is
 * @param idColumn the single primary-key column
 * @param column   the encrypted column
 * @param shape    how the ciphertext sits in the column
 * @param entity   the mapped entity's name, or {@code null} for a table written by SQL only
 */
public record EncryptedColumn(Family family, String table, String idColumn, String column, Shape shape,
                              String entity) {

    /**
     * The key rings. {@code FIELD} and {@code TOTP} hold encryption keys and have columns of ciphertext.
     * {@code INDEX} holds the blind-index key ({@code BlindIndex}): it makes keyed hashes, encrypts nothing
     * and has no column of ciphertext, so the re-encryption run never has anything to do for it.
     */
    public enum Family {
        FIELD(true), TOTP(true), INDEX(false);

        private final boolean encrypts;

        Family(boolean encrypts) {
            this.encrypts = encrypts;
        }

        /** Whether the family's keys encrypt stored values (and so can be re-encrypted). */
        public boolean encrypts() {
            return encrypts;
        }
    }

    /** {@code TEXT}: the column is the ciphertext. {@code SEALED_JSON}: a jsonb document {@code {"sealed": ciphertext}}. */
    public enum Shape { TEXT, SEALED_JSON }

    /** A plain identifier, bare or in double quotes (some mappings quote a schema or a reserved word). */
    private static final String NAME = "(?:[A-Za-z_]\\w*|\"[A-Za-z_]\\w*\")";
    private static final Pattern QUALIFIED_NAME = Pattern.compile(NAME + "(?:\\." + NAME + ")?");
    private static final Pattern SIMPLE_NAME = Pattern.compile(NAME);

    /**
     * The names go into SQL text (identifiers cannot be bound), so they are held to plain identifiers.
     * They come from the entity mappings, never from a request.
     */
    public static boolean plainIdentifiers(String table, String idColumn, String column) {
        return table != null && idColumn != null && column != null
            && QUALIFIED_NAME.matcher(table).matches() && SIMPLE_NAME.matcher(idColumn).matches()
            && SIMPLE_NAME.matcher(column).matches();
    }

    public EncryptedColumn {
        if (!plainIdentifiers(table, idColumn, column)) {
            throw new IllegalArgumentException("not-a-plain-identifier");
        }
    }

    /** {@code table.column}, without quotes: safe to log and to report. */
    public String label() {
        return (table + "." + column).replace("\"", "");
    }
}
