package com.example.hms.security.rotation;

import java.util.List;

/**
 * How far one table's identifier indexes are built. Table and column names and counts only.
 *
 * @param table              the indexed table
 * @param rows               its rows
 * @param onActiveKey        rows indexed under the active index key
 * @param onAnotherKey       rows indexed under another key: the next rebuild run's to redo
 * @param notIndexed         rows not indexed yet
 * @param outOfDate          rows on the active key whose entries no longer match their values (a name,
 *                           a phone number or an e-mail address was changed by something that does not
 *                           index): the next rebuild run's to redo. Counted among {@code onActiveKey}
 * @param columns            per identifier, how many rows hold a value and how many hold its index entry
 * @param tokenTable         the table of name search tokens
 * @param tokens             its rows
 * @param tokensOnAnotherKey tokens made under a key other than the active one
 */
public record IdentifierIndexUsage(String table, long rows, long onActiveKey, long onAnotherKey, long notIndexed,
                                   long outOfDate, List<ColumnUsage> columns, String tokenTable, long tokens,
                                   long tokensOnAnotherKey) {

    /**
     * @param column  the identifier column
     * @param values  rows that hold a value in it
     * @param indexed rows that hold its index entry
     */
    public record ColumnUsage(String column, long values, long indexed) {
    }

    /**
     * @return {@code true} when every row is indexed under the active key from the values it holds, and
     *         every token is on that key
     */
    public boolean isCurrent() {
        return onAnotherKey == 0 && notIndexed == 0 && outOfDate == 0 && tokensOnAnotherKey == 0;
    }
}
