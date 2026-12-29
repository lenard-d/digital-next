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
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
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

    /** The element on the screen that the simulation marks, for example "Register x5", and what the panel says about it. */
    private String place(String program) {
        JSONObject r = ask("cpu.compare", "program", program);
        JSONObject cpu = new JSONObject(r.toString()).put("program", program);
        JSONObject frame = ask("sim.start", "cpu", cpu);
        JSONObject p = frame.getJSONObject("cpuPlace");
        StringBuilder text = new StringBuilder();
        for (Object i : p.getJSONArray("elements")) {
            JSONObject e = frame.getJSONArray("elements").getJSONObject((Integer) i);
            text.append(e.getString("name")).append(' ').append(e.optString("label")).append(' ');
        }
        call("sim.stop", new JSONObject().put("docId", doc));
        return text + p.optJSONArray("labels").toString() + p.optInt("same") + p.optString("inside") + p.optString("file");
    }

    public void testPlaceOfTheDifference() throws Exception {
        open(RiscvCpu.create(Kind.SINGLE, Fault.SUB_ADDS));
        assertEquals("RegisterFile Registers [\"Registers\"]1", place("arithmetic"));
        open(RiscvCpu.create(Kind.SINGLE, Fault.SUB_ADDS, Option.REGISTERS_IN_TWO_RAMS));
        assertEquals("a part without a label has no invented one", "RAMDualAccess  []2", place("arithmetic"));
        open(RiscvCpu.create(Kind.SINGLE, Fault.STORE_NEVER));
        assertEquals("RAMDualPort Data [\"Data\"]1", place("memory"));
        open(RiscvCpu.create(Kind.SINGLE, Fault.STORE_BYTE_WRONG_PLACE, Option.BYTE_RAMS));
        assertEquals("only the bytes that are wrong", "RAMDualPort Data 0 RAMDualPort Data 1 [\"Data 0\",\"Data 1\"]1", place("memory"));
        open(RiscvCpu.create(Kind.SINGLE, Fault.BRANCH_NEVER));
        assertEquals("Register PC [\"PC\"]1", place("branches"));
        open(RiscvCpu.create(Kind.SINGLE, Fault.PC_STUCK));
        assertEquals("nobody knows why it does not go on", "[]0", place("arithmetic"));
    }

    /** If two registers have the label x5, the comparison reads the first one in the file. Only this one gets the mark. */
    public void testPlaceWithTheSameLabelTwice() throws Exception {
        File trace = new File(file.getParentFile(), "own.trace");
        Files.writeString(trace.toPath(), "RV32I trace 1\nword 00000000 00500093\nword 00000004 ffd00113\nword 00000008 402082b3\nword 0000000c 0000006f\n"
                + "step 00000000 00500093 x1=00000005 | addi x1, x0, 5\nstep 00000004 ffd00113 x2=fffffffd | addi x2, x0, -3\n"
                + "step 00000008 402082b3 x5=00000008 | sub x5, x1, x2\nstep 0000000c 0000006f | jal x0, 0xc\nend loop\n");
        for (String other : new String[]{"x4", "x6"}) {
            Circuit c = RiscvCpu.create(Kind.SINGLE, Fault.SUB_ADDS, Option.SINGLE_REGISTERS);
            int first = -1;
            for (int i = c.getElements().size() - 1; i >= 0; i--) {
                VisualElement v = c.getElements().get(i);
                String label = v.getElementAttributes().getLabel();
                if (label.equals(other))
                    v.setAttribute(Keys.LABEL, "x5");
                if (label.equals(other) || label.equals("x5"))
                    first = i;
            }
            open(c);
            JSONObject cpu = ask("cpu.compare", "path", trace.getPath()).put("path", trace.getPath());
            JSONObject p = ask("sim.start", "cpu", cpu).getJSONObject("cpuPlace");
            assertEquals("[" + first + "]", p.getJSONArray("elements").toString());
            assertEquals("the panel tells that there are two", 2, p.getInt("same"));
            call("sim.stop", new JSONObject().put("docId", doc));
        }
    }

    /** The CPU is two levels deep, and the circuit on the screen has two of the outer subcircuits. */
    public void testPlaceInSubcircuits() throws Exception {
        File folder = file.getParentFile();
        for (Fault fault : new Fault[]{Fault.SUB_ADDS, null}) {
            Circuit cpu = RiscvCpu.create(Kind.SINGLE, fault, Option.SINGLE_REGISTERS);
            for (VisualElement v : cpu.getElements())
                if (v.getElementName().equals("Clock"))
                    v.setAttribute(Keys.LABEL, "clk");
            cpu.save(new File(folder, fault == null ? "good.dig" : "cpu.dig"));
        }
        around(folder, "clk", "cpu.dig").save(new File(folder, "board.dig"));
        around(folder, "clk", "good.dig").save(new File(folder, "goodboard.dig"));
        file = new File(folder, "main.dig");
        Circuit main = around(folder, "clk", "goodboard.dig", "board.dig");
        main.save(file);
        doc = ((JSONObject) call("doc.open", new JSONObject().put("path", file.getPath()))).getInt("docId");
        ask("cpu.choose", "role", "registers", "part", "U2/labelled");
        ask("cpu.choose", "role", "pc", "part", "U2/Register:PC");
        ask("cpu.choose", "role", "program", "part", "U2/ROM:Program");
        ask("cpu.choose", "role", "memory", "part", "U2/RAMDualPort:Data");
        assertEquals("board.dig U2 [\"x5\"]1U2cpu.dig", place("arithmetic"));
    }

    /** A clock and subcircuits with the labels U1, U2 */
    private static Circuit around(File folder, String clock, String... files) throws Exception {
        ElementLibrary library = new ElementLibrary();
        library.setRootFilePath(folder);
        ShapeFactory shapes = new ShapeFactory(library);
        Circuit c = new Circuit();
        c.add(new VisualElement("Clock").setShapeFactory(shapes).setAttribute(Keys.LABEL, clock).setPos(new Vector(0, 0)));
        for (int i = 0; i < files.length; i++) {
            VisualElement v = new VisualElement(files[i]).setShapeFactory(shapes).setAttribute(Keys.LABEL, "U" + (i + 1)).setPos(new Vector(200, 200 * i));
            c.add(v);
            c.add(new Wire(new Vector(0, 0), v.getPins().get(0).getPos()));
        }
        return c;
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
