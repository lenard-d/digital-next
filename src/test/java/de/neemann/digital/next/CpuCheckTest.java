/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Signal;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.memory.DataField;
import de.neemann.digital.core.memory.EEPROM;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.next.cpu.RiscvCpu;
import de.neemann.digital.next.cpu.RiscvCpu.Fault;
import de.neemann.digital.next.cpu.RiscvCpu.Kind;
import de.neemann.digital.next.cpu.RiscvCpu.Option;
import junit.framework.TestCase;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The comparison of a CPU through the JSON protocol, like the user interface does it.
 */
public class CpuCheckTest extends TestCase {
    private ByteArrayOutputStream out;
    private Sidecar sidecar;
    private File file;
    private int doc;

    @Override
    protected void setUp() throws Exception {
        out = new ByteArrayOutputStream();
        sidecar = new Sidecar(new Protocol(new PrintStream(out, true)), 1);
        file = new File(Files.createTempDirectory("dn-cpu").toFile(), "cpu.dig");
    }

    private Object call(String method, JSONObject params) {
        out.reset();
        sidecar.handle(new JSONObject().put("id", 1).put("method", method).put("params", params).toString());
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optInt("id") == 1) {
                assertFalse(line, o.has("error"));
                return o.get("result");
            }
        }
        throw new AssertionError("no answer for " + method);
    }

    private JSONObject ask(String method, Object... params) {
        JSONObject p = new JSONObject().put("docId", doc);
        for (int i = 0; i < params.length; i += 2)
            p.put((String) params[i], params[i + 1]);
        return (JSONObject) call(method, p);
    }

    private void open(Circuit circuit) throws Exception {
        circuit.save(file);
        doc = ((JSONObject) call("doc.open", new JSONObject().put("path", file.getPath()))).getInt("docId");
    }

    private static String chosen(JSONObject parts, String role) {
        return parts.getJSONObject("roles").getJSONObject(role).getString("chosen");
    }

    public void testChoiceIsStoredAndCanBeUndone() throws Exception {
        open(RiscvCpu.create(Kind.SINGLE, null));
        ask("doc.save", "path", file.getPath());
        String opened = Files.readString(file.toPath());
        String memory = chosen(ask("cpu.parts"), "memory");
        assertTrue(ask("cpu.compare", "program", "memory").getBoolean("memoryCompared"));
        ask("doc.save", "path", file.getPath());
        assertEquals("a comparison must not change the file", opened, Files.readString(file.toPath()));

        ask("cpu.choose", "role", "memory", "part", "");
        assertEquals("", chosen(ask("cpu.parts"), "memory"));
        assertFalse(ask("cpu.compare", "program", "memory").getBoolean("memoryCompared"));
        ask("doc.save", "path", file.getPath());
        // Digital keeps attributes that it does not know, so a file that it saves still has the choice.
        Circuit read = Circuit.loadCircuit(file, new ShapeFactory(new ElementLibrary()));
        read.save(file);
        doc = ((JSONObject) call("doc.open", new JSONObject().put("path", file.getPath()))).getInt("docId");
        assertEquals("", chosen(ask("cpu.parts"), "memory"));

        ask("cpu.choose", "role", "memory", "part", memory);
        ask("doc.undo");
        assertEquals("", chosen(ask("cpu.parts"), "memory"));
    }

    public void testMissingPartIsAProblem() throws Exception {
        doc = ((JSONObject) call("doc.new", new JSONObject())).getInt("docId");
        assertEquals(0, ask("cpu.parts").getJSONObject("roles").getJSONObject("pc").getJSONArray("options").length());
        assertEquals("missingRegisters", ask("cpu.compare", "program", "loop").getString("problem"));
    }

    /** The simulation shows the moment before the difference, and the next clock change shows the difference. */
    public void testSimulationStandsBeforeTheDifference() throws Exception {
        open(RiscvCpu.create(Kind.SINGLE, Fault.SUB_ADDS, Option.SINGLE_REGISTERS));
        JSONObject r = ask("cpu.compare", "program", "arithmetic");
        assertEquals(5, r.getInt("place"));
        JSONArray context = r.getJSONArray("context");
        assertEquals("sub x5, x1, x2", context.getJSONObject(context.length() - 1).getString("text"));

        ask("sim.start", "cpu", new JSONObject().put("program", "arithmetic").put("parts", r.getJSONObject("parts")).put("halfCycles", r.getInt("halfCycles")));
        Simulation s = sidecar.getSimulations().get(doc);
        assertEquals("the register before it is correct", 2, register(s, "x4"));
        assertEquals(0, register(s, "x5"));
        call("sim.clock", new JSONObject().put("docId", doc));
        assertEquals(2, register(s, "x5"));
        assertEquals("the program counter goes on too", 0x14, register(s, "PC"));
        call("sim.stop", new JSONObject().put("docId", doc));
    }

    private static long register(Simulation s, String label) {
        for (Signal signal : s.getModel().getSignals())
            if (signal.getName().equals(label))
                return signal.getValue().getValue();
        throw new AssertionError("no register " + label);
    }

    /** An EEPROM keeps its content after a simulation. The program of the comparison must not stay there. */
    public void testProgramOfTheUserStays() throws Exception {
        Circuit c = RiscvCpu.create(Kind.SINGLE, null, Option.PROGRAM_IN_EEPROM);
        DataField ofTheUser = new DataField(1);
        ofTheUser.setData(0, 0x13);
        for (VisualElement v : c.getElements())
            if (v.equalsDescription(EEPROM.DESCRIPTION))
                v.setAttribute(Keys.DATA, ofTheUser);
        open(c);
        ask("doc.save", "path", file.getPath());
        String before = Files.readString(file.toPath());
        JSONObject r = ask("cpu.compare", "program", "loop");
        assertEquals("equal", r.getString("kind"));
        ask("sim.start", "cpu", new JSONObject().put("program", "loop").put("parts", r.getJSONObject("parts")).put("halfCycles", 9));
        call("sim.stop", new JSONObject().put("docId", doc));
        ask("doc.save", "path", file.getPath());
        assertEquals(before, Files.readString(file.toPath()));
    }
}
