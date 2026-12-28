/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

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
        return path(new File(Resources.getRoot(), "../../main/dig/" + name));
    }

    /** Builds a circuit from "part x y [label]" and "x1 y1 x2 y2" and searches its path. */
    private JSONObject circuit(String parts, String wires) throws Exception {
        StringBuilder xml = new StringBuilder("<circuit><version>2</version><attributes/><visualElements>");
        for (String part : parts.split(";")) {
            String[] p = part.trim().split(" ");
            String key = p[0].equals("Tunnel") ? "NetName" : "Label";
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
