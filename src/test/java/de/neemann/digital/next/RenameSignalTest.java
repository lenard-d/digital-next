/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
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
import java.util.Arrays;
import java.util.List;

/**
 * Renames signals through the JSON protocol.
 */
public class RenameSignalTest extends TestCase {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final Sidecar sidecar = createSidecar(new Protocol(new PrintStream(out, true)));
    private File dir;

    @Override
    protected void setUp() throws Exception {
        dir = Files.createTempDirectory("dn-rename").toFile();
    }

    @Override
    protected void tearDown() {
        for (File f : dir.listFiles())
            assertTrue(f.delete());
        assertTrue(dir.delete());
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

    private JSONObject send(String method, JSONObject params) {
        out.reset();
        sidecar.handle(new JSONObject().put("id", 1).put("method", method).put("params", params).toString());
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optLong("id", -1) == 1)
                return o;
        }
        throw new AssertionError("no response for " + method);
    }

    private JSONObject call(String method, JSONObject params) {
        JSONObject o = send(method, params);
        assertFalse(method + ": " + o.opt("error"), o.has("error"));
        return o.optJSONObject("result");
    }

    private static JSONObject p(Object... kv) {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2)
            o.put((String) kv[i], kv[i + 1]);
        return o;
    }

    private static String part(String name, int x, int y, String key, String value) {
        return "<visualElement><elementName>" + name + "</elementName><elementAttributes><entry><string>" + key + "</string>" + value
                + "</entry></elementAttributes><pos x=\"" + x + "\" y=\"" + y + "\"/></visualElement>";
    }

    private static String label(String name, int x, int y, String label) {
        return part(name, x, y, name.equals("Tunnel") ? "NetName" : "Label", "<string>" + label + "</string>");
    }

    private static String test(String data) {
        return part("Testcase", 0, 400, "Testdata", "<testData><dataString>" + data.replace("&", "&amp;").replace("<", "&lt;") + "</dataString></testData>");
    }

    private static String wire(int x1, int y1, int x2, int y2) {
        return "<wire><p1 x=\"" + x1 + "\" y=\"" + y1 + "\"/><p2 x=\"" + x2 + "\" y=\"" + y2 + "\"/></wire>";
    }

    private int open(String name, String parts, String wires, String more) throws Exception {
        File f = new File(dir, name);
        Files.writeString(f.toPath(), "<?xml version=\"1.0\" encoding=\"utf-8\"?><circuit><version>2</version><attributes/><visualElements>"
                + parts + "</visualElements><wires>" + wires + "</wires>" + more + "</circuit>");
        return call("doc.open", p("path", f.getPath())).getInt("docId");
    }

    /** All names, read back from a saved file. */
    private List<String> names(int doc) throws Exception {
        File f = new File(dir, "saved.dig");
        sidecar.doc(p("docId", doc)).getCircuit().save(f);
        Circuit c = Circuit.loadCircuit(f, new ShapeFactory(new ElementLibrary()));
        assertTrue(f.delete());
        ArrayList<String> names = new ArrayList<>();
        for (VisualElement ve : c.getElements())
            if (ve.getElementName().equals("Tunnel"))
                names.add("T:" + ve.getElementAttributes().get(Keys.NETNAME));
            else if (ve.getElementName().equals("Testcase"))
                names.add(ve.getElementAttributes().get(Keys.TESTDATA).getDataString());
            else
                names.add(ve.getElementAttributes().getLabel());
        names.add(c.getMeasurementOrdering().toString());
        return names;
    }

    /** An input A with a tunnel A, a second tunnel A at an output, and an independent tunnel B. */
    private int openCircuit(String testData) throws Exception {
        return open("a.dig", label("In", 0, 0, "A") + label("Tunnel", 100, 0, "A") + label("Tunnel", 0, 100, "A") + label("Out", 100, 100, "Y")
                        + label("Tunnel", 0, 200, "B") + label("In", 0, 300, "D") + label("Tunnel", 100, 200, "B") + test(testData),
                wire(0, 0, 100, 0) + wire(0, 100, 100, 100) + wire(0, 200, 100, 200),
                "<measurementOrdering><string>Y</string><string>A</string></measurementOrdering>");
    }

    /** The pin, all tunnels, the test and the order change in one step, from the pin and from a tunnel. */
    public void testRenamesEverywhere() throws Exception {
        for (int start : new int[]{0, 2}) {
            int doc = openCircuit("A Y\n0 0\n1 1");
            List<String> before = names(doc);
            JSONObject plan = call("rename.plan", p("docId", doc, "element", start, "name", "Load"));
            assertEquals("A", plan.getString("old"));
            assertEquals(2, plan.getInt("tunnels"));
            assertEquals(1, plan.getInt("parts"));
            assertEquals(1, plan.getInt("tests"));
            assertTrue(plan.getBoolean("order"));
            assertFalse(plan.has("error"));

            call("rename.apply", p("docId", doc, "element", start, "name", " Load ", "label", "Rename"));
            assertEquals(Arrays.asList("Load", "T:Load", "T:Load", "Y", "T:B", "D", "T:B", "Load Y\n0 0\n1 1", "[Y, Load]"), names(doc));
            call("doc.undo", p("docId", doc));
            assertEquals(before, names(doc));
            assertFalse(call("doc.snapshot", p("docId", doc)).getBoolean("canUndo"));
            call("doc.redo", p("docId", doc));
            assertTrue(names(doc).contains("Load"));
        }
    }

    /** A name of another net joins the nets only if the user wants it. A name of another pin is refused. */
    public void testNameExists() throws Exception {
        int doc = openCircuit("A Y\n0 0");
        List<String> before = names(doc);
        assertTrue(call("rename.plan", p("docId", doc, "element", 0, "name", "B")).getBoolean("joins"));
        assertTrue(send("rename.apply", p("docId", doc, "element", 0, "name", "B")).has("error"));
        assertEquals("used", call("rename.plan", p("docId", doc, "element", 0, "name", "D")).getString("error"));
        assertTrue(send("rename.apply", p("docId", doc, "element", 0, "name", "D", "join", true)).has("error"));
        assertEquals("empty", call("rename.plan", p("docId", doc, "element", 0, "name", " ")).getString("error"));
        assertEquals("test", call("rename.plan", p("docId", doc, "element", 0, "name", "Load 1")).getString("error"));
        assertFalse("the same name is no step", call("rename.apply", p("docId", doc, "element", 0, "name", "A")).getBoolean("canUndo"));
        assertEquals(before, names(doc));

        call("rename.apply", p("docId", doc, "element", 0, "name", "B", "join", true));
        assertEquals("T:B", names(doc).get(2));
        // A tunnel without a pin of the same name changes only tunnels, and D has no tunnel.
        assertFalse(call("rename.plan", p("docId", doc, "element", 5, "name", "B")).getBoolean("joins"));
    }

    /** Names in expressions change, but not values, comments, functions and variables of the test. */
    public void testTestCases() {
        assertEquals("# A test for C\n\nIn C_out Y\nlet x = In+1; # C\ninit In=1;\nmemory In(1)=2;\nC (In & x) 0x0C bits(2,In)",
                rename("# A test for C\n\nC C_out Y\nlet x = C+1; # C\ninit C=1;\nmemory C(1)=2;\nC (C & x) 0x0C bits(2,C)", "C", "In")
                        .replace("In_out", "C_out"));
        assertEquals("In_out", rename("C_out Y\n0 1", "C", "In").split(" ")[0]);
        assertEquals("m Y\nloop(n,4)\n(n) 0\nend loop", rename("n Y\nloop(n,4)\n(n) 0\nend loop", "n", "m"));
        assertEquals("m Y\nrepeat(4) (n) 0", rename("n Y\nrepeat(4) (n) 0", "n", "m"));
        assertEquals("q Y\n(ite(q,1,0)) 1", rename("ite Y\n(ite(ite,1,0)) 1", "ite", "q"));
        assertNull("the loop variable would hide it", rename("A Y\nloop(n,4)\n(n) (A)\nend loop", "A", "n"));
        assertNull("no name of an expression", rename("A Y\n0 (A)", "A", "~B"));
        assertEquals("~B Y\n0 1", rename("A Y\n0 1", "A", "~B"));
        assertNull(rename("A Y\n0 1", "A", "Y"));
        assertNull("a pin number", rename("A Y\n0 1", "A", "/1"));
        assertEquals("a number stays a number", "A Y1\n(1&1) (n+1)", rename("A 1\n(1&1) (n+1)", "1", "Y1"));
        assertNull("two signals with one name", rename("A A_out B_out\n0 1 1", "A", "B"));
        assertEquals("not used", "X Y\ndeclare X = Q;\n0 1", new TestNames("X Y\ndeclare X = Q;\n0 1", "X", "Z", false).rename());
        assertFalse(new TestNames("", "A", "B", false).isUsed());
        assertFalse(new TestNames("# A", "A", "B", false).isUsed());
    }

    private static String rename(String text, String oldName, String newName) {
        TestNames names = new TestNames(text, oldName, newName, true);
        assertTrue(names.isUsed());
        return names.isPossible() ? names.rename() : null;
    }

    /** Only an input that can be high impedance has the second name A_out. Another output with this name keeps it. */
    public void testOutName() throws Exception {
        String data = "A A_out\n0 0";
        for (boolean twoWay : new boolean[]{false, true}) {
            String in = twoWay
                    ? label("In", 0, 0, "A").replace("</elementAttributes>", "<entry><string>isHighZ</string><boolean>true</boolean></entry></elementAttributes>")
                    : label("In", 0, 0, "A") + label("Out", 100, 0, "A_out");
            int doc = open("a.dig", in + test(data), wire(0, 0, 100, 0), "");
            call("rename.apply", p("docId", doc, "element", 0, "name", "D"));
            assertTrue(names(doc).toString(), names(doc).contains(twoWay ? "D D_out\n0 0" : "D A_out\n0 0"));
        }
    }

    /** The files that use this circuit are listed, also if they invert the pin. They do not change. */
    public void testFiles() throws Exception {
        String own = "<visualElement><elementName>a.dig</elementName><elementAttributes>%s</elementAttributes><pos x=\"0\" y=\"0\"/></visualElement>";
        open("c.dig", String.format(own, "<entry><string>inverterConfig</string><inverterConfig><string>A</string></inverterConfig></entry>"), "", "");
        open("b.dig", String.format(own, ""), "", "");
        int other = open("other.dig", label("In", 0, 0, "A"), "", "");
        assertFalse("a file without an order", call("rename.plan", p("docId", other, "element", 0, "name", "Load")).getBoolean("order"));
        String before = Files.readString(new File(dir, "c.dig").toPath());
        int doc = openCircuit("A Y\n0 0");
        JSONArray files = call("rename.files", p("docId", doc, "element", 1)).getJSONArray("files");
        assertEquals(2, files.length());
        assertEquals(new File(dir, "b.dig").getPath(), files.getJSONObject(0).getString("path"));
        assertFalse(files.getJSONObject(0).getBoolean("inverted"));
        assertTrue(files.getJSONObject(1).getBoolean("inverted"));
        open("d.dig", own.replace("a.dig", "Tom &amp; Ann&apos;s &quot;a&quot;.dig")
                .replace("%s", "<entry><string>inverterConfig</string><inverterConfig><string>A</string></inverterConfig></entry>"), "", "");
        int quoted = open("Tom & Ann's \"a\".dig", label("In", 0, 0, "A"), "", "");
        JSONArray users = call("rename.files", p("docId", quoted, "element", 0)).getJSONArray("files");
        assertEquals(1, users.length());
        assertTrue(users.getJSONObject(0).getBoolean("inverted"));
        assertEquals("only tunnels", 0, call("rename.files", p("docId", doc, "element", 4)).getJSONArray("files").length());
        call("rename.apply", p("docId", doc, "element", 1, "name", "Load"));
        assertEquals(before, Files.readString(new File(dir, "c.dig").toPath()));
    }

    /** The own symbol of the circuit finds its pins by name. */
    public void testCustomSymbol() throws Exception {
        int doc = call("doc.open", p("path", new File("src/main/dig/cmos/inverter.dig").getPath())).getInt("docId");
        Circuit c = sidecar.doc(p("docId", doc)).getCircuit();
        int in = 0;
        while (!c.getElements().get(in).getElementName().equals("In"))
            in++;
        c.getAttributes().get(Keys.CUSTOM_SHAPE).checkCompatibility(c);
        assertTrue(call("rename.plan", p("docId", doc, "element", in, "name", "Load")).getBoolean("symbol"));
        call("rename.apply", p("docId", doc, "element", in, "name", "Load"));
        c = sidecar.doc(p("docId", doc)).getCircuit();
        assertEquals("Load", c.getInputNames()[0].getName());
        c.getAttributes().get(Keys.CUSTOM_SHAPE).checkCompatibility(c);
        call("doc.undo", p("docId", doc));
        c = sidecar.doc(p("docId", doc)).getCircuit();
        c.getAttributes().get(Keys.CUSTOM_SHAPE).checkCompatibility(c);

        // A gate with the same name is not in the symbol. The symbol still has to fit.
        int gate = c.getElements().size();
        VisualElement and = sidecar.doc(p("docId", doc)).createElement("And", null);
        and.getElementAttributes().set(Keys.LABEL, "A");
        and.setPos(new Vector(2000, 2000));
        sidecar.doc(p("docId", doc)).modify(circuit -> circuit.getElements().add(new VisualElement(and)));
        call("rename.apply", p("docId", doc, "element", in, "name", "Load"));
        c = sidecar.doc(p("docId", doc)).getCircuit();
        assertEquals("A", c.getElements().get(gate).getElementAttributes().getLabel());
        c.getAttributes().get(Keys.CUSTOM_SHAPE).checkCompatibility(c);
        // From the gate the pin and its place in the symbol stay.
        call("rename.apply", p("docId", doc, "element", gate, "name", "G"));
        c = sidecar.doc(p("docId", doc)).getCircuit();
        c.getAttributes().get(Keys.CUSTOM_SHAPE).checkCompatibility(c);
    }
}
