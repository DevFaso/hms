package com.example.hms.security.rotation;

/** SQL for switch-controlled text values and sealed JSON lists. Identifiers come from the mapping registry. */
record IdentifierStorageColumn(EncryptedColumn column, boolean reverse) {
    private boolean json() { return column.shape() == EncryptedColumn.Shape.SEALED_JSON; }
    private String payload() {
        String c = column.column();
        return json() ? "(CASE WHEN jsonb_typeof(" + c + ") = 'array' THEN CAST(" + c
            + " AS text) ELSE " + c + " ->> 'sealed' END)" : c;
    }
    private String predicate(boolean ciphertext) {
        String v = payload();
        String prefixed = "(" + v + " LIKE 'gcm1:%' OR " + v + " LIKE 'gcm2:%')";
        return v + " <> '' AND " + (ciphertext ? "" : "NOT ") + prefixed;
    }
    String storageCounts() {
        return "SELECT COUNT(*) AS total, COUNT(CASE WHEN " + predicate(true)
            + " THEN 1 END) AS encrypted, COUNT(CASE WHEN " + predicate(false) + " THEN 1 END) AS plaintext FROM " + column.table();
    }

    String anyRemaining() {
        return "SELECT EXISTS (SELECT 1 FROM " + column.table() + " WHERE " + predicate(reverse) + ")";
    }

    String page(boolean afterId) {
        return "SELECT " + column.idColumn() + ", CAST(" + column.column() + " AS text), " + payload()
            + " FROM " + column.table() + " WHERE " + predicate(reverse)
            + (afterId ? " AND " + column.idColumn() + " > ?" : "") + " ORDER BY " + column.idColumn() + " LIMIT ?";
    }

    String update() {
        String value = "?";
        if (json()) value = reverse ? "CAST(? AS jsonb)" : "jsonb_build_object('sealed', CAST(? AS text))";
        return "UPDATE " + column.table() + " SET " + column.column() + " = " + value + " WHERE "
            + column.idColumn() + " = ? AND " + column.column() + " = " + (json() ? "CAST(? AS jsonb)" : "?");
    }
}
