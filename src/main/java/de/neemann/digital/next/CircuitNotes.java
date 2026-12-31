/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Key;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.graphics.GraphicMinMax;
import de.neemann.digital.draw.graphics.Vector;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** An ordinary string attribute. Digital v0.31 preserves keys it does not display. */
final class CircuitNotes {
    private static final Key<String> NOTES = new Key<>("DigitalNextNotes", "");
    /** An arrow belongs to a part if its tip is at most this many pixels away. */
    private static final int MAX_TIP_DISTANCE = 30;

    private CircuitNotes() {
    }

    static void register(Sidecar sidecar, Map<String, Sidecar.Handler> handlers) {
        handlers.put("doc.notes", p -> {
            DocumentSession doc = sidecar.editable(p);
            JSONArray current = read(doc.getCircuit());
            // Other edits do not matter, for example a label that was typed just before.
            if (current == null || !current.similar(p.getJSONArray("before")))
                return JSONObject.NULL;
            JSONArray notes = validate(p.getJSONArray("notes"));
            String data = notes.length() == 0 ? "" : notes.toString();
            if (data.getBytes(StandardCharsets.UTF_8).length > 1024 * 1024)
                throw new IOException("Notes exceed 1 MiB.");
            doc.setText(NOTES, data);
            return sidecar.snapshot(doc);
        });
    }

    /**
     * Moves the tips of the note arrows with the parts they point to
     *
     * @param circuit the circuit before the parts move
     * @param moves   the move of each part
     */
    static void follow(Circuit circuit, Vector[] moves) {
        JSONArray notes = read(circuit);
        if (notes == null)
            return;
        boolean changed = false;
        for (int i = 0; i < notes.length(); i++) {
            JSONObject tip = notes.getJSONObject(i).optJSONObject("arrow");
            int part = tip == null ? -1 : partAt(circuit, tip.getInt("x"), tip.getInt("y"));
            if (part < 0 || moves[part].isZero())
                continue;
            tip.put("x", tip.getInt("x") + moves[part].x).put("y", tip.getInt("y") + moves[part].y);
            changed = true;
        }
        if (changed)
            circuit.getAttributes().set(NOTES, notes.toString());
    }

    /** @return the index of the closest part, or -1 if the point is not at a part */
    private static int partAt(Circuit circuit, int x, int y) {
        int best = -1;
        int bestDistance = MAX_TIP_DISTANCE;
        for (int i = 0; i < circuit.getElements().size(); i++) {
            GraphicMinMax box = circuit.getElements().get(i).getMinMax(true);
            int distance = Math.max(Math.max(box.getMin().x - x, x - box.getMax().x), Math.max(box.getMin().y - y, y - box.getMax().y));
            if (Math.max(0, distance) < bestDistance) {
                bestDistance = Math.max(0, distance);
                best = i;
            }
        }
        return best;
    }

    static JSONArray read(Circuit circuit) {
        try {
            String data = circuit.getAttributes().get(NOTES);
            return data.isEmpty() ? new JSONArray() : validate(new JSONArray(data));
        } catch (RuntimeException | IOException invalid) {
            // Keep unknown or damaged notes untouched. The circuit itself is still usable.
            return null;
        }
    }

    private static JSONArray validate(JSONArray notes) throws IOException {
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.getJSONObject(i);
            String text = note.getString("text");
            if (text.trim().isEmpty() || text.length() > 2000)
                throw new IOException("Invalid note text.");
            checkPoint(note);
            if (note.has("arrow"))
                checkPoint(note.getJSONObject("arrow"));
        }
        return notes;
    }

    private static void checkPoint(JSONObject point) throws IOException {
        for (String key : new String[]{"x", "y"}) {
            Object value = point.get(key);
            if (!(value instanceof Integer) || Math.abs((long) (Integer) value) > 10000000)
                throw new IOException("Invalid note position.");
        }
    }

}
