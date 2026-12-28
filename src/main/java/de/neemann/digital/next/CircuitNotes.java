/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.Key;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.gui.components.modification.ModifyCircuitAttributes;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** An ordinary string attribute. Digital v0.31 preserves keys it does not display. */
final class CircuitNotes {
    private static final Key<String> NOTES = new Key<>("DigitalNextNotes", "");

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
            ElementAttributes attributes = doc.getCircuit().getAttributes();
            if (!data.equals(attributes.get(NOTES))) {
                // UndoManager copies a missing measurement order as an empty list. Keep the original XML.
                boolean absent = doc.getCircuit().getMeasurementOrdering() == null;
                doc.modify(new ModifyCircuitAttributes(new ElementAttributes(attributes).set(NOTES, data)) {
                    @Override
                    public void modify(Circuit circuit) {
                        super.modify(circuit);
                        if (absent)
                            circuit.setMeasurementOrdering(null);
                    }
                });
            }
            return sidecar.snapshot(doc);
        });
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

    static void remove(Circuit circuit) {
        circuit.getAttributes().set(NOTES, "");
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
