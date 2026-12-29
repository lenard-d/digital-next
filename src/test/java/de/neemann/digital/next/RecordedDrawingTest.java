/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.memory.Register;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.integration.Resources;
import junit.framework.TestCase;
import org.json.JSONObject;

import java.io.File;

/** A recorded register value must survive later changes and the end of the run. */
public class RecordedDrawingTest extends TestCase {
    public void testRegister() throws Exception {
        File file = new File(Resources.getRoot(), "dig/analyze/analyzeTestRegister.dig");
        DocumentSession doc = new DocumentSession(1, file);
        ModelCreator creator = new ModelCreator(doc.getCircuit(), doc.getLibrary());
        Model model = creator.createModel(true);
        try {
            creator.connectToGui(null);
            model.init();
            RecordedDrawing history = new RecordedDrawing(doc.getCircuit(), creator, false);
            Register register = (Register) creator.getEntries("Register").get(0).getElement();
            register.setValue(0);
            JSONObject low = (JSONObject) history.capture();
            register.setValue(3);
            JSONObject high = (JSONObject) history.capture();
            assertEquals("0", low.getJSONArray("registers").getJSONArray(0).getString(1));
            assertEquals("3", high.getJSONArray("registers").getJSONArray(0).getString(1));
            assertFalse(low.getString("svg").equals(high.getString("svg")));
            assertEquals("clock", new RecordedDrawing(doc.getCircuit(), creator, true).capture());
        } finally {
            model.close();
        }
    }
}
