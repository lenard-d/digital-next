/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import de.neemann.digital.draw.shapes.ShapeFactory;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Swaps parts through the JSON protocol and compares all connections with the net list of Digital.
 */
public class SwapPartTest extends TestCase {
    private static final File EXAMPLES = new File("src/main/dig");
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final Sidecar sidecar = createSidecar(new Protocol(new PrintStream(out, true)));
    private File saved;

    @Override
    protected void setUp() throws Exception {
        saved = File.createTempFile("dn-swap", ".dig");
    }

    @Override
    protected void tearDown() {
        assertTrue(saved.delete());
    }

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
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optLong("id", -1) != 1)
                continue;
            if (o.has("error"))
                fail(method + ": " + o.getJSONObject("error"));
            return o.optJSONObject("result");
        }
        throw new AssertionError("no response for " + method);
    }

    private static JSONObject p(Object... kv) {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2)
            o.put((String) kv[i], kv[i + 1]);
        return o;
    }

    private int open(String xml) throws Exception {
        Files.writeString(saved.toPath(), "<?xml version=\"1.0\" encoding=\"utf-8\"?><circuit><version>2</version><attributes/>" + xml + "</circuit>");
        return call("doc.open", p("path", saved.getPath())).getInt("docId");
    }

    private static String part(String name, int x, int y, String... attrs) {
        StringBuilder sb = new StringBuilder("<visualElement><elementName>" + name + "</elementName><elementAttributes>");
        for (int i = 0; i < attrs.length; i += 2)
            sb.append("<entry><string>").append(attrs[i]).append("</string>").append(attrs[i + 1]).append("</entry>");
        return sb + "</elementAttributes><pos x=\"" + x + "\" y=\"" + y + "\"/></visualElement>";
    }

    private static String wires(int... xy) {
        StringBuilder sb = new StringBuilder("<wires>");
        for (int i = 0; i < xy.length; i += 4)
            sb.append(String.format("<wire><p1 x=\"%d\" y=\"%d\"/><p2 x=\"%d\" y=\"%d\"/></wire>", xy[i], xy[i + 1], xy[i + 2], xy[i + 3]));
        return sb + "</wires>";
    }

    private JSONObject option(int doc, JSONArray elements, String name, int bits) {
        for (Object o : call("swap.options", p("docId", doc, "elements", elements)).getJSONArray("options"))
            if (((JSONObject) o).getString("name").equals(name) && ((JSONObject) o).getInt("selectorBits") == bits)
                return (JSONObject) o;
        return null;
    }

    private Circuit circuit(int doc) {
        try {
            File f = File.createTempFile("dn-swap", ".dig");
            sidecar.doc(p("docId", doc)).getCircuit().save(f);
            Circuit c = Circuit.loadCircuit(f, new ShapeFactory(new ElementLibrary()));
            assertTrue(f.delete());
            return c;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** All pins that are connected, one text per net. The net list of Digital is the reference. */
    private static Set<String> nets(Circuit circuit) throws Exception {
        HashMap<Vector, TreeSet<String>> pinsAt = new HashMap<>();
        for (int i = 0; i < circuit.getElements().size(); i++)
            for (Pin pin : circuit.getElements().get(i).getPins())
                pinsAt.computeIfAbsent(pin.getPos(), k -> new TreeSet<>())
                        .add(i + "." + pin.getName() + (pin.getDirection() == PinDescription.Direction.input ? "<" : ""));
        TreeSet<String> nets = new TreeSet<>();
        for (Net n : new NetList(circuit)) {
            TreeSet<String> pins = new TreeSet<>();
            for (Map.Entry<Vector, TreeSet<String>> e : pinsAt.entrySet())
                if (n.contains(e.getKey()))
                    pins.addAll(e.getValue());
            if (pins.size() > 1)
                nets.add(pins.toString());
        }
        return nets;
    }

    private static Set<String> without(Set<String> nets, Set<String> pins) {
        TreeSet<String> result = new TreeSet<>();
        for (String net : nets) {
            List<String> rest = new ArrayList<>(List.of(net.substring(1, net.length() - 1).split(", ")));
            rest.removeAll(pins);
            if (rest.size() > 1)
                result.add(rest.toString());
        }
        return result;
    }

    /** The output of the new gate is one step further. Its settings stay, and one undo brings everything back. */
    public void testGateKeepsWiresAndSettings() throws Exception {
        int doc = open("<visualElements>"
                + part("In", 0, 0, "Bits", "<int>4</int>") + part("In", 0, 20, "Bits", "<int>4</int>") + part("In", 0, 60, "Bits", "<int>4</int>")
                + part("And", 100, 0, "Inputs", "<int>3</int>", "Bits", "<int>4</int>", "inverterConfig", "<inverterConfig><string>In_2</string></inverterConfig>")
                + part("Out", 240, 20, "Bits", "<int>4</int>") + "</visualElements>"
                + wires(0, 0, 100, 0, 0, 20, 80, 20, 0, 60, 60, 60, 60, 60, 60, 40, 60, 40, 100, 40, 160, 20, 240, 20));
        Set<String> before = nets(circuit(doc));
        assertEquals(4, before.size());
        JSONArray and = new JSONArray("[3]");
        JSONObject option = option(doc, and, "NAnd", 0);
        assertTrue(option.getBoolean("fits"));
        assertEquals(0, option.getJSONArray("loose").length() + option.getJSONArray("open").length() + option.getJSONArray("lost").length());

        JSONObject s = call("swap.apply", p("docId", doc, "elements", and, "name", "NAnd", "label", "Swap"));
        assertEquals("NAnd", s.getJSONArray("elements").getJSONObject(3).getString("name"));
        Circuit after = circuit(doc);
        assertEquals(before, nets(after));
        String attributes = after.getElements().get(3).getElementAttributes().toString();
        assertTrue(attributes, attributes.contains("Inputs=3") && attributes.contains("Bits=4") && attributes.contains("[In_2]"));

        call("doc.undo", p("docId", doc));
        assertEquals("And", circuit(doc).getElements().get(3).getElementName());
        assertFalse(call("doc.snapshot", p("docId", doc)).getBoolean("canUndo"));
        assertEquals("NAnd", call("doc.redo", p("docId", doc)).getJSONArray("elements").getJSONObject(3).getString("name"));
        assertEquals(before, nets(circuit(doc)));
    }

    /** Pins without a partner are reported before the swap, and their wires touch no pin of the new part. */
    public void testReportsLooseAndOpenPins() throws Exception {
        int doc = open("<visualElements>" + part("In", 0, 0) + part("Clock", 0, 20) + part("D_FF", 100, 0, "Label", "<string>M</string>")
                + part("Out", 240, 0) + part("Out", 240, 20) + "</visualElements>"
                + wires(0, 0, 100, 0, 0, 20, 100, 20, 160, 0, 240, 0, 160, 20, 240, 20));
        Set<String> before = nets(circuit(doc));
        JSONArray ff = new JSONArray("[2]");
        JSONObject jk = option(doc, ff, "JK_FF", 0);
        assertEquals("[\"D\"]", jk.getJSONArray("loose").toString());
        assertEquals("[\"J\",\"K\"]", jk.getJSONArray("open").toString());
        JSONObject wire = call("doc.snapshot", p("docId", doc)).getJSONArray("wires").getJSONObject(jk.getJSONArray("looseWires").getInt(0));
        assertEquals("0,0,100,0", wire.getInt("x1") + "," + wire.getInt("y1") + "," + wire.getInt("x2") + "," + wire.getInt("y2"));

        // The register has its output where the loose wire of the other output ends.
        assertEquals("[\"~Q\"]", option(doc, ff, "Register", 0).getJSONArray("loose").toString());
        call("swap.apply", p("docId", doc, "elements", ff, "name", "Register"));
        assertEquals(without(before, Set.of("2.~Q")), nets(circuit(doc)));
        assertEquals("M", circuit(doc).getElements().get(2).getElementAttributes().getLabel());
    }

    /** Several equal parts change in one step. Parts of different types, and parts that would lose their width, are not offered. */
    public void testSeveralParts() throws Exception {
        int doc = open("<visualElements>" + part("Or", 0, 0) + part("Or", 100, 20) + part("Not", 300, 40)
                + part("D_FF", 0, 200, "Bits", "<int>8</int>") + "</visualElements>" + wires(60, 20, 100, 20, 160, 40, 300, 40));
        Set<String> before = nets(circuit(doc));
        JSONArray both = new JSONArray("[0,1]");
        assertTrue(option(doc, both, "XNOr", 0).getBoolean("fits"));
        call("swap.apply", p("docId", doc, "elements", both, "name", "XNOr"));
        Circuit after = circuit(doc);
        assertEquals("XNOr", after.getElements().get(0).getElementName());
        assertEquals("XNOr", after.getElements().get(1).getElementName());
        assertEquals(before, nets(after));
        assertEquals(0, call("swap.options", p("docId", doc, "elements", new JSONArray("[0,2]"))).getJSONArray("options").length());
        assertNull(option(doc, new JSONArray("[3]"), "JK_FF", 0));
        assertNotNull(option(doc, new JSONArray("[3]"), "Register", 0));
    }

    /** A larger multiplexer keeps the first inputs. A smaller one shows which inputs lose their wire. */
    public void testMultiplexerSize() throws Exception {
        int doc = open("<visualElements>" + part("In", 0, 0) + part("In", 0, 40) + part("Multiplexer", 100, 0) + part("Out", 240, 20)
                + part("In", 0, 120) + "</visualElements>"
                + wires(0, 0, 100, 0, 0, 40, 100, 40, 140, 20, 240, 20, 0, 120, 120, 120, 120, 120, 120, 40));
        Set<String> before = nets(circuit(doc));
        JSONArray mux = new JSONArray("[2]");
        JSONObject larger = option(doc, mux, "Multiplexer", 2);
        assertEquals("[\"in_2\",\"in_3\"]", larger.getJSONArray("open").toString());
        assertTrue(larger.getBoolean("fits"));
        call("swap.apply", p("docId", doc, "elements", mux, "name", "Multiplexer", "selectorBits", 2));
        assertEquals(before, nets(circuit(doc)));
        call("swap.apply", p("docId", doc, "elements", mux, "name", "Multiplexer", "selectorBits", 1));
        assertEquals(before, nets(circuit(doc)));
    }

    /** Pins that lie under a wire without a connection. They look connected. */
    private static Set<String> coveredPins(Circuit circuit) {
        TreeSet<String> covered = new TreeSet<>();
        for (int i = 0; i < circuit.getElements().size(); i++)
            for (Pin pin : circuit.getElements().get(i).getPins())
                for (Wire w : circuit.getWires()) {
                    Vector p = pin.getPos();
                    boolean inX = w.p1.y == p.y && w.p2.y == p.y && (w.p1.x < p.x) == (p.x < w.p2.x) && w.p1.x != p.x && w.p2.x != p.x;
                    boolean inY = w.p1.x == p.x && w.p2.x == p.x && (w.p1.y < p.y) == (p.y < w.p2.y) && w.p1.y != p.y && w.p2.y != p.y;
                    if (inX || inY)
                        covered.add(i + "." + pin.getName());
                }
        return covered;
    }

    /** The wire of the selector comes from below, where a larger multiplexer has its new inputs. */
    public void testNoWireOverNewPins() throws Exception {
        int doc = open("<visualElements>" + part("In", 0, 0) + part("In", 0, 40) + part("In", 0, 80) + part("Multiplexer", 300, 0)
                + part("Out", 400, 20) + "</visualElements>"
                + wires(0, 0, 300, 0, 0, 40, 300, 40, 0, 80, 320, 80, 320, 80, 320, 40, 340, 20, 400, 20));
        Set<String> before = nets(circuit(doc));
        assertEquals(4, before.size());
        JSONArray mux = new JSONArray("[3]");
        assertTrue(option(doc, mux, "Multiplexer", 2).getBoolean("fits"));
        call("swap.apply", p("docId", doc, "elements", mux, "name", "Multiplexer", "selectorBits", 2));
        assertEquals("[]", coveredPins(circuit(doc)).toString());
        assertEquals(before, nets(circuit(doc)));
    }

    /** A part of a generic circuit has code that is not in the settings of its type. */
    public void testKeepsGenericCode() throws Exception {
        int doc = open("<visualElements>" + part("And", 0, 0, "generic", "<string>this.Inputs=int(3);</string>") + "</visualElements>" + wires());
        call("swap.apply", p("docId", doc, "elements", new JSONArray("[0]"), "name", "NAnd"));
        assertEquals("this.Inputs=int(3);", circuit(doc).getElements().get(0).getElementAttributes().get(Keys.GENERIC));
    }

    /** One wire joins two inputs that go away, and there is no free place between them for a shorter wire. */
    public void testTwoLooseEndsOfOneWire() throws Exception {
        int doc = open("<visualElements>" + part("Multiplexer", 0, 0, "Selector Bits", "<int>3</int>") + part("Out", 200, 80)
                + part("In", 0, 80) + "</visualElements>" + wires(0, 60, 0, 100, 40, 80, 200, 80));
        Set<String> before = nets(circuit(doc));
        assertTrue(before.toString(), before.contains("[0.in_3<, 0.in_5<]"));
        JSONArray mux = new JSONArray("[0]");
        assertTrue(option(doc, mux, "Multiplexer", 1).getBoolean("fits"));
        call("swap.apply", p("docId", doc, "elements", mux, "name", "Multiplexer", "selectorBits", 1));
        assertTrue(nets(circuit(doc)).contains("[0.out, 1.in<]"));
    }

    /** Tests and other circuits use the names of inputs and outputs. */
    public void testReportsLostNames() throws Exception {
        int doc = open("<visualElements>" + part("In", 0, 0, "Label", "<string>A</string>") + part("Out", 100, 0, "Label", "<string>Y</string>")
                + part("In", 0, 100) + "</visualElements>" + wires(0, 0, 100, 0));
        JSONObject constant = option(doc, new JSONArray("[0]"), "Const", 0);
        assertEquals("[\"A\"]", constant.getJSONArray("lostInputs").toString());
        assertEquals("[]", constant.getJSONArray("lostOutputs").toString());
        assertEquals("[]", option(doc, new JSONArray("[0]"), "Clock", 0).getJSONArray("lostInputs").toString());
        assertEquals("[\"Y\"]", option(doc, new JSONArray("[1]"), "LED", 0).getJSONArray("lostOutputs").toString());
        assertEquals("[]", option(doc, new JSONArray("[2]"), "Const", 0).getJSONArray("lostInputs").toString());
    }

    /** Every offered swap in real circuits keeps all other connections. */
    public void testExamplesKeepConnections() throws Exception {
        int[] count = new int[2];
        String filter = System.getProperty("dn.swapExamples", "dig.combinatorial");
        checkFolder(EXAMPLES, filter, count);
        assertTrue("fitting swaps: " + count[0] + " of " + count[1], count[0] > 100 && count[0] > count[1] * 0.95);
    }

    private void checkFolder(File folder, String filter, int[] count) throws Exception {
        File[] files = folder.listFiles();
        assertNotNull(files);
        for (File f : files)
            if (f.isDirectory())
                checkFolder(f, filter, count);
            else if (f.getName().endsWith(".dig") && f.getPath().matches(".*(" + filter + ").*"))
                checkExample(f, count);
    }

    private void checkExample(File file, int[] count) throws Exception {
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        Circuit circuit = sidecar.doc(p("docId", doc)).getCircuit();
        if (circuit.getAttributes().get(Keys.IS_GENERIC))
            return;
        Set<String> seen = new TreeSet<>();
        for (int i = 0; i < circuit.getElements().size(); i++) {
            VisualElement ve = circuit.getElements().get(i);
            // Two parts of each type and rotation are enough.
            String kind = ve.getElementName() + ve.getRotate();
            if (!seen.add(kind) && !seen.add(kind + "second"))
                continue;
            JSONArray element = new JSONArray().put(i);
            Set<String> before = nets(sidecar.doc(p("docId", doc)).getCircuit());
            Set<String> coveredBefore = coveredPins(sidecar.doc(p("docId", doc)).getCircuit());
            for (Object o : call("swap.options", p("docId", doc, "elements", element)).getJSONArray("options")) {
                JSONObject option = (JSONObject) o;
                count[1]++;
                if (!option.getBoolean("fits"))
                    continue;
                count[0]++;
                call("swap.apply", p("docId", doc, "elements", element, "name", option.getString("name"), "selectorBits", option.getInt("selectorBits")));
                TreeSet<String> gone = new TreeSet<>();
                for (Object pin : option.getJSONArray("loose")) {
                    gone.add(i + "." + pin);
                    gone.add(i + "." + pin + "<");
                }
                Set<String> expected = without(before, gone);
                Set<String> after = nets(sidecar.doc(p("docId", doc)).getCircuit());
                Set<String> covered = coveredPins(sidecar.doc(p("docId", doc)).getCircuit());
                covered.removeAll(coveredBefore);
                assertEquals(file + " " + i + " " + kind + " to " + option.getString("name"), "[]", covered.toString());
                if (ve.getPins().size() == 1)
                    assertEquals(file + " " + kind, rename(expected, i), rename(after, i));
                else
                    assertEquals(file + " " + i + " " + kind + " to " + option.getString("name"), expected, after);
                call("doc.undo", p("docId", doc));
                assertEquals(file.toString(), before, nets(sidecar.doc(p("docId", doc)).getCircuit()));
            }
        }
        call("doc.close", p("docId", doc));
    }

    /** The only pin of a clock and an input have different names. */
    private static Set<String> rename(Set<String> nets, int element) {
        TreeSet<String> result = new TreeSet<>();
        for (String n : nets)
            result.add(new TreeSet<>(List.of(n.substring(1, n.length() - 1).replaceAll("\\b" + element + "\\.\\w+", element + ".pin").split(", "))).toString());
        return result;
    }
}
