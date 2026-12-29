/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.graphics.VectorFloat;
import de.neemann.digital.fsm.State;
import de.neemann.digital.fsm.Transition;

import java.util.List;

/**
 * Finds a place for a new transition. If another state is in the way of the arrow or of its
 * label, the arrow bends around that state.
 */
final class TransitionPlace {
    /** Free space between an arrow and a state. */
    private static final float GAP = 14;
    /** Smallest distance between the middle points of a bent arrow and another arrow. */
    private static final float APART = 45;
    /** Room for a short label above the middle point: half of its width, and its height. */
    private static final float LABEL_WIDTH = 40;
    private static final float LABEL_HEIGHT = 28;
    private static final float STEP = 10;
    private static final int MAX_STEPS = 200;
    private static final int SAMPLES = 32;

    private final State from;
    private final State to;
    private final List<State> states;
    private final List<Transition> transitions;

    TransitionPlace(State from, State to, List<State> states, List<Transition> transitions) {
        this.from = from;
        this.to = to;
        this.states = states;
        this.transitions = transitions;
    }

    /**
     * @param usual the usual middle point of the arrow
     * @return the usual point, or the nearest one where the arrow and its label cover no other state
     */
    VectorFloat find(VectorFloat usual) {
        VectorFloat dir = to.getPos().sub(from.getPos());
        if (from == to || dir.len() == 0 || isClear(usual))
            return usual;

        VectorFloat mid = from.getPos().add(to.getPos()).mul(0.5f);
        VectorFloat side = usual.sub(mid);
        float bend = side.len();
        if (bend > 0)
            side = side.norm();
        else {
            // Up, because the outputs of a state are below it. To the right of a vertical arrow.
            side = dir.norm().getOrthogonal();
            if (side.getYFloat() > 0 || (side.getYFloat() == 0 && side.getXFloat() < 0))
                side = side.mul(-1);
        }
        for (int i = 0; i < MAX_STEPS; i++) {
            float b = bend + i * STEP;
            for (VectorFloat p : new VectorFloat[]{mid.add(side.mul(b)), mid.sub(side.mul(b))})
                if (isClear(p) && isApart(p))
                    return p;
        }
        return usual;
    }

    private boolean isApart(VectorFloat p) {
        for (Transition t : transitions)
            if (t.getPos().sub(p).len() < APART)
                return false;
        return true;
    }

    private boolean isClear(VectorFloat p) {
        // The same curve as in the editor (curve.ts): from circle to circle, through p.
        VectorFloat start = border(from, p);
        VectorFloat end = border(to, p);
        VectorFloat control = p.mul(2).sub(start.add(end).mul(0.5f));
        for (State s : states) {
            if (s == from || s == to)
                continue;
            float r = s.getVisualRadius();
            float x = clamp(s.getPos().getXFloat(), p.getXFloat() - LABEL_WIDTH, p.getXFloat() + LABEL_WIDTH);
            float y = clamp(s.getPos().getYFloat(), p.getYFloat() - LABEL_HEIGHT, p.getYFloat());
            if (s.getPos().sub(new VectorFloat(x, y)).len() < r)
                return false;
            VectorFloat previous = start;
            for (int i = 1; i <= SAMPLES; i++) {
                float t = i / (float) SAMPLES;
                VectorFloat q = start.mul((1 - t) * (1 - t)).add(control.mul(2 * t * (1 - t))).add(end.mul(t * t));
                // On long arrows a whole state can fit between two samples.
                VectorFloat segment = q.sub(previous);
                float squared = segment.mul(segment);
                float u = squared == 0 ? 0 : clamp(s.getPos().sub(previous).mul(segment) / squared, 0, 1);
                if (s.getPos().sub(previous.add(segment.mul(u))).len() < r + GAP)
                    return false;
                previous = q;
            }
        }
        return true;
    }

    private static VectorFloat border(State s, VectorFloat p) {
        VectorFloat d = p.sub(s.getPos());
        return d.len() == 0 ? s.getPos() : s.getPos().add(d.norm().mul(s.getVisualRadius()));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
