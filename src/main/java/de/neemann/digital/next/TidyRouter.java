/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds the cheapest right-angled route of one net (A* on the grid). A route never touches a foreign pin,
 * never shares a line with another net and crosses other nets only straight. So it cannot connect anything else.
 */
final class TidyRouter {
    /** A route may leave the area of its pins by this many grid steps. */
    private static final int DETOUR = 8;
    private static final int LONG_DETOUR = 30;

    private final TidyBoard board;
    /** Cost and origin of each state. A state is a point and the direction of the last step. */
    private final int[] cost;
    private final int[] from;
    private final int[] round;
    private int currentRound;
    private long[] heap = new long[1024];
    private int heapSize;
    private long work;
    private boolean overParts;

    /** The area of the pins that are still open. The search goes there first. */
    private int targetX1;
    private int targetY1;
    private int targetX2;
    private int targetY2;

    private int minX;
    private int minY;
    private int maxX;
    private int maxY;

    TidyRouter(TidyBoard board) {
        this.board = board;
        cost = new int[4 * board.points()];
        from = new int[cost.length];
        round = new int[cost.length];
    }

    /** @return the number of steps so far. The search stops by this number and not by time, so results are repeatable. */
    long work() {
        return work;
    }

    /**
     * Finds and sets the route
     *
     * @param net the net, it has no route
     * @param old the old route or null. What is still usable of it stays.
     * @param maxCost a route that costs more is of no use
     * @return false if there is no such route
     */
    boolean route(TidyBoard.Net net, int[] old, long maxCost) {
        return routeWithin(DETOUR, net, old, maxCost);
    }

    /** Finds a route at any cost: far around, or over a part that covers the pin. The part can move away later. */
    boolean routeAnyWay(TidyBoard.Net net, int[] old) {
        if (routeWithin(DETOUR, net, old, Long.MAX_VALUE) || routeWithin(LONG_DETOUR, net, null, Long.MAX_VALUE))
            return true;
        overParts = true;
        boolean done = routeWithin(DETOUR, net, null, Long.MAX_VALUE);
        overParts = false;
        return done;
    }

    private boolean routeWithin(int detour, TidyBoard.Net net, int[] old, long maxCost) {
        List<TidyBoard.Terminal> open = new ArrayList<>(net.terminals());
        minX = Integer.MAX_VALUE;
        minY = Integer.MAX_VALUE;
        maxX = Integer.MIN_VALUE;
        maxY = Integer.MIN_VALUE;
        TidyBoard.Terminal start = open.get(0);
        for (TidyBoard.Terminal t : open) {
            minX = Math.min(minX, t.x() - detour);
            minY = Math.min(minY, t.y() - detour);
            maxX = Math.max(maxX, t.x() + detour);
            maxY = Math.max(maxY, t.y() + detour);
            if (t.isOutput() && !start.isOutput())
                start = t;
        }
        int[] route = old == null ? new int[0] : board.usable(net, old);
        if (route.length == 0)
            open.remove(start);
        else {
            for (int e : route) {
                minX = Math.min(minX, board.column(e / 2) - 2);
                maxX = Math.max(maxX, board.column(e / 2) + 2);
                minY = Math.min(minY, board.row(e / 2) - 2);
                maxY = Math.max(maxY, board.row(e / 2) + 2);
            }
            board.setRoute(net, route);
            open.removeIf(t -> board.isAtPoint(net, t));
        }
        while (!open.isEmpty()) {
            int end = search(net, start, route, open, maxCost - (long) TidyBoard.LENGTH * route.length);
            if (end < 0) {
                board.clearRoute(net);
                return false;
            }
            route = extend(route, end);
            board.setRoute(net, route);
            int reached = end / 4;
            open.removeIf(t -> board.point(t.x(), t.y()) == reached);
        }
        return true;
    }

    /** Searches from all points of the route to the closest open pin. */
    private int search(TidyBoard.Net net, TidyBoard.Terminal start, int[] route, List<TidyBoard.Terminal> open, long maxCost) {
        currentRound++;
        heapSize = 0;
        targetX1 = Integer.MAX_VALUE;
        targetY1 = Integer.MAX_VALUE;
        targetX2 = Integer.MIN_VALUE;
        targetY2 = Integer.MIN_VALUE;
        for (TidyBoard.Terminal t : open) {
            targetX1 = Math.min(targetX1, t.x());
            targetY1 = Math.min(targetY1, t.y());
            targetX2 = Math.max(targetX2, t.x());
            targetY2 = Math.max(targetY2, t.y());
        }
        int owner = net.index() + 1;
        if (route.length == 0) {
            int p = board.point(start.x(), start.y());
            for (int d = 0; d < 4; d++)
                step(p, d, board.pinCost(start, d), -1, net);
        } else
            for (int e : route) {
                startAt(e / 2, net);
                startAt((e & 1) == 0 ? e / 2 + 1 : e / 2 + board.width(), net);
            }
        while (heapSize > 0) {
            long first = poll();
            int state = (int) first;
            int estimate = (int) (first >>> 32);
            if (estimate > maxCost)
                return -1;
            int p = state / 4;
            int c = cost[state];
            if (c + distance(board.column(p), board.row(p)) < estimate)
                continue;
            work++;
            int direction = state % 4;
            if (board.pinOwner(p) == owner)
                for (TidyBoard.Terminal t : open)
                    if (board.point(t.x(), t.y()) == p)
                        return state;
            boolean crossing = board.foreignAt(p, owner);
            for (int d = 0; d < 4; d++)
                if (d == direction)
                    step(p, d, c, state, net);
                else if (d != (direction ^ 1) && !crossing)
                    step(p, d, c + TidyBoard.BEND, state, net);
        }
        return -1;
    }

    /** The way that is left is at least this expensive. */
    private int distance(int x, int y) {
        return TidyBoard.LENGTH * (Math.max(0, Math.max(targetX1 - x, x - targetX2)) + Math.max(0, Math.max(targetY1 - y, y - targetY2)));
    }

    private void startAt(int p, TidyBoard.Net net) {
        int owner = net.index() + 1;
        if (board.foreignAt(p, owner))
            return;
        boolean pin = board.pinOwner(p) != 0;
        for (int d = 0; d < 4; d++) {
            // Digital joins two pieces in one line. A pin between them would lose its connection.
            if (board.hasLine(p, d, owner) || (pin && board.hasLine(p, d ^ 1, owner)))
                continue;
            step(p, d, pin ? TidyBoard.BESIDE_PIN : TidyBoard.BRANCH, -1, net);
        }
    }

    private void step(int p, int direction, int costSoFar, int origin, TidyBoard.Net net) {
        int owner = net.index() + 1;
        int e = board.edge(p, direction);
        if (board.isTaken(e) || !overParts && board.isCovered(e))
            return;
        int q = board.neighbour(p, direction);
        int x = board.column(q);
        int y = board.row(q);
        if (x < minX || x > maxX || y < minY || y > maxY || !board.isInside(x, y))
            return;
        int c = costSoFar + TidyBoard.LENGTH + board.placeCost(e) + board.exitCost(q, owner);
        int pin = board.pinOwner(q);
        if (pin != 0 && pin != owner)
            return;
        if (pin == owner)
            for (TidyBoard.Terminal t : net.terminals())
                if (t.x() == x && t.y() == y)
                    c += board.pinCost(t, direction ^ 1);
        if (board.foreignAt(q, owner)) {
            if (pin != 0 || !board.canCross(q, direction, owner))
                return;
            c += 2 * TidyBoard.CROSSING;
        }
        for (int d = 0; d < 4; d++)
            if (board.hasLine(q, d, owner))
                return;
        if (origin >= 0 && board.pinOwner(p) != 0)
            return;
        int state = 4 * q + direction;
        if (round[state] == currentRound && cost[state] <= c)
            return;
        round[state] = currentRound;
        cost[state] = c;
        from[state] = origin;
        add((long) (c + distance(x, y)) << 32 | state);
    }

    private int[] extend(int[] route, int end) {
        int[] edges = Arrays.copyOf(route, route.length + 16);
        int n = route.length;
        for (int state = end; state >= 0; state = from[state]) {
            if (n == edges.length)
                edges = Arrays.copyOf(edges, 2 * n);
            edges[n++] = board.edge(state / 4, state % 4 ^ 1);
        }
        return Arrays.copyOf(edges, n);
    }

    // ---------- a heap of numbers, the smallest first ----------

    private void add(long value) {
        if (heapSize == heap.length)
            heap = Arrays.copyOf(heap, 2 * heapSize);
        int i = heapSize++;
        while (i > 0 && heap[(i - 1) / 2] > value) {
            heap[i] = heap[(i - 1) / 2];
            i = (i - 1) / 2;
        }
        heap[i] = value;
    }

    private long poll() {
        long first = heap[0];
        long last = heap[--heapSize];
        int i = 0;
        while (true) {
            int child = 2 * i + 1;
            if (child >= heapSize)
                break;
            if (child + 1 < heapSize && heap[child + 1] < heap[child])
                child++;
            if (heap[child] >= last)
                break;
            heap[i] = heap[child];
            i = child;
        }
        heap[i] = last;
        return first;
    }
}
