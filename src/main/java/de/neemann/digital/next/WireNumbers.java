/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Follows the numbers of the wires through edits. After each edit the circuit joins and splits its
 * wires and puts them into a new order, so the number of a wire can change. The order in the circuit
 * stays as it is, because it is also the order in the file.
 */
final class WireNumbers {
    /** Requests that wait for longer than this number of edits are refused. */
    private static final int MAX_EDITS = 100;

    /** Version to the wires that got other numbers in it: old number to new numbers. */
    private final TreeMap<Integer, Map<Integer, int[]>> edits = new TreeMap<>();
    /** Numbers from before this version can not be followed. */
    private int oldest;
    /** The version and number of wires that the interface has. */
    private int sentVersion;
    private int sentCount;

    /**
     * Records an edit.
     *
     * @param version the version after the edit
     * @param before  the wires before the edit in their old order, but at the place where the edit moved them
     * @param after   the wires after the edit
     */
    void record(int version, List<Wire> before, List<Wire> after) {
        Map<List<Vector>, Integer> places = new HashMap<>();
        for (int i = 0; i < after.size(); i++)
            places.put(place(after.get(i)), i);
        Map<Integer, int[]> changed = new HashMap<>();
        for (int i = 0; i < before.size(); i++) {
            Integer same = places.get(place(before.get(i)));
            int[] now = same != null ? new int[]{same} : findParts(before.get(i), after);
            if (now.length != 1 || now[0] != i)
                changed.put(i, now);
        }
        edits.put(version, changed);
        if (edits.size() > MAX_EDITS)
            oldest = edits.pollFirstEntry().getKey();
    }

    /**
     * Forgets all edits, because the wires were removed or replaced.
     *
     * @param version the version with the new wires
     */
    void clear(int version) {
        edits.clear();
        oldest = version;
    }

    /**
     * @param version a version
     * @return true if wire numbers of this version can be followed
     */
    boolean knows(int version) {
        return version >= oldest;
    }

    /**
     * @param wires   wire numbers
     * @param version the version they belong to
     * @return the numbers of these wires now. A joined wire has one number, a split wire has several.
     */
    int[] follow(int[] wires, int version) {
        TreeSet<Integer> numbers = new TreeSet<>();
        for (int w : wires)
            numbers.add(w);
        for (Map<Integer, int[]> changed : edits.tailMap(version, false).values()) {
            TreeSet<Integer> next = new TreeSet<>();
            for (int n : numbers) {
                int[] now = changed.get(n);
                if (now == null)
                    next.add(n);
                else
                    for (int i : now)
                        next.add(i);
            }
            numbers = next;
        }
        return numbers.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Returns the changes since the last call, so the interface can follow its selected wires.
     *
     * @param version the version that is sent now
     * @param count   the number of wires in it
     * @return old number to new numbers, only for wires that got other numbers
     */
    JSONObject changesToSend(int version, int count) {
        JSONObject changes = new JSONObject();
        boolean any = false;
        for (Map<Integer, int[]> changed : edits.tailMap(sentVersion, false).values())
            any |= !changed.isEmpty();
        for (int i = 0; any && i < sentCount; i++) {
            int[] now = follow(new int[]{i}, sentVersion);
            if (now.length != 1 || now[0] != i)
                changes.put(Integer.toString(i), now);
        }
        sentVersion = version;
        sentCount = count;
        return changes;
    }

    /** The end points in a fixed order, because the circuit can swap them. */
    private static List<Vector> place(Wire w) {
        boolean swap = w.p1.x > w.p2.x || (w.p1.x == w.p2.x && w.p1.y > w.p2.y);
        return swap ? Arrays.asList(w.p2, w.p1) : Arrays.asList(w.p1, w.p2);
    }

    /** The wires that share a stretch with the given wire, which was joined with others or split. */
    private static int[] findParts(Wire wire, List<Wire> after) {
        List<Vector> a = place(wire);
        ArrayList<Integer> parts = new ArrayList<>();
        for (int i = 0; i < after.size(); i++) {
            List<Vector> b = place(after.get(i));
            if (overlap(a.get(0), a.get(1), b.get(0), b.get(1)))
                parts.add(i);
        }
        return parts.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Only horizontal and vertical wires are joined and split. */
    private static boolean overlap(Vector a1, Vector a2, Vector b1, Vector b2) {
        if (a1.y == a2.y && b1.y == b2.y && a1.y == b1.y)
            return Math.max(a1.x, b1.x) < Math.min(a2.x, b2.x);
        if (a1.x == a2.x && b1.x == b2.x && a1.x == b1.x)
            return Math.max(a1.y, b1.y) < Math.min(a2.y, b2.y);
        return false;
    }
}
