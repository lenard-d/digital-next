/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Improves a layout in small steps: move a part so that its pins line up, or give a net a new route.
 * A step stays only if the layout gets cheaper. So the result is never worse than the start.
 */
final class TidySearch {
    /** A smaller gain is not worth a change. What the user has drawn neatly changes only for a clear gain. */
    private static final int MIN_GAIN = 6;
    private static final int MIN_GAIN_PER_NEAT_NET = 10;
    private static final int MIN_GAIN_NEAT = 12;
    private static final int MIN_GAIN_NEAT_PART = 22;
    private static final int MAX_SHIFT = 6;
    private static final int MAX_SHIFT_NEAT = 2;
    private static final int MAX_CHAIN = 12;
    private static final int MAX_NETS = 24;
    private static final int MAX_PASSES = 12;
    private static final int NEAR_PINS = 5;
    /** A neat net with more pins is a bus. It keeps the route that the user has chosen. */
    private static final int MAX_PINS_NEAT = 6;

    private final TidyBoard board;
    private final TidyRouter router;
    private final long maxWork;
    private final boolean fresh;
    private final boolean compare;

    /**
     * @param board   the circuit
     * @param fresh   true to ignore the old way of untidy wires, false to keep what is still usable
     * @param compare true to compare all moves of an untidy part, false to take the first good one
     * @param maxWork the limit for {@link TidyRouter#work()}
     */
    TidySearch(TidyBoard board, boolean fresh, boolean compare, long maxWork) {
        this.board = board;
        this.fresh = fresh;
        this.compare = compare;
        this.maxWork = maxWork;
        router = new TidyRouter(board);
    }

    private boolean isTired() {
        return router.work() > maxWork;
    }

    /** @return the cost of the whole layout */
    long cost() {
        long cost = board.look(new LinkedHashSet<>(board.nets())).cost();
        for (TidyBoard.Block block : board.blocks())
            cost += board.cost(block, Collections.emptySet());
        return cost;
    }

    /** Improves the layout until nothing gets better. */
    void run() {
        routeMissing();
        improve();
        // A pin can be free only now, because a part above it has moved.
        if (routeMissing())
            improve();
    }

    /** @return true if every net that may change has a route */
    boolean isComplete() {
        return board.nets().stream().allMatch(net -> net.isFixed() || net.route() != null);
    }

    /**
     * Routes all nets without a route, the short ones first.
     *
     * @return true if a net has got its route
     */
    private boolean routeMissing() {
        List<TidyBoard.Net> missing = new ArrayList<>();
        for (TidyBoard.Net net : board.nets())
            if (net.route() == null && !net.isFixed())
                missing.add(net);
        missing.sort(BY_SPAN);
        boolean any = false;
        for (TidyBoard.Net net : missing)
            any |= router.routeAnyWay(net, fresh ? null : net.pieces()) || makeWay(net);
        return any;
    }

    /** Takes away the routes of the nets around a blocked net and tries another order. */
    private boolean makeWay(TidyBoard.Net net) {
        Set<TidyBoard.Net> around = new LinkedHashSet<>();
        for (TidyBoard.Terminal t : net.terminals())
            for (int y = -3; y <= 3; y++)
                for (int x = -3; x <= 3; x++)
                    if (board.isInside(t.x() + x, t.y() + y))
                        for (int d = 0; d < 4; d++) {
                            TidyBoard.Net other = board.netAt(board.edge(board.point(t.x() + x, t.y() + y), d));
                            if (other != null && !other.isFixed())
                                around.add(other);
                        }
        // One net that gives way is better than many.
        for (TidyBoard.Net other : around) {
            if (isTired())
                return false;
            if (routeFirst(net, Set.of(other)))
                return true;
        }
        return around.size() <= MAX_NETS && routeFirst(net, around);
    }

    private boolean routeFirst(TidyBoard.Net net, Set<TidyBoard.Net> others) {
        List<TidyBoard.Net> order = new ArrayList<>(others);
        order.sort(BY_SPAN);
        List<int[]> old = clear(order);
        boolean done = router.routeAnyWay(net, null);
        for (int i = 0; i < order.size(); i++)
            done = done && router.routeAnyWay(order.get(i), old.get(i));
        if (!done) {
            board.clearRoute(net);
            restore(order, old);
        }
        return done;
    }

    /** Repairs come first, in case the work limit ends the search. */
    private void improve() {
        while (repeat(true) | repeat(false))
            if (isTired())
                return;
    }

    /** @return true if something got better */
    private boolean repeat(boolean untidyOnly) {
        boolean any = false;
        for (int pass = 0; pass < MAX_PASSES && !isTired(); pass++) {
            boolean better = false;
            for (TidyBoard.Net net : board.nets())
                if (!net.isFixed() && !isTired() && (net.isUntidy() || !untidyOnly && net.terminals().size() <= MAX_PINS_NEAT))
                    better |= tryStep(Collections.emptySet(), 0, 0, net);
            for (TidyBoard.Block block : board.blocks())
                if (block.isMovable() && !isTired() && (!untidyOnly || isUntidy(block)))
                    better |= improvePlace(block);
            if (!better)
                return any;
            any = true;
        }
        return any;
    }

    private boolean isUntidy(TidyBoard.Block block) {
        return block.terminals().stream().anyMatch(t -> t.net() != null && t.net().isUntidy())
                || board.overlaps(block);
    }

    private boolean improvePlace(TidyBoard.Block block) {
        boolean better = false;
        boolean untidy = isUntidy(block);
        for (Set<TidyBoard.Block> group : groups(block))
            better |= untidy && compare ? takeBest(group, shifts(block, group, true)) : takeFirst(group, shifts(block, group, untidy));
        return better;
    }

    private boolean takeFirst(Set<TidyBoard.Block> group, List<int[]> shifts) {
        for (int[] shift : shifts)
            if (!isTired() && tryStep(group, shift[0], shift[1], null))
                return true;
        return false;
    }

    /** Compares all moves. The closest one can put the part in the way of others. */
    private boolean takeBest(Set<TidyBoard.Block> group, List<int[]> shifts) {
        int[] best = null;
        long bestGain = 0;
        for (int[] shift : shifts) {
            long gain = isTired() ? 0 : gainOf(group, shift[0], shift[1], null, false);
            if (gain > bestGain) {
                best = shift;
                bestGain = gain;
            }
        }
        return best != null && tryStep(group, best[0], best[1], null);
    }

    /** A part alone, with the inputs and outputs at its pins, and with everything that is connected in a straight line. */
    private Set<Set<TidyBoard.Block>> groups(TidyBoard.Block block) {
        Set<Set<TidyBoard.Block>> groups = new LinkedHashSet<>();
        groups.add(Set.of(block));
        Set<TidyBoard.Block> leaves = new LinkedHashSet<>();
        leaves.add(block);
        for (TidyBoard.Terminal t : block.terminals())
            if (t.net() != null)
                for (TidyBoard.Terminal o : t.net().terminals())
                    if (o.block().terminals().size() == 1 && o.block().isMovable() && t.net().terminals().size() == 2)
                        leaves.add(o.block());
        groups.add(leaves);
        for (boolean horizontal : new boolean[]{true, false}) {
            List<TidyBoard.Block> chain = new ArrayList<>();
            chain.add(block);
            for (int i = 0; i < chain.size() && chain.size() <= MAX_CHAIN; i++)
                for (TidyBoard.Terminal t : chain.get(i).terminals())
                    if (t.net() != null)
                        for (TidyBoard.Terminal o : t.net().terminals())
                            if ((horizontal ? o.y() == t.y() : o.x() == t.x()) && !chain.contains(o.block()))
                                chain.add(o.block());
            if (chain.size() <= MAX_CHAIN && chain.stream().allMatch(TidyBoard.Block::isMovable))
                groups.add(new LinkedHashSet<>(chain));
        }
        return groups;
    }

    /** All small moves that bring a pin of the block in line with a connected pin, or the block in line with its column. */
    private List<int[]> shifts(TidyBoard.Block block, Set<TidyBoard.Block> group, boolean untidy) {
        Set<Integer> xs = new LinkedHashSet<>();
        Set<Integer> ys = new LinkedHashSet<>();
        List<int[]> jumps = new ArrayList<>();
        for (TidyBoard.Terminal t : block.terminals()) {
            if (t.net() == null)
                continue;
            List<TidyBoard.Terminal> others = new ArrayList<>();
            for (TidyBoard.Terminal o : t.net().terminals())
                if (!group.contains(o.block()))
                    others.add(o);
            others.sort(Comparator.comparingInt(o -> Math.abs(o.x() - t.x()) + Math.abs(o.y() - t.y())));
            for (TidyBoard.Terminal o : others.subList(0, Math.min(NEAR_PINS, others.size()))) {
                ys.add(o.y() - t.y());
                xs.add(o.x() - t.x());
                // An input or output can jump to its place in front of the pin.
                if (block.terminals().size() == 1)
                    for (int k = 1; k <= 3; k++)
                        jumps.add(new int[]{o.x() + k * TidyBoard.DX[o.side()] - t.x(), o.y() + k * TidyBoard.DY[o.side()] - t.y()});
            }
        }
        for (TidyBoard.Block other : board.columnOf(block))
            xs.add(other.x() - block.x());
        List<int[]> shifts = new ArrayList<>();
        for (int y : ys)
            shifts.add(new int[]{0, y});
        for (int x : xs)
            shifts.add(new int[]{x, 0});
        for (int i : untidy ? new int[]{1, -1} : new int[0]) {
            shifts.add(new int[]{0, i});
            for (int k = 1; k <= 3; k++) {
                shifts.add(new int[]{k * i, 0});
                // In line, but a little to the side where there is room.
                for (int y : ys)
                    if (y != 0)
                        shifts.add(new int[]{k * i, y});
            }
        }
        shifts.addAll(jumps);
        int max = untidy ? MAX_SHIFT : MAX_SHIFT_NEAT;
        shifts.removeIf(s -> s[0] == 0 && s[1] == 0 || Math.abs(s[0]) > max || Math.abs(s[1]) > max);
        shifts.sort(Comparator.comparingInt(s -> Math.abs(s[0]) + Math.abs(s[1])));
        return shifts;
    }

    /**
     * Moves some blocks and routes their nets again. Takes the step back if it is not better.
     *
     * @return true if the step stays
     */
    private boolean tryStep(Set<TidyBoard.Block> group, int dx, int dy, TidyBoard.Net single) {
        return gainOf(group, dx, dy, single, true) > 0;
    }

    /** @return how much better the step is, 0 if it is not good enough. It stays only if it is good enough and keep is true. */
    private long gainOf(Set<TidyBoard.Block> group, int dx, int dy, TidyBoard.Net single, boolean keepStep) {
        Set<TidyBoard.Net> nets = new LinkedHashSet<>();
        if (single != null)
            nets.add(single);
        for (TidyBoard.Block block : group)
            for (TidyBoard.Terminal t : block.terminals())
                if (t.net() != null)
                    nets.add(t.net());
        for (TidyBoard.Block block : group)
            if (!board.findInWay(block, dx, dy, nets))
                return 0;
        if (nets.size() > MAX_NETS)
            return 0;
        long placeBefore = placeCost(group);
        boolean covered = group.stream().anyMatch(board::overlaps);
        boolean neat = nets.stream().noneMatch(TidyBoard.Net::isUntidy) && !covered;
        if (neat && Math.abs(dx) + Math.abs(dy) > MAX_SHIFT_NEAT)
            return 0;
        int minGain = minGain(group, nets, neat);
        // A repair must not spoil the neat wires around it. Parts that cover each other need more freedom.
        Set<TidyBoard.Net> keep = new LinkedHashSet<>(nets);
        keep.removeIf(net -> net.isUntidy() || covered);
        TidyBoard.Look keepBefore = board.look(keep);
        TidyBoard.Look before = board.look(nets);
        // Straight wires can only get shorter now. That alone is no gain, because the user chose this distance.
        if (before.isStraight())
            minGain += TidyBoard.LENGTH * (Math.abs(dx) + Math.abs(dy));
        List<TidyBoard.Net> order = new ArrayList<>(nets);
        List<int[]> old = clear(order);
        for (TidyBoard.Block block : group)
            board.move(block, dx, dy);
        long limit = before.cost() + placeBefore - placeCost(group) - minGain;
        long spare = limit;
        for (TidyBoard.Net net : nets)
            spare -= shortest(net);
        boolean done = spare >= 0;
        for (TidyBoard.Block block : group)
            done = done && board.hasFreePins(block);
        List<TidyBoard.Net> sorted = new ArrayList<>(order);
        sorted.sort(BY_SPAN);
        for (TidyBoard.Net net : sorted) {
            done = done && router.route(net, net == single || fresh && net.isUntidy() ? null : old.get(order.indexOf(net)), shortest(net) + spare);
            if (!done)
                break;
            spare -= board.look(Set.of(net)).drawing() - shortest(net);
        }
        long gain = 0;
        if (done) {
            TidyBoard.Look after = board.look(nets);
            if (after.cost() <= limit && (neat ? after.isNowhereWorseThan(before) : !board.look(keep).hasMoreCornersThan(keepBefore)))
                gain = limit - after.cost() + 1;
        }
        if (gain > 0 && keepStep)
            return gain;
        for (TidyBoard.Net net : order)
            board.clearRoute(net);
        for (TidyBoard.Block block : group)
            board.move(block, -dx, -dy);
        restore(order, old);
        return gain;
    }

    private static int minGain(Set<TidyBoard.Block> group, Set<TidyBoard.Net> nets, boolean neat) {
        if (group.isEmpty())
            return MIN_GAIN_NEAT;
        if (neat)
            return MIN_GAIN_NEAT_PART;
        return MIN_GAIN + MIN_GAIN_PER_NEAT_NET * (int) nets.stream().filter(net -> !net.isUntidy()).count();
    }

    private long placeCost(Set<TidyBoard.Block> group) {
        long cost = 0;
        for (TidyBoard.Block block : group)
            cost += board.cost(block, group);
        return cost;
    }

    /** No route can be cheaper than this. */
    private static long shortest(TidyBoard.Net net) {
        int[] r = range(net);
        return (long) TidyBoard.LENGTH * (r[2] - r[0] + r[3] - r[1]);
    }

    private List<int[]> clear(List<TidyBoard.Net> nets) {
        List<int[]> old = new ArrayList<>();
        for (TidyBoard.Net net : nets) {
            old.add(net.route());
            board.clearRoute(net);
        }
        return old;
    }

    private void restore(List<TidyBoard.Net> nets, List<int[]> routes) {
        for (TidyBoard.Net net : nets)
            board.clearRoute(net);
        for (int i = 0; i < routes.size(); i++)
            if (routes.get(i) != null)
                board.setRoute(nets.get(i), routes.get(i));
    }

    private static int[] range(TidyBoard.Net net) {
        int[] r = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (TidyBoard.Terminal t : net.terminals()) {
            r[0] = Math.min(r[0], t.x());
            r[1] = Math.min(r[1], t.y());
            r[2] = Math.max(r[2], t.x());
            r[3] = Math.max(r[3], t.y());
        }
        return r;
    }

    private static final Comparator<TidyBoard.Net> BY_SPAN = Comparator.<TidyBoard.Net>comparingInt(net -> {
        int[] r = range(net);
        // A net that can be one straight line comes first.
        return (r[2] == r[0] || r[3] == r[1] ? 0 : 1000) + r[2] - r[0] + r[3] - r[1];
    }).thenComparingInt(TidyBoard.Net::index);
}
