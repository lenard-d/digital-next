/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.integration.Resources;
import junit.framework.TestCase;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Searches the longest path through the JSON protocol.
 */
public class LongestPathTest extends TestCase {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final Sidecar sidecar = createSidecar(new Protocol(new PrintStream(out, true)));
    private JSONObject snapshot;

    /** Pull request #28 adds the first id as a second parameter. This test compiles with and without it. */
    private static Sidecar createSidecar(Protocol protocol) {
        try {
            Constructor<?> c = Sidecar.class.getConstructors()[0];
            return (Sidecar) (c.getParameterCount() == 1 ? c.newInstance(protocol) : c.newInstance(protocol, 1));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private JSONObject call(String method, JSONObject params) {
        out.reset();
        sidecar.handle(new JSONObject().put("id", 1).put("method", method).put("params", params).toString());
        for (String line : new String(out.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optLong("id", -1) == 1) {
                assertFalse(method + ": " + o.opt("error"), o.has("error"));
                return o.getJSONObject("result");
            }
        }
        throw new AssertionError("no response for " + method);
    }

    private JSONObject path(File file) {
        snapshot = call("doc.open", new JSONObject().put("path", file.getPath()));
        return call("analyse.longestPath", new JSONObject().put("docId", snapshot.getInt("docId")));
    }

    private JSONObject example(String name) {
        // Without "..", because the library compares paths and would find its own folder "lib" twice.
        return path(new File(Resources.getRoot().getParentFile().getParentFile(), "main/dig/" + name));
    }

    /** Builds a circuit from "part x y [label]" (a splitter has its inputs and outputs in place of the label) and "x1 y1 x2 y2" and searches its path. */
    private JSONObject circuit(String parts, String wires) throws Exception {
        StringBuilder xml = new StringBuilder("<circuit><version>2</version><attributes/><visualElements>");
        for (String part : parts.split(";")) {
            String[] p = part.trim().split(" ");
            String key = p[0].equals("Tunnel") ? "NetName" : "Label";
            if (p[0].equals("Splitter")) {
                xml.append("<visualElement><elementName>Splitter</elementName><elementAttributes>")
                        .append("<entry><string>Input Splitting</string><string>").append(p[3])
                        .append("</string></entry><entry><string>Output Splitting</string><string>").append(p[4])
                        .append("</string></entry></elementAttributes><pos x=\"").append(p[1]).append("\" y=\"").append(p[2])
                        .append("\"/></visualElement>");
                continue;
            }
            xml.append("<visualElement><elementName>").append(p[0]).append("</elementName><elementAttributes>");
            if (p.length > 3)
                xml.append("<entry><string>").append(key).append("</string><string>").append(p[3]).append("</string></entry>");
            xml.append("</elementAttributes><pos x=\"").append(p[1]).append("\" y=\"").append(p[2]).append("\"/></visualElement>");
        }
        xml.append("</visualElements><wires>");
        for (String wire : wires.split(";")) {
            String[] w = wire.trim().split(" ");
            xml.append("<wire><p1 x=\"").append(w[0]).append("\" y=\"").append(w[1]).append("\"/><p2 x=\"")
                    .append(w[2]).append("\" y=\"").append(w[3]).append("\"/></wire>");
        }
        File f = File.createTempFile("dn-path", ".dig");
        try {
            Files.write(f.toPath(), xml.append("</wires></circuit>").toString().getBytes(StandardCharsets.UTF_8));
            return path(f);
        } finally {
            assertTrue(f.delete());
        }
    }

    private static List<String> names(JSONObject path) {
        List<String> names = new ArrayList<>();
        for (Object s : path.getJSONArray("steps"))
            names.add(((JSONObject) s).getString("name"));
        return names;
    }

    private static List<String> wires(JSONObject path, JSONObject snapshot) {
        List<String> wires = new ArrayList<>();
        for (Object i : path.getJSONArray("wires")) {
            JSONObject w = snapshot.getJSONArray("wires").getJSONObject((Integer) i);
            wires.add(w.getInt("x1") + " " + w.getInt("y1") + " " + w.getInt("x2") + " " + w.getInt("y2"));
        }
        Collections.sort(wires);
        return wires;
    }

    /** A goes through a tunnel and two inverters to Y. The branches to Z are not on the way. */
    public void testMarksOnlyTheWay() throws Exception {
        JSONObject path = circuit("In 0 0 A; Tunnel 40 0 n; Tunnel 100 0 n; Not 120 0; Not 200 0; Out 280 0 Y; Out 80 100 Z",
                "0 0 20 0; 20 0 40 0; 20 0 20 100; 20 100 80 100; 100 0 120 0; 160 0 200 0; 240 0 280 0");
        assertEquals(2, path.getInt("gates"));
        assertEquals("A", path.getString("start"));
        assertEquals("Y", path.getString("end"));
        assertEquals(2, names(path).size());
        assertEquals("[0 0 20 0, 100 0 120 0, 160 0 200 0, 20 0 40 0, 240 0 280 0]", wires(path, snapshot).toString());
        assertEquals("[0,3,4,5]", path.getJSONArray("elements").toString());
    }

    /** A constant never changes, so no signal starts there. */
    public void testConstantIsNoStart() throws Exception {
        JSONObject path = circuit("Const 0 0; Not 40 0; Out 120 0 Y", "0 0 40 0; 80 0 120 0");
        assertEquals(0, path.getInt("gates"));
        assertEquals(0, path.getJSONArray("steps").length());
    }

    public void testFeedbackLoop() {
        JSONObject path = example("sequential/RS.dig");
        assertTrue(path.getBoolean("loop"));
        assertFalse(path.has("gates"));
        assertEquals(2, path.getJSONArray("elements").length());
        assertTrue(path.getJSONArray("wires").length() > 0);
    }

    /** Each gate gives one bit of a bus and reads another one. No signal comes back to its start. */
    public void testCarryThroughABus() throws Exception {
        JSONObject path = circuit("In 0 0 A; Not 0 0; Splitter 40 0 1,1,1 3; Splitter 80 0 3 1,1,1; "
                + "Not 100 0; Tunnel 140 0 x; Tunnel 40 20 x; Not 100 20; Tunnel 140 20 y; Tunnel 40 40 y; Out 100 40 Y", "60 0 80 0");
        assertFalse(path.toString(), path.has("loop"));
        assertEquals(3, path.getInt("gates"));
        assertEquals("A", path.getString("start"));
        assertEquals("Y", path.getString("end"));
        assertEquals("the bus is on the way", 1, path.getJSONArray("wires").length());
    }

    /** The same bus, but a gate reads its own bit. */
    public void testLoopThroughABus() throws Exception {
        JSONObject path = circuit("In 40 20 A; Splitter 40 0 1,1 2; Splitter 80 0 2 1,1; Not 100 0; Tunnel 140 0 x; Tunnel 40 0 x; Out 100 20 Y", "60 0 80 0");
        assertTrue(path.toString(), path.getBoolean("loop"));
    }

    /** Puts parts below each other. Pins with the same net name are connected; "-" stays open. The bits are for each part. */
    private JSONObject nets(int bits, String... parts) throws Exception {
        DocumentSession doc = new DocumentSession(1, null);
        int y = 0;
        for (String part : parts) {
            String[] p = part.split(" ");
            VisualElement ve = doc.createElement(p[0], null).setPos(new Vector(0, y += 400));
            if (!p[0].startsWith("Counter"))
                ve.getElementAttributes().set(Keys.BITS, p[1].startsWith("ctl") ? 1 : bits);
            ve.getElementAttributes().set(Keys.ADDR_BITS, bits);
            ve.getElementAttributes().set(Keys.LABEL, p[0] + y);
            doc.getCircuit().add(ve);
            assertEquals(part, p.length - 1, ve.getPins().size());
            for (int i = 1; i < p.length; i++)
                if (!p[i].equals("-")) {
                    VisualElement tunnel = doc.createElement("Tunnel", null).setPos(ve.getPins().get(i - 1).getPos());
                    tunnel.getElementAttributes().set(Keys.NETNAME, p[i]);
                    doc.getCircuit().add(tunnel);
                }
        }
        File f = File.createTempFile("dn-path", ".dig");
        try {
            doc.save(f);
            return path(f);
        } finally {
            assertTrue(f.delete());
        }
    }

    /** Reading a RAM does not wait for the clock, writing does: address, RAM, inverter, back to the data input. */
    public void testReadingAMemoryIsPartOfTheWay() throws Exception {
        JSONObject path = nets(4, "In addr", "Clock ctlC", "In ctlOne", "Not addr a", "RAMDualPort a d ctlOne ctlC ctlOne q", "Not q d", "Out d");
        assertFalse(path.toString(), path.has("loop"));
        assertEquals(3, path.getInt("gates"));
        // A block RAM reads with the clock, so the way stops there.
        assertEquals(1, nets(4, "In addr", "Clock ctlC", "In ctlOne", "Not addr a", "BlockRAMDualPort a d ctlOne ctlC q", "Not q d", "Out d").getInt("gates"));
    }

    /** The overflow of a counter follows its enable input at once. */
    public void testOverflowOfACounterIsPartOfTheWay() throws Exception {
        assertEquals(3, nets(4, "In ctlEn", "Clock ctlC", "In ctlClr", "Counter ctlEn ctlC ctlClr - ctl1", "Counter ctl1 ctlC ctlClr - ctl2",
                "Counter ctl2 ctlC ctlClr - ctl3", "Out ctl3").getInt("gates"));
    }

    /** The simulation needs the same number of steps. */
    public void testMemoryExample() {
        assertEquals(6, example("lib/RAMs/RAM32Bit.dig").getInt("gates"));
    }

    /** The old number needs flip-flops only. Here registers, memories and a program counter are the ends. */
    public void testProcessor() {
        JSONObject path = example("processor/Processor.dig");
        assertEquals("PC", path.getString("start"));
        assertEquals(11, path.getInt("gates"));
        int gates = 0;
        for (Object o : path.getJSONArray("steps")) {
            JSONObject step = (JSONObject) o;
            assertEquals(gates + 1, step.getInt("from"));
            gates = step.getInt("to");
        }
        assertEquals(11, gates);
    }

    /** Transistors conduct in both directions. That is no feedback loop. */
    public void testTransistors() {
        assertEquals(1, example("cmos/nand.dig").getInt("gates"));
        assertTrue(example("cmos/sram.dig").getBoolean("loop"));
    }

    /** The count is the same as in the original Digital where that can calculate it. */
    public void testSameNumberAsDigital() {
        for (String name : new String[]{"combinatorial/FullAdder.dig", "combinatorial/FullAdderRC.dig", "combinatorial/Multiply8Bit.dig",
                "combinatorial/Comp7485.dig", "sequential/Counter-D.dig"}) {
            JSONObject path = example(name);
            JSONObject doc = new JSONObject().put("docId", snapshot.getInt("docId"));
            assertEquals(name, call("analyse.pathLen", doc).getInt("value"), path.getInt("gates"));
        }
    }

    /** The search uses a copy, so the document has no simulation values and no undo step. */
    public void testDocumentStaysUnchanged() {
        example("combinatorial/FullAdder.dig");
        JSONObject after = call("doc.snapshot", new JSONObject().put("docId", snapshot.getInt("docId")));
        assertFalse(after.getBoolean("canUndo"));
        assertFalse(after.getBoolean("modified"));
        assertEquals(keys(snapshot.getJSONArray("wires")), keys(after.getJSONArray("wires")));
    }

    private static List<String> keys(JSONArray items) {
        List<String> keys = new ArrayList<>();
        for (Object o : items)
            keys.add(((JSONObject) o).getString("k"));
        return keys;
    }
}
