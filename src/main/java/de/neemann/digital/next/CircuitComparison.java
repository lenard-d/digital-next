/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.SyncAccess;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/** Render isolated copies. Comparing must not change the document, its undo history or the SVG cache. */
final class CircuitComparison {
    private CircuitComparison() {
    }

    static JSONObject read(DocumentSession current, String path) throws Exception {
        DocumentSession reference = path == null ? current : new DocumentSession(0, new File(path));
        Circuit before = path == null ? current.savedCircuit() : reference.getCircuit();
        return new JSONObject().put("before", describe(reference, before))
                .put("after", describe(current, current.getCircuit().createDeepCopy()));
    }

    private static JSONObject describe(DocumentSession session, Circuit circuit) throws Exception {
        JSONObject snapshot = new SnapshotRenderer().render(session, circuit, SyncAccess.NOSYNC, null);
        JSONArray elements = snapshot.getJSONArray("elements");
        int index = 0;
        for (VisualElement part : circuit.getElements()) {
            ElementTypeDescription type = session.getType(part);
            JSONArray attributes = AttributeCodec.describe(type.getAttributeList(), part.getElementAttributes(), type);
            JSONObject values = new JSONObject();
            for (int i = 0; i < attributes.length(); i++) {
                JSONObject attribute = attributes.getJSONObject(i);
                values.put(attribute.getString("key"), attribute.get("value"));
            }
            elements.getJSONObject(index++).put("values", values);
        }
        return snapshot;
    }
}
