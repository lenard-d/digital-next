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
            JSONObject sample = new WireReading(c, model).read(value);
            assertEquals("Data", sample.getString("name"));
            assertEquals("18446744073709551614", sample.getString("value"));
            assertEquals("1", sample.getString("floating"));
            assertEquals(64, sample.getInt("bits"));
        } finally {
            model.close();
        }
    }
}
