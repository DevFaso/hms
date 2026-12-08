package com.example.hms.security.index;

import com.example.hms.model.User;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;

/**
 * Keeps an account's blind-index columns in step with its identifiers: on every insert and update the
 * entries are made again from the values the entity holds ({@link UserSearchIndex#stamp}). With no index
 * key configured it leaves a row that was never indexed exactly as it is.
 *
 * <p>The name search tokens live in a table of their own and are written by
 * {@link UserSearchTokenListener}, in the same transaction.
 *
 * <p>A statement that updates an account's name, phone number or e-mail address without loading the
 * entity does not come through here: there is none today, and one must not be added.
 */
public class UserIdentifierIndexListener {

    @PrePersist
    @PreUpdate
    public void stamp(Object entity) {
        if (entity instanceof User user) {
            UserSearchIndex.stamp(user);
        }
    }
}
