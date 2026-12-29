/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.graphics.VectorFloat;
import de.neemann.digital.fsm.State;
import de.neemann.digital.fsm.Transition;
import junit.framework.TestCase;

import java.util.ArrayList;
import java.util.List;

/**
 * A new transition goes around the states that are in its way.
 */
public class TransitionPlaceTest extends TestCase {
    private static final double R = 70;

    private static List<State> machine(double[]... places) {
        List<State> states = new ArrayList<>();
        for (double[] p : places)
            states.add(new State("S" + states.size()).setPosition(new VectorFloat((float) p[0], (float) p[1])));
        return states;
    }

    /** Adds a transition and returns its middle point. */
    private static double[] add(List<State> states, List<Transition> transitions, int from, int to) {
        State a = states.get(from);
        State b = states.get(to);
        VectorFloat p = new TransitionPlace(a, b, states, transitions).find(a.getPos().add(b.getPos()).mul(0.5f));
        Transition t = new Transition(a, b, "");
        t.setPos(p);
        transitions.add(t);
        return new double[]{p.getXFloat(), p.getYFloat()};
    }

    /** Smallest distance between the curve of the editor and a point. The curve ends on circles around a and b. */
    private static double distance(double[] a, double[] b, double[] mid, double[] to) {
        double la = Math.hypot(mid[0] - a[0], mid[1] - a[1]);
        double lb = Math.hypot(mid[0] - b[0], mid[1] - b[1]);
        double min = Double.MAX_VALUE;
        for (double t = 0; t <= 1; t += 0.005) {
            double[] p = new double[2];
            for (int i = 0; i < 2; i++) {
                double s = a[i] + (mid[i] - a[i]) / la * R;
                double e = b[i] + (mid[i] - b[i]) / lb * R;
                p[i] = (1 - t) * (1 - t) * s + 2 * t * (1 - t) * (2 * mid[i] - (s + e) / 2) + t * t * e;
            }
            min = Math.min(min, Math.hypot(p[0] - to[0], p[1] - to[1]));
        }
        return min;
    }

    private static final double[][] ROW = {{0, 0}, {300, 0}, {600, 0}};

    public void testBendsAroundStateInTheWay() {
        double[][][] places = {ROW, {{0, 0}, {0, 250}, {0, 500}}, {{0, 0}, {290, 190}, {600, 400}}, {{0, 0}, {200, 40}, {600, 0}}};
        for (double[][] s : places) {
            double[] mid = add(machine(s), new ArrayList<>(), 2, 0);
            assertTrue(distance(s[2], s[0], mid, s[1]) > R + 10);
            // the label is above the middle point
            assertTrue(Math.hypot(mid[0] - s[1][0], mid[1] - 10 - s[1][1]) > R + 10);
        }
    }

    public void testSeveralBentArrowsStayApart() {
        List<State> states = machine(ROW);
        List<Transition> transitions = new ArrayList<>();
        double[] there = add(states, transitions, 0, 2);
        double[] back = add(states, transitions, 2, 0);
        double[] again = add(states, transitions, 0, 2);
        for (double[] p : new double[][]{there, back, again})
            assertTrue(distance(ROW[0], ROW[2], p, ROW[1]) > R + 10);
        assertTrue(Math.hypot(there[0] - back[0], there[1] - back[1]) > 40);
        assertTrue(Math.hypot(there[0] - again[0], there[1] - again[1]) > 40);
        assertTrue(Math.hypot(back[0] - again[0], back[1] - again[1]) > 40);
    }

    public void testLongArrowCrossingAStateBetweenSamples() {
        double[][] places = {{0, 0}, {1170, 0}, {6540, 0}};
        double[] mid = add(machine(places), new ArrayList<>(), 0, 2);
        assertTrue(distance(places[0], places[2], mid, places[1]) > R + 10);
    }

    public void testFreeWayIsUnchanged() {
        double[] straight = add(machine(ROW), new ArrayList<>(), 0, 1);
        assertEquals(150, straight[0], 0);
        assertEquals(0, straight[1], 0);
    }

    public void testStatesAtTheSamePlace() {
        double[] p = add(machine(new double[]{0, 0}, new double[]{0, 0}, new double[]{0, 0}), new ArrayList<>(), 0, 1);
        assertEquals(0, p[0], 0);
        assertEquals(0, p[1], 0);
    }
}
