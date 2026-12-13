package com.example.hms.security.rotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class IdentifierStorageColumnTest {
    @Test
    void rowKeysLimitsAndComparedValuesAreParameters() {
        var mapped = new EncryptedColumn(EncryptedColumn.Family.FIELD, "clinical.patients", "id", "city",
            EncryptedColumn.Shape.TEXT, "Patient");
        var column = new IdentifierStorageColumn(mapped, false);
        assertThat(column.page(false)).endsWith("ORDER BY id LIMIT ?");
        assertThat(column.page(true)).endsWith("AND id > ? ORDER BY id LIMIT ?");
        assertThat(column.update()).endsWith("SET city = ? WHERE id = ? AND city = ?");
    }

    @Test
    void onlyPlainMappingIdentifiersCanBecomeQueryTargets() {
        assertThatIllegalArgumentException().isThrownBy(() -> mapped("clinical patient", "id", "city"));
        assertThatIllegalArgumentException().isThrownBy(() -> mapped("clinical.patients", "record id", "city"));
        assertThatIllegalArgumentException().isThrownBy(() -> mapped("clinical.patients", "id", "postal code"));
    }

    private static EncryptedColumn mapped(String table, String id, String column) {
        return new EncryptedColumn(EncryptedColumn.Family.FIELD, table, id, column, EncryptedColumn.Shape.TEXT, "Patient");
    }
}
