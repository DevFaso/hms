package com.example.hms.security.rotation;

/** SQL for switch-controlled text values and sealed JSON lists. Identifiers come from the mapping registry. */
record IdentifierStorageColumn(EncryptedColumn column, boolean reverse) {
    boolean json() { return column.shape() == EncryptedColumn.Shape.SEALED_JSON; }
    String payload() {
        String c = column.column();
        return json() ? "(CASE WHEN jsonb_typeof(" + c + ") = 'array' THEN CAST(" + c
            + " AS text) ELSE " + c + " ->> 'sealed' END)" : c;
    }
    String predicate() {
        String v = payload();
        String prefixed = "(" + v + " LIKE 'gcm1:%' OR " + v + " LIKE 'gcm2:%')";
        return v + " <> '' AND " + (reverse ? "" : "NOT ") + prefixed;
    }
    String update() {
        String value = "?";
        if (json()) value = reverse ? "CAST(? AS jsonb)" : "jsonb_build_object('sealed', CAST(? AS text))";
        return "UPDATE " + column.table() + " SET " + column.column() + " = " + value + " WHERE "
            + column.idColumn() + " = ? AND " + column.column() + " = " + (json() ? "CAST(? AS jsonb)" : "?");
    }
}
