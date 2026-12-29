/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.ModelCreator;
import junit.framework.TestCase;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;

/** Check the connection to the actual model, including tunnel names and floating bits. */
public class WireReadingTest extends TestCase {
    public void testNet() throws Exception {
        DocumentSession d = new DocumentSession(1, null);
        VisualElement input = d.createElement("In", null).setPos(new Vector(0, 0));
        input.getElementAttributes().setBits(64);
        VisualElement tunnel = d.createElement("Tunnel", null).setPos(new Vector(100, 0));
        tunnel.getElementAttributes().set(Keys.NETNAME, "Data");
        Wire wire = new Wire(input.getPos(), tunnel.getPos());
        Circuit c = d.getCircuit().add(input).add(tunnel).add(wire);
        ModelCreator creator = new ModelCreator(c, d.getLibrary());
        Model model = creator.createModel(true);
        try {
            creator.connectToGui(null);
            model.init();
            ObservableValue value = c.getWires().get(0).getValue();
            value.set(-1L, 1L);
            JSONObject sample = new WireReading(c, model).read(c.getWires().get(0));
            assertEquals("Data", sample.getString("name"));
            assertEquals("18446744073709551614", sample.getString("value"));
            assertEquals("1", sample.getString("floating"));
            assertEquals(64, sample.getInt("bits"));
        } finally {
            model.close();
        }
    }

    /** The block only passes the signal through, so both sides share one model value. */
    public void testTunnelNamesOnBothSidesOfABlock() throws Exception {
        File dir = Files.createTempDirectory("wireReading").toFile();
        File block = new File(dir, "block.dig");
        File main = new File(dir, "main.dig");
        try {
            DocumentSession child = new DocumentSession(1, null);
            Circuit inner = child.getCircuit().add(label(child, "In", "i", 0)).add(label(child, "Out", "o", 100));
            inner.add(new Wire(new Vector(0, 0), new Vector(100, 0))).save(block);
            new Circuit().save(main);

            DocumentSession d = new DocumentSession(2, main);
            Circuit c = d.getCircuit().add(label(d, "In", "D", 0)).add(d.createElement("block.dig", null).setPos(new Vector(100, 0)));
            c.add(tunnel(d, "Address", 0)).add(tunnel(d, "Data", 160)).add(new Wire(new Vector(0, 0), new Vector(100, 0)));
            c.add(new Wire(new Vector(0, 0), new Vector(0, -40))).add(new Wire(new Vector(160, 0), new Vector(160, -40)));
            ModelCreator creator = new ModelCreator(c, d.getLibrary());
            Model model = creator.createModel(true);
            try {
                creator.connectToGui(null);
                model.init();
                WireReading reading = new WireReading(c, model);
                assertEquals(3, c.getWires().size());
                for (Wire wire : c.getWires())
                    assertEquals(wire.p1.x < 160 ? "Address" : "Data", reading.read(wire).getString("name"));
            } finally {
                model.close();
            }
        } finally {
            block.delete();
            main.delete();
            dir.delete();
        }
    }

    private static VisualElement label(DocumentSession d, String type, String label, int x) throws Exception {
        VisualElement e = d.createElement(type, null).setPos(new Vector(x, 0));
        e.getElementAttributes().set(Keys.LABEL, label);
        return e;
    }

    private static VisualElement tunnel(DocumentSession d, String name, int x) throws Exception {
        VisualElement e = d.createElement("Tunnel", null).setPos(new Vector(x, -40));
        e.getElementAttributes().set(Keys.NETNAME, name);
        return e;
    }
}
