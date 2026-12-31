package com.example.hms.service.billing;

import java.util.Arrays;

/**
 * Review of #1943: shares the units of the lines already billed among the lines of a checkout, so that what is
 * covered is worth the most it can be ({@link VisitAlreadyBilled} gives a surer reason a greater worth).
 *
 * <p>Taking the lines one after the other (each takes the first that matches) gave a result that depended on their
 * order, and could leave a line to bill that another sharing covered: the line it needed had been taken by one that
 * had another choice. Here a line already taken is given back whenever that covers more: the sharing is improved one
 * chain of exchanges at a time, always by the chain that adds the most, until none adds anything. That is the
 * assignment of greatest total worth (successive shortest augmenting paths, costs being the worths negated), and its
 * total does not depend on the order of the inputs.
 */
final class HeaviestCover {

    private static final long UNREACHED = Long.MAX_VALUE / 4;

    private final long[][] worth;
    private final long[][] covered;
    private final long[] wantedLeft;
    private final long[] freeLeft;
    /** The cheapest chain found to each asker and to each holder, and where each was reached from (-1: a start). */
    private final long[] costToAsker;
    private final long[] costToHolder;
    private final int[] holderBefore;
    private final int[] askerBefore;

    private HeaviestCover(long[] wanted, long[] free, long[][] worth) {
        this.worth = worth;
        this.covered = new long[wanted.length][free.length];
        this.wantedLeft = wanted.clone();
        this.freeLeft = free.clone();
        this.costToAsker = new long[wanted.length];
        this.costToHolder = new long[free.length];
        this.holderBefore = new int[wanted.length];
        this.askerBefore = new int[free.length];
    }

    /**
     * @param wanted the units each asker (a line of the checkout) still wants covered
     * @param free   the units each holder (a line already billed) can cover
     * @param worth  what one unit of the holder covering the asker is worth; zero or less when it may not cover it
     * @return the units of each holder given to each asker, {@code [asker][holder]}
     */
    static long[][] of(long[] wanted, long[] free, long[][] worth) {
        HeaviestCover cover = new HeaviestCover(wanted, free, worth);
        int last = cover.cheapestChain();
        while (last >= 0) {
            cover.give(last);
            last = cover.cheapestChain();
        }
        return cover.covered;
    }

    /**
     * Looks for the chain of exchanges that adds the most worth: from an asker that still wants units, to a holder
     * it may take from, back to an asker that holder already covers (which gives its units back), and so on, to a
     * holder with a unit free. The holder it ends at, or -1 when no chain adds anything.
     */
    private int cheapestChain() {
        Arrays.fill(costToHolder, UNREACHED);
        Arrays.fill(askerBefore, -1);
        Arrays.fill(holderBefore, -1);
        for (int asker = 0; asker < costToAsker.length; asker++) {
            costToAsker[asker] = wantedLeft[asker] > 0 ? 0 : UNREACHED;
        }
        boolean shorter = true;
        for (int round = 0; shorter && round <= costToAsker.length + costToHolder.length; round++) {
            boolean toHolders = reachHolders();
            boolean toAskers = reachAskers();
            shorter = toHolders || toAskers;
        }
        int last = -1;
        for (int holder = 0; holder < costToHolder.length; holder++) {
            if (freeLeft[holder] > 0 && costToHolder[holder] < 0
                    && (last < 0 || costToHolder[holder] < costToHolder[last])) {
                last = holder;
            }
        }
        return last;
    }

    /** An asker reached takes from a holder that may cover it: the chain gains that worth. */
    private boolean reachHolders() {
        boolean shorter = false;
        for (int asker = 0; asker < costToAsker.length; asker++) {
            for (int holder = 0; holder < costToHolder.length; holder++) {
                if (costToAsker[asker] < UNREACHED && worth[asker][holder] > 0
                        && costToAsker[asker] - worth[asker][holder] < costToHolder[holder]) {
                    costToHolder[holder] = costToAsker[asker] - worth[asker][holder];
                    askerBefore[holder] = asker;
                    shorter = true;
                }
            }
        }
        return shorter;
    }

    /** A holder reached takes its units back from an asker it covers: the chain loses that worth. */
    private boolean reachAskers() {
        boolean shorter = false;
        for (int holder = 0; holder < costToHolder.length; holder++) {
            for (int asker = 0; asker < costToAsker.length; asker++) {
                if (costToHolder[holder] < UNREACHED && covered[asker][holder] > 0
                        && costToHolder[holder] + worth[asker][holder] < costToAsker[asker]) {
                    costToAsker[asker] = costToHolder[holder] + worth[asker][holder];
                    holderBefore[asker] = holder;
                    shorter = true;
                }
            }
        }
        return shorter;
    }

    /** Applies the chain that ends at this holder, for as many units as every step of it allows. */
    private void give(int last) {
        long units = freeLeft[last];
        int holder = last;
        int asker = askerBefore[holder];
        while (holderBefore[asker] >= 0) {
            holder = holderBefore[asker];
            units = Math.min(units, covered[asker][holder]);
            asker = askerBefore[holder];
        }
        units = Math.min(units, wantedLeft[asker]);

        wantedLeft[asker] -= units;
        freeLeft[last] -= units;
        holder = last;
        asker = askerBefore[holder];
        covered[asker][holder] += units;
        while (holderBefore[asker] >= 0) {
            holder = holderBefore[asker];
            covered[asker][holder] -= units;
            asker = askerBefore[holder];
            covered[asker][holder] += units;
        }
    }
}
