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

    /** The two key rings. */
    public enum Family { FIELD, TOTP }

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
