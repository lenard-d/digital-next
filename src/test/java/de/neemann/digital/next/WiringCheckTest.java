/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.integration.FileScanner;
import de.neemann.digital.integration.Resources;
import junit.framework.TestCase;
import org.json.JSONArray;

import java.io.File;

/** Compare the drawing check with Digital's own model construction. */
public class WiringCheckTest extends TestCase {
    private int checked;

    public void testBundledCircuits() throws Exception {
        File root = Resources.getRoot();
        new FileScanner(this::check).noOutput().scan(new File(root.getParentFile().getParentFile(), "main/dig"));
        new FileScanner(this::check).noOutput().scan(new File(root, "dig"));
        assertTrue("checked " + checked, checked > 500);
    }

    private void check(File file) throws Exception {
        DocumentSession doc;
        try {
            doc = new DocumentSession(1, file);
        } catch (Exception unreadable) {
            return;
        }
        JSONArray result = inspect(doc);
        checked++;
        for (int i = 0; i < result.length(); i++) {
            String kind = result.getJSONObject(i).getString("kind");
            if ("shared".equals(kind) || "nearOutput".equals(kind))
                continue;
            try {
                DocumentSession reference = new DocumentSession(2, file);
                new ModelCreator(reference.getCircuit(), reference.getLibrary()).createModel(true);
            } catch (Exception rejected) {
                return;
            }
            fail(file + " " + result);
        }
    }

    public void testGapAndRepair() throws Exception {
        DocumentSession doc = new DocumentSession(1, null);
        doc.getCircuit().add(part(doc, "In", 0)).add(part(doc, "Out", 100));
        doc.getCircuit().add(new Wire(new Vector(0, 0), new Vector(80, 0)));
        assertEquals("gap", inspect(doc).getJSONObject(0).getString("kind"));
        doc.getCircuit().add(new Wire(new Vector(80, 0), new Vector(100, 0)));
        assertEquals(0, inspect(doc).length());
        assertNull(doc.getCircuit().getWires().get(0).getValue());
    }

    public void testLooseEndNearUnusedOutputIsOnlyAHint() throws Exception {
        DocumentSession doc = new DocumentSession(1, null);
        doc.getCircuit().add(part(doc, "In", 0));
        doc.getCircuit().add(new Wire(new Vector(20, 0), new Vector(100, 0)));
        assertEquals("nearOutput", inspect(doc).getJSONObject(0).getString("kind"));
        new ModelCreator(doc.getCircuit(), doc.getLibrary()).createModel(true);
    }

    public void testBusAndWidth() throws Exception {
        DocumentSession doc = new DocumentSession(1, null);
        VisualElement source = part(doc, "In", 0);
        doc.getCircuit().add(source).add(part(doc, "In", 100));
        doc.getCircuit().add(new Wire(new Vector(0, 0), new Vector(100, 0)));
        assertEquals("shared", inspect(doc).getJSONObject(0).getString("kind"));
        source.getElementAttributes().set(Keys.BITS, 4);
        assertEquals("error", inspect(doc).getJSONObject(0).getString("kind"));
    }

    public void testMissingFileAndMultipleInputs() throws Exception {
        DocumentSession doc = new DocumentSession(1, null);
        doc.getCircuit().add(part(doc, "And", 100));
        assertEquals(2, inspect(doc).length());
        doc.getCircuit().add(part(doc, "absent.dig", 240));
        assertEquals(240, inspect(doc).getJSONObject(0).getInt("x"));
    }

    private JSONArray inspect(DocumentSession doc) {
        return WiringCheck.inspect(doc.getCircuit().createDeepCopy(), doc.getLibrary().getRootFilePath());
    }

    private VisualElement part(DocumentSession doc, String name, int x) {
        return doc.createElement(name, null).setPos(new Vector(x, 0));
    }
}
