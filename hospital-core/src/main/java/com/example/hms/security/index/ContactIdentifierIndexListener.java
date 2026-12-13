package com.example.hms.security.index;

import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;

/** These entities write their complete contact and entry together on every insert or update. */
public class ContactIdentifierIndexListener {
    @PrePersist @PreUpdate
    public void stamp(Object entity) { ContactIdentifierIndexes.stamp(entity); }
}
