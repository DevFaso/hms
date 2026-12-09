package com.example.hms.security.index;

import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Says whether patient lookups and searches read the blind indexes and the name search tokens, or
 * compare the columns as they always did.
 *
 * <p>They read the indexes when an index key is configured <b>and</b> the indexes are known to be
 * complete: a rebuild run on this instance has gone over every patient and left nothing to index
 * ({@link #markComplete()}, called by the rebuild run that starts with the application). Until then a
 * row written before the key was set has no entry, and a search that read the index would not find
 * it; the column comparison still does, so that is what answers in the meantime.
 *
 * <p>« Complete » is checked again while the application runs, and is withdrawn when it no longer
 * holds ({@link #markIncomplete()}): the rebuild service counts, on a schedule, the patients that are
 * not indexed under the active key, and goes over every patient again at a longer interval. Something
 * that writes patients without indexing them (an instance on an older build or without the key, a
 * statement written by hand) is seen that way, the columns answer again, and a rebuild run puts the
 * indexes back.
 *
 * <p>Once the identifier columns are stored encrypted there is nothing left to compare them with, so
 * with that switch on the indexes are read whatever the run has said.
 *
 * <p>With no index key configured this is always {@code false} and every query is the one it was.
 *
 * <p>« Complete » is said of the index key ring the run was made under: were the ring replaced, the
 * indexes would have to be found complete again.
 */
public final class PatientIndexReads {

    private static final long NEVER = -1;

    /**
     * The generation of the index key ring ({@link BlindIndexKeyHolder#generation()}) under which a
     * rebuild run found every patient indexed; {@link #NEVER} for none yet.
     */
    private static final AtomicLong COMPLETE_UNDER = new AtomicLong(NEVER);

    private PatientIndexReads() {
    }

    /** Whether lookups and searches read the indexes. */
    public static boolean on() {
        return BlindIndex.isConfigured() && (complete() || IdentifierEncryptionSwitch.isOn());
    }

    /** Whether a rebuild run on this instance has found every patient indexed. */
    public static boolean complete() {
        return COMPLETE_UNDER.get() == BlindIndexKeyHolder.generation();
    }

    /**
     * A rebuild run has gone over every patient and left none to index.
     *
     * @return {@code true} when this is the first run to say so under the key ring in use
     */
    public static boolean markComplete() {
        long generation = BlindIndexKeyHolder.generation();
        return BlindIndex.isConfigured() && COMPLETE_UNDER.getAndSet(generation) != generation;
    }

    /**
     * Patients were found that are not indexed, or a rebuild run could not index every one: the columns
     * answer again until a run is complete.
     *
     * @return {@code true} when the indexes were held complete until now
     */
    public static boolean markIncomplete() {
        long generation = BlindIndexKeyHolder.generation();
        return COMPLETE_UNDER.getAndSet(NEVER) == generation;
    }

    /** Test-only hook: says the indexes are complete under the current key ring, or not, without a rebuild run. */
    public static void setCompleteForTesting(boolean complete) {
        COMPLETE_UNDER.set(complete ? BlindIndexKeyHolder.generation() : NEVER);
    }
}
