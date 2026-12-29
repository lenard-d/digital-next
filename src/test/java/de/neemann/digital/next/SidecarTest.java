/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.integration.Resources;
import junit.framework.TestCase;
import org.json.JSONArray;
import org.json.JSONObject;

import java.awt.geom.Rectangle2D;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * Drives the sidecar through its JSON protocol, like the user interface does.
 */
public class SidecarTest extends TestCase {
    private ByteArrayOutputStream out;
    private Sidecar sidecar;
    private long id;

    @Override
    protected void setUp() {
        out = new ByteArrayOutputStream();
        sidecar = new Sidecar(new Protocol(new PrintStream(out, true)), 1);
    }

    private JSONObject call(String method, JSONObject params) {
        out.reset();
        long reqId = ++id;
        sidecar.handle(new JSONObject().put("id", reqId).put("method", method).put("params", params).toString());
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optLong("id", -1) == reqId) {
                if (o.has("error"))
                    fail(method + ": " + o.getJSONObject("error").getString("message") + "\n" + o.getJSONObject("error").getString("detail"));
                Object r = o.get("result");
                return r instanceof JSONObject ? (JSONObject) r : new JSONObject().put("value", r);
            }
        }
        fail("no response for " + method);
        return null;
    }

    private static JSONObject p(Object... kv) {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2)
            o.put((String) kv[i], kv[i + 1]);
        return o;
    }

    public void testComparisonWithOpenedVersionChangesNothing() throws Exception {
        File file = new File(Files.createTempDirectory("compare").toFile(), "example.dig");
        int doc = call("doc.new", p()).getInt("docId");
        JSONObject target = p("docId", doc);
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0, "attrs", p("Label", "A")));
        call("doc.save", p("docId", doc, "path", file.getPath()));
        byte[] original = Files.readAllBytes(file.toPath());
        doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        target = p("docId", doc);
        call("doc.insertElement", p("docId", doc, "name", "Out", "x", 100, "y", 0));
        JSONObject other = call("doc.compare", p("docId", doc, "path", file.getPath()));
        assertTrue(Arrays.equals(original, Files.readAllBytes(file.toPath())));
        // Auto save writes each change at once. The comparison still starts from the opened version.
        call("doc.save", p("docId", doc, "path", file.getPath()));
        byte[] saved = Files.readAllBytes(file.toPath());
        JSONObject opened = call("doc.compare", target);
        assertTrue(other.similar(opened));
        assertEquals(1, opened.getJSONObject("before").getJSONArray("elements").length());
        assertEquals(2, opened.getJSONObject("after").getJSONArray("elements").length());
        assertTrue(opened.getJSONObject("names").has("Label"));
        assertTrue(Arrays.equals(saved, Files.readAllBytes(file.toPath())));
        assertEquals(1, call("doc.undo", target).getJSONArray("elements").length());
    }

    public void testComparisonWithMissingPart() throws Exception {
        File file = new File(Files.createTempDirectory("compare").toFile(), "other.dig");
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0));
        Files.writeString(file.toPath(), "<circuit><version>2</version><attributes/><visualElements>"
                + "<visualElement><elementName>Missing.dig</elementName><elementAttributes><entry><string>Label</string>"
                + "<string>M</string></entry></elementAttributes><pos x=\"100\" y=\"0\"/></visualElement>"
                + "</visualElements><wires/></circuit>");
        JSONObject result = call("doc.compare", p("docId", doc, "path", file.getPath()));
        assertTrue(result.getBoolean("incomplete"));
        JSONObject part = result.getJSONObject("before").getJSONArray("elements").getJSONObject(0);
        assertEquals("M", part.getJSONObject("values").getString("Label"));
        assertEquals(1, result.getJSONObject("after").getJSONArray("elements").length());
    }

    public void testReplacementAfterUndoNeedsSave() throws Exception {
        File file = new File(Files.createTempDirectory("dn-undo").toFile(), "a.dig");
        int doc = call("doc.new", p()).getInt("docId");
        JSONObject target = p("docId", doc);
        JSONObject save = p("docId", doc, "path", file.getPath());
        call("doc.insertElement", p("docId", doc, "name", "And", "x", 100, "y", 100));
        call("doc.save", save);
        assertTrue(call("doc.undo", target).getBoolean("modified"));
        assertFalse(call("doc.redo", target).getBoolean("modified"));
        call("doc.undo", target);
        assertTrue(call("doc.insertElement", p("docId", doc, "name", "Or", "x", 100, "y", 100))
                .getBoolean("modified"));
        assertFalse(call("doc.save", save.put("ifUnchanged", true)).getBoolean("modified"));
        call("doc.insertElement", p("docId", doc, "name", "And", "x", 200, "y", 100));
        call("doc.undo", target);
        call("doc.insertElement", p("docId", doc, "name", "Not", "x", 200, "y", 100));
        assertFalse(call("doc.undo", target).getBoolean("modified"));
        call("doc.close", target);
        JSONObject reopened = call("doc.open", p("path", file.getPath()));
        assertEquals("Or", reopened.getJSONArray("elements").getJSONObject(0).getString("name"));
    }

    /**
     * A new circuit can use the circuits of the given folder before it has a file, and after the
     * first save its own file is a part of that folder too.
     */
    public void testNewCircuitUsesFolder() throws Exception {
        File dir = Files.createTempDirectory("dn-folder").toFile();
        int half = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", half, "name", "In", "x", 0, "y", 0, "attrs", new JSONObject().put("Label", "A")));
        call("doc.save", p("docId", half, "path", new File(dir, "half.dig").getPath()));

        int full = call("doc.new", p("folder", dir.getPath() + File.separator)).getInt("docId");
        assertTrue(call("lib.tree", p("docId", full)).toString().contains("half.dig"));
        call("doc.insertElement", p("docId", full, "name", "half.dig", "x", 0, "y", 0));
        call("doc.save", p("docId", full, "path", new File(dir, "full.dig").getPath()));
        assertTrue(call("lib.tree", p("docId", full)).toString().contains("full.dig"));

        int plain = call("doc.new", p()).getInt("docId");
        assertFalse(call("lib.tree", p("docId", plain)).toString().contains("half.dig"));
    }

    /**
     * Auto save sends "ifUnchanged": a file changed or deleted by another program is not
     * overwritten. A manual save still overwrites it. No temporary file stays behind.
     */
    public void testAutoSaveKeepsExternalChanges() throws Exception {
        File dir = Files.createTempDirectory("dn-autosave").toFile();
        File file = new File(dir, "a.dig");
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "And", "x", 100, "y", 100));
        call("doc.save", p("docId", doc, "path", file.getPath()));

        call("doc.insertElement", p("docId", doc, "name", "Or", "x", 200, "y", 100));
        JSONObject s = call("doc.save", p("docId", doc, "path", file.getPath(), "ifUnchanged", true));
        assertFalse(s.getBoolean("modified"));

        Files.writeString(file.toPath(), "changed by another program");
        assertTrue(file.setLastModified(file.lastModified() + 5000));
        call("doc.insertElement", p("docId", doc, "name", "Not", "x", 300, "y", 100));
        s = call("doc.save", p("docId", doc, "path", file.getPath(), "ifUnchanged", true));
        assertTrue(s.optBoolean("conflict"));
        assertEquals("changed by another program", Files.readString(file.toPath()));

        assertTrue(file.delete());
        assertTrue(call("doc.save", p("docId", doc, "path", file.getPath(), "ifUnchanged", true)).optBoolean("conflict"));
        assertFalse(file.exists());

        s = call("doc.save", p("docId", doc, "path", file.getPath()));
        assertFalse(s.getBoolean("modified"));
        assertTrue(Files.readString(file.toPath()).contains("<circuit>"));
        assertEquals(1, dir.listFiles().length);
    }

    /** A slow "Save As" can finish before an auto save that still has the old file. */
    public void testAutoSaveAfterSaveAsKeepsOldFile() throws Exception {
        File dir = Files.createTempDirectory("dn-autosave").toFile();
        int doc = gateCircuit("And");
        File dig = new File(dir, "a.dig");
        call("doc.save", p("docId", doc, "path", dig.getPath()));
        JSONObject edited = call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Label", "Changed")));
        crash();
        call("doc.restore", lost(edited, "docId"));
        checkAutoSaveAfterSaveAs("doc", p("docId", doc), dig, new File(dir, "b.dig"));

        int fsm = call("fsm.new", p()).getInt("fsmId");
        File machine = new File(dir, "a.fsm");
        call("fsm.save", p("fsmId", fsm, "path", machine.getPath()));
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 0, "y", 0));
        checkAutoSaveAfterSaveAs("fsm", p("fsmId", fsm), machine, new File(dir, "b.fsm"));
    }

    private void checkAutoSaveAfterSaveAs(String kind, JSONObject id, File old, File copy) throws Exception {
        Files.writeString(old.toPath(), "changed by another program");
        JSONObject manual = new JSONObject(id.toString()).put("path", copy.getPath());
        JSONObject auto = new JSONObject(id.toString()).put("path", old.getPath()).put("ifUnchanged", true);
        call(kind + ".save", manual);
        assertTrue(call(kind + ".save", auto).optBoolean("conflict"));
        assertEquals("changed by another program", Files.readString(old.toPath()));
        // The tab keeps the new file, and auto save works there.
        assertEquals(copy.getPath(), call(kind + ".save", auto.put("path", copy.getPath())).getString("file"));
    }

    /** State machines follow the same rule as circuits. */
    public void testAutoSaveKeepsExternalChangesOfStateMachines() throws Exception {
        File file = new File(Files.createTempDirectory("dn-autosave").toFile(), "a.fsm");
        int fsm = call("fsm.new", p()).getInt("fsmId");
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 0, "y", 0));
        call("fsm.save", p("fsmId", fsm, "path", file.getPath()));

        Files.writeString(file.toPath(), "changed by another program");
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 100, "y", 0));
        assertTrue(call("fsm.save", p("fsmId", fsm, "path", file.getPath(), "ifUnchanged", true)).optBoolean("conflict"));
        assertEquals("changed by another program", Files.readString(file.toPath()));

        assertFalse(call("fsm.save", p("fsmId", fsm, "path", file.getPath())).getBoolean("modified"));
        assertTrue(Files.readString(file.toPath()).contains("<fsm>"));
    }

    /** A sync client can restore the old modification time, and the size can stay the same. */
    public void testExternalChangeWithSameSizeAndTimeIsFound() throws Exception {
        File dir = Files.createTempDirectory("dn-autosave").toFile();
        File dig = new File(dir, "a.dig");
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "And", "x", 100, "y", 100));
        call("doc.save", p("docId", doc, "path", dig.getPath()));

        // Without own changes the document shows the new content.
        replaceSilently(dig, "And", "XOr");
        JSONObject s = call("doc.refresh", p("docId", doc));
        assertEquals("XOr", s.getJSONArray("elements").getJSONObject(0).getString("name"));

        // With own changes auto save keeps the new content.
        call("doc.insertElement", p("docId", doc, "name", "Not", "x", 200, "y", 100));
        String external = replaceSilently(dig, "XOr", "And");
        assertTrue(call("doc.save", p("docId", doc, "path", dig.getPath(), "ifUnchanged", true)).optBoolean("conflict"));
        assertEquals(external, Files.readString(dig.toPath()));

        File fsmFile = new File(dir, "a.fsm");
        int fsm = call("fsm.new", p()).getInt("fsmId");
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 0, "y", 0, "name", "One"));
        call("fsm.save", p("fsmId", fsm, "path", fsmFile.getPath()));
        fsm = call("fsm.open", p("path", fsmFile.getPath())).getInt("fsmId");
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 100, "y", 0));
        external = replaceSilently(fsmFile, "One", "Two");
        assertTrue(call("fsm.save", p("fsmId", fsm, "path", fsmFile.getPath(), "ifUnchanged", true)).optBoolean("conflict"));
        assertEquals(external, Files.readString(fsmFile.toPath()));

        assertEquals("no temporary files stay behind", 2, dir.listFiles().length);
    }

    /** Changes a file as another program would, but keeps its size and modification time. */
    private static String replaceSilently(File file, String from, String to) throws Exception {
        String text = Files.readString(file.toPath());
        assertTrue(text.contains(from) && from.length() == to.length());
        long time = file.lastModified();
        text = text.replace(from, to);
        Files.writeString(file.toPath(), text);
        assertTrue(file.setLastModified(time));
        return text;
    }

    /** Saving a subcircuit does not reset a running simulation in another tab; the tab updates after it stops. */
    public void testSaveKeepsOtherSimulationRunning() throws Exception {
        File dir = Files.createTempDirectory("dn-autosave").toFile();
        int a = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", a, "name", "In", "x", 0, "y", 0));
        call("doc.save", p("docId", a, "path", new File(dir, "a.dig").getPath()));
        call("sim.start", p("docId", a));
        int b = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", b, "name", "Out", "x", 0, "y", 0));

        call("doc.save", p("docId", b, "path", new File(dir, "b.dig").getPath()));
        assertFalse(out.toString(StandardCharsets.UTF_8).contains("\"doc.changed\""));
        assertTrue(call("sim.stop", p("docId", a)).has("elements"));
    }

    /** Only circuits that use the saved file are rendered again, directly or through a subcircuit. */
    public void testSaveRendersOnlyCircuitsThatUseTheFile() throws Exception {
        File dir = Files.createTempDirectory("dn-deps").toFile();
        int child = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", child, "name", "In", "x", 0, "y", 0, "attrs", p("Label", "A")));
        save(child, dir, "child.dig");
        int parent = parentOf(dir, "child.dig", "parent.dig");
        int top = parentOf(dir, "parent.dig", "top.dig");
        int unrelated = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", unrelated, "name", "And", "x", 0, "y", 0));
        save(unrelated, dir, "unrelated.dig");
        int missing = parentOf(dir, "later.dig", "missing.dig");

        call("doc.insertElement", p("docId", child, "name", "In", "x", 0, "y", 100, "attrs", p("Label", "B")));
        int pins = pinsOf(parent);
        assertEquals(Set.of(parent, top, missing), save(child, dir, "child.dig"));
        assertEquals("the parent shows the new input", pins + 1, pinsOf(parent));

        // A new file replaces the missing part.
        int later = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", later, "name", "In", "x", 0, "y", 0, "attrs", p("Label", "C")));
        assertEquals(Set.of(missing), save(later, dir, "later.dig"));
        assertFalse(call("doc.snapshot", p("docId", missing)).getJSONArray("elements").getJSONObject(0).optBoolean("missing"));
        assertEquals(Set.of(), save(unrelated, dir, "unrelated.dig"));

        // A generic circuit can choose its parts by code.
        call("doc.setAttrs", p("docId", top, "values", p("isGeneric", true)));
        assertEquals(Set.of(top), save(unrelated, dir, "unrelated.dig"));
    }

    private int parentOf(File dir, String child, String name) throws Exception {
        int doc = call("doc.new", p()).getInt("docId");
        save(doc, dir, name);
        call("doc.insertElement", p("docId", doc, "name", child, "x", 0, "y", 0));
        save(doc, dir, name);
        return doc;
    }

    private int pinsOf(int doc) {
        return call("doc.snapshot", p("docId", doc)).getJSONArray("elements").getJSONObject(0).getJSONArray("pins").length();
    }

    /** Saves a document and returns the other documents that were rendered again. */
    private Set<Integer> save(int doc, File dir, String name) {
        call("doc.save", p("docId", doc, "path", new File(dir, name).getPath()));
        return events("doc.changed");
    }

    /** The documents named by the events of the last call. */
    private Set<Integer> events(String name) {
        Set<Integer> changed = new HashSet<>();
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optString("event").equals(name))
                changed.add(o.getJSONObject("params").getInt("docId"));
        }
        return changed;
    }

    /** After auto save the opened version is still reachable, and undo brings the changes back. */
    public void testRevertToOpenedVersion() throws Exception {
        File file = new File(Files.createTempDirectory("dn-revert").toFile(), "a.dig");
        int a = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", a, "name", "And", "x", 100, "y", 100));
        call("doc.save", p("docId", a, "path", file.getPath()));
        call("doc.close", p("docId", a));

        JSONObject s = call("doc.open", p("path", file.getPath()));
        int doc = s.getInt("docId");
        assertFalse(s.getBoolean("canRevert"));
        call("doc.insertElement", p("docId", doc, "name", "Or", "x", 200, "y", 100));
        s = call("doc.save", p("docId", doc, "path", file.getPath(), "ifUnchanged", true));
        assertTrue(s.getBoolean("canRevert"));
        assertEquals(2, s.getJSONArray("elements").length());

        s = call("doc.revert", p("docId", doc, "label", "Zurück"));
        assertEquals(1, s.getJSONArray("elements").length());
        assertEquals("And", s.getJSONArray("elements").getJSONObject(0).getString("name"));
        assertTrue(s.getBoolean("modified"));
        assertEquals("Zurück", s.getString("undoLabel"));

        s = call("doc.undo", p("docId", doc));
        assertEquals(2, s.getJSONArray("elements").length());
        s = call("doc.redo", p("docId", doc));
        assertEquals(1, s.getJSONArray("elements").length());

        int fresh = call("doc.new", p()).getInt("docId");
        assertFalse(call("doc.insertElement", p("docId", fresh, "name", "And", "x", 0, "y", 0)).getBoolean("canRevert"));
    }

    /** A part number from before a delete, undo, revert or reorder can mean another part, so the core refuses it. */
    public void testRefusesOldPartNumbers() throws Exception {
        File file = new File(Files.createTempDirectory("dn-numbers").toFile(), "a.dig");
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0));
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 100));
        call("doc.save", p("docId", doc, "path", file.getPath()));
        call("doc.close", p("docId", doc));
        JSONObject s = call("doc.open", p("path", file.getPath()));
        doc = s.getInt("docId");
        JSONArray first = new JSONArray().put(0);

        // A label or a move changes no numbers, so the earlier version is still good.
        int start = s.getInt("version");
        call("doc.setAttrs", p("docId", doc, "version", start, "element", 0, "values", p("Label", "A")));
        call("doc.move", p("docId", doc, "version", start, "elements", first, "dx", 20));
        s = call("doc.setAttrs", p("docId", doc, "version", start, "element", 1, "values", p("Label", "B")));
        assertEquals("B", s.getJSONArray("elements").getJSONObject(1).getString("label"));

        s = checkRenumbers(s, "doc.delete", p("elements", first));
        assertEquals(1, s.getJSONArray("elements").length());
        s = checkRenumbers(s, "doc.undo", p());
        s = checkRenumbers(s, "edit.setOrder", p("kind", "inputs", "names", new JSONArray().put("B").put("A")));
        s = checkRenumbers(s, "doc.undo", p());
        s = checkRenumbers(s, "doc.redo", p());
        s = checkRenumbers(s, "doc.revert", p());
        assertEquals(2, s.getJSONArray("elements").length());
    }

    /** The clipboard can take a moment. If the circuit changes until then, Cut would delete something that it did not copy. */
    public void testCutDeletesOnlyWhatItCopied() {
        int doc = call("doc.new", p()).getInt("docId");
        JSONObject s = call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[0,100],[100,100]]")));
        int shown = s.getInt("version");
        JSONArray wires = new JSONArray().put(0);
        JSONObject copy = call("doc.copy", p("docId", doc, "version", shown, "wires", wires));
        s = call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[100,100],[200,100]]")));
        assertEquals("one longer wire", 1, s.getJSONArray("wires").length());

        JSONObject cut = p("docId", doc, "version", shown, "wires", wires, "copied", copy.optInt("version"));
        assertTrue(call("doc.delete", cut).optBoolean("outdated"));
        assertEquals(1, call("doc.snapshot", p("docId", doc)).getJSONArray("wires").length());

        // Copy can come after an edit that the interface does not show yet. Nothing changed after the copy, so Cut deletes.
        copy = call("doc.copy", p("docId", doc, "version", shown, "wires", wires));
        assertEquals(0, call("doc.delete", cut.put("copied", copy.getInt("version"))).getJSONArray("wires").length());
    }

    /** Runs a change that renumbers parts. After it, requests with the version before are refused. */
    private JSONObject checkRenumbers(JSONObject before, String method, JSONObject params) {
        int doc = before.getInt("docId");
        int old = before.getInt("version");
        JSONArray first = new JSONArray().put(0);
        JSONObject after = call(method, params.put("docId", doc).put("version", old));
        assertTrue(call("doc.setAttrs", p("docId", doc, "version", old, "element", 0, "values", p("Label", "X"))).optBoolean("outdated"));
        assertTrue(call("doc.copy", p("docId", doc, "version", old, "elements", first)).optBoolean("outdated"));
        assertTrue(call("doc.delete", p("docId", doc, "version", old, "elements", first)).optBoolean("outdated"));
        assertEquals(method, after.getInt("version"), call("doc.snapshot", p("docId", doc)).getInt("version"));
        return after;
    }

    /** Each edit can sort, join and split the wires. A number from before the edit still finds its wire. */
    public void testFollowsWires() {
        int doc = call("doc.new", p()).getInt("docId");
        insertWire(doc, 0, 100, 200, 100);
        JSONObject s = insertWire(doc, 0, 200, 100, 200);
        int start = s.getInt("version");
        int[] first = {0};

        // Wire 0 moves past wire 1 and gets its number.
        s = call("doc.move", p("docId", doc, "version", start, "wires", new JSONArray(first), "dy", 200));
        assertEquals("[[0,200,100,200], [0,300,200,300]]", wires(s, 0, 1));
        assertEquals("[[0,300,200,300]]", wires(s, followed(s, first)));

        // A request that still has the numbers from before the move means the same wire.
        s = call("doc.move", p("docId", doc, "version", start, "wires", new JSONArray(first), "dy", 20));
        assertEquals("[[0,200,100,200], [0,320,200,320]]", wires(s, 0, 1));
        String text = call("doc.copy", p("docId", doc, "version", start, "wires", new JSONArray(first))).getString("text");
        assertTrue(text, text.contains("320") && !text.contains("\"200\" y=\"200\""));

        // A new wire that sorts before the others.
        int[] moved = followed(s, new int[]{1});
        s = insertWire(doc, 0, 160, 100, 160);
        assertEquals("[[0,320,200,320]]", wires(s, followed(s, moved)));

        // A branch splits the wire: both pieces stay selected.
        moved = followed(s, moved);
        s = insertWire(doc, 100, 320, 100, 400);
        assertEquals("[[0,320,100,320], [100,320,200,320]]", wires(s, followed(s, moved)));

        // The next wire extends it: the joined wire stays selected.
        moved = followed(s, moved);
        s = insertWire(doc, 200, 320, 300, 320);
        assertEquals("[[0,320,100,320], [100,320,300,320]]", wires(s, followed(s, moved)));

        s = call("doc.delete", p("docId", doc, "version", start, "wires", new JSONArray(first)));
        assertEquals("[[0,160,100,160], [0,200,100,200], [100,320,100,400]]", wires(s, 0, 1, 2));

        // Undo and redo replace the circuit, so numbers from before are refused.
        for (String method : new String[]{"doc.undo", "doc.redo"}) {
            int old = s.getInt("version");
            s = call(method, p("docId", doc));
            assertEquals(s.getInt("version"), s.getInt("numbering"));
            assertTrue(call("doc.delete", p("docId", doc, "version", old, "wires", new JSONArray(first))).optBoolean("outdated"));
        }
    }

    /** Cut sends the old number of its wire and the version of its copy. */
    public void testCutFollowsWires() {
        int doc = call("doc.new", p()).getInt("docId");
        insertWire(doc, 0, 100, 200, 100);
        int shown = insertWire(doc, 0, 200, 100, 200).getInt("version");
        JSONArray first = new JSONArray().put(0);
        call("doc.move", p("docId", doc, "version", shown, "wires", first, "dy", 200)); // it is wire 1 now
        int copied = call("doc.copy", p("docId", doc, "version", shown, "wires", first)).getInt("version");
        JSONObject s = call("doc.delete", p("docId", doc, "version", shown, "wires", first, "copied", copied));
        assertEquals(1, s.getJSONArray("wires").length());
        assertEquals("[[0,200,100,200]]", wires(s, 0));
    }

    private JSONObject insertWire(int doc, int x1, int y1, int x2, int y2) {
        return call("doc.insertWires", p("docId", doc, "points",
                new JSONArray(new int[][]{{x1, y1}, {x2, y2}})));
    }

    /** What the interface does with its selected wires when a snapshot arrives. */
    private static int[] followed(JSONObject snapshot, int[] wires) {
        java.util.TreeSet<Integer> now = new java.util.TreeSet<>();
        for (int w : wires) {
            JSONArray to = snapshot.getJSONObject("wireMap").optJSONArray(Integer.toString(w));
            if (to == null)
                now.add(w);
            else
                for (int i = 0; i < to.length(); i++)
                    now.add(to.getInt(i));
        }
        return now.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The end points of the wires with the given numbers, sorted. */
    private static String wires(JSONObject snapshot, int... numbers) {
        java.util.TreeSet<String> set = new java.util.TreeSet<>();
        for (int n : numbers) {
            JSONObject w = snapshot.getJSONArray("wires").getJSONObject(n);
            set.add("[" + w.getInt("x1") + "," + w.getInt("y1") + "," + w.getInt("x2") + "," + w.getInt("y2") + "]");
        }
        return set.toString();
    }

    public void testRefusesOldStateNumbers() {
        int fsm = call("fsm.new", p()).getInt("fsmId");
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 0, "y", 0));
        int old = call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 100, "y", 0)).getInt("version");
        old = checkRenumbersStates(old, "fsm.edit", p("fsmId", fsm, "op", "removeState", "index", 0, "version", old));
        old = checkRenumbersStates(old, "fsm.undo", p("fsmId", fsm));
        checkRenumbersStates(old, "fsm.redo", p("fsmId", fsm));
        // A new state needs no number.
        assertEquals(2, call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 0, "y", 0, "version", old)).getJSONArray("states").length());
    }

    private int checkRenumbersStates(int old, String method, JSONObject params) {
        JSONObject after = call(method, params);
        assertTrue(method, call("fsm.edit", p("fsmId", params.getInt("fsmId"), "op", "updateState", "index", 0, "name", "X", "version", old)).optBoolean("outdated"));
        return after.getInt("version");
    }

    public void testRevertStateMachineToOpenedVersion() throws Exception {
        File file = new File(Files.createTempDirectory("dn-revert").toFile(), "a.fsm");
        int m = call("fsm.new", p()).getInt("fsmId");
        call("fsm.edit", p("fsmId", m, "op", "addState", "x", 0, "y", 0));
        call("fsm.save", p("fsmId", m, "path", file.getPath()));

        JSONObject s = call("fsm.open", p("path", file.getPath()));
        int fsm = s.getInt("fsmId");
        assertFalse(s.getBoolean("canRevert"));
        call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 100, "y", 0));
        s = call("fsm.save", p("fsmId", fsm, "path", file.getPath(), "ifUnchanged", true));
        assertTrue(s.getBoolean("canRevert"));
        assertEquals(2, s.getJSONArray("states").length());

        s = call("fsm.revert", p("fsmId", fsm));
        assertEquals(1, s.getJSONArray("states").length());
        assertTrue(s.getBoolean("modified"));
        assertEquals(2, call("fsm.undo", p("fsmId", fsm)).getJSONArray("states").length());
    }

    public void testEditUndoSave() throws Exception {
        JSONObject s = call("doc.new", p());
        int doc = s.getInt("docId");
        assertEquals(0, s.getJSONArray("elements").length());

        s = call("doc.insertElement", p("docId", doc, "name", "And", "x", 100, "y", 100));
        assertEquals(1, s.getJSONArray("elements").length());
        assertTrue(s.getBoolean("canUndo"));
        JSONObject and = s.getJSONArray("elements").getJSONObject(0);
        assertEquals(100, and.getInt("x"));
        assertTrue(and.has("svg"));
        assertTrue(and.getString("svg").contains("var(--dig-main)"));

        s = call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 100));
        s = call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[0,100],[100,100]]")));
        assertEquals(1, s.getJSONArray("wires").length());

        // moving the And gate drags the connected wire end along
        s = call("doc.move", p("docId", doc, "elements", new JSONArray("[0]"), "dx", 40, "dy", 0));
        assertEquals(140, s.getJSONArray("elements").getJSONObject(0).getInt("x"));
        JSONObject w = s.getJSONArray("wires").getJSONObject(0);
        assertEquals(140, Math.max(w.getInt("x1"), w.getInt("x2")));

        s = call("doc.undo", p("docId", doc));
        assertEquals(100, s.getJSONArray("elements").getJSONObject(0).getInt("x"));
        s = call("doc.redo", p("docId", doc));
        assertEquals(140, s.getJSONArray("elements").getJSONObject(0).getInt("x"));

        s = call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Inputs", 3)));
        assertEquals(3, s.getJSONArray("elements").getJSONObject(0).getJSONArray("pins").length() - 1);

        JSONObject attrs = call("doc.attrs", p("docId", doc, "element", 0));
        assertTrue(attrs.getJSONArray("attrs").length() > 2);

        File f = File.createTempFile("next", ".dig");
        s = call("doc.save", p("docId", doc, "path", f.getPath()));
        assertFalse(s.getBoolean("modified"));
        Circuit c = Circuit.loadCircuit(f, new ShapeFactory(new ElementLibrary()));
        assertEquals(2, c.getElements().size());
        assertEquals(1, c.getWires().size());

        s = call("doc.delete", p("docId", doc, "elements", new JSONArray("[0,1]"), "wires", new JSONArray("[0]")));
        assertEquals(0, s.getJSONArray("elements").length());
        assertTrue(s.getBoolean("modified"));
        f.delete();
    }

    /** JavaScript numbers are only exact up to 2^53, so 64-bit values travel as text. */
    public void testLargeConstantStaysExact() throws Exception {
        String odd = "9007199254740993";
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "Const", "x", 0, "y", 0, "attrs", p("Bits", 64)));
        call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Value", odd)));
        assertEquals(odd, attr(doc, "Value"));

        File f = File.createTempFile("next", ".dig");
        call("doc.save", p("docId", doc, "path", f.getPath()));
        assertTrue(Files.readString(f.toPath()).contains("<long>" + odd + "</long>"));
        doc = call("doc.open", p("path", f.getPath())).getInt("docId");
        assertEquals(odd, attr(doc, "Value"));
        assertTrue(f.delete());

        call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Value", "0xffffffffffffffff")));
        assertEquals("-1", attr(doc, "Value"));
        call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Value", "9223372036854775808")));
        assertEquals("-9223372036854775808", attr(doc, "Value"));

        // Values outside 64 bits are refused and change nothing.
        for (String tooLarge : new String[]{"18446744073709551616", "-9223372036854775809",
                "0x10000000000000000", "0b1" + "0".repeat(64), "02000000000000000000000"}) {
            assertTrue(fails("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Value", tooLarge))));
            assertEquals("-9223372036854775808", attr(doc, "Value"));
        }
        call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Value", "01777777777777777777777")));
        assertEquals("-1", attr(doc, "Value"));

        // The default value of an input has its own type, because it can also be "Z".
        doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0, "attrs", p("Bits", 64)));
        assertTrue(fails("doc.setAttrs", p("docId", doc, "element", 0, "values", p("InDefault", "0x10000000000000000"))));
        call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("InDefault", "0xffffffffffffffff")));
        assertEquals("-1", attr(doc, "InDefault"));
    }

    private Object attr(int doc, String key) {
        JSONArray attrs = call("doc.attrs", p("docId", doc, "element", 0)).getJSONArray("attrs");
        for (int i = 0; i < attrs.length(); i++)
            if (attrs.getJSONObject(i).getString("key").equals(key))
                return attrs.getJSONObject(i).get("value");
        fail("no attribute " + key);
        return null;
    }

    private boolean fails(String method, JSONObject params) {
        out.reset();
        sidecar.handle(new JSONObject().put("id", ++id).put("method", method).put("params", params).toString());
        return new JSONObject(out.toString(StandardCharsets.UTF_8)).has("error");
    }

    public void testCopyPasteUsesDigitalClipboardFormat() {
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "Or", "x", 0, "y", 0));
        String text = call("doc.copy", p("docId", doc, "elements", new JSONArray("[0]"))).getString("text");
        assertTrue(text.contains("<visualElement>"));
        JSONObject s = call("doc.paste", p("docId", doc, "text", text, "dx", 200, "dy", 0));
        assertEquals(2, s.getJSONArray("elements").length());
        assertEquals(200, s.getJSONArray("elements").getJSONObject(1).getInt("x"));
    }

    public void testSimulationAndTests() throws Exception {
        JSONObject s = call("doc.open", p("path", findAnyWithTests().getPath()));
        int doc = s.getInt("docId");
        JSONObject frame = call("sim.start", p("docId", doc));
        assertTrue(frame.has("running"));
        call("sim.stop", p("docId", doc));
        JSONObject tests = call("test.run", p("docId", doc));
        JSONArray cases = tests.getJSONArray("cases");
        assertTrue(cases.length() > 0);
        for (int i = 0; i < cases.length(); i++)
            assertTrue(cases.getJSONObject(i).getString("name"), cases.getJSONObject(i).getBoolean("passed"));
    }

    /** The counts are those of the test, not of the limited table with its extra rows for clock edges. */
    public void testTestCountsIncludeEveryTestedRow() throws Exception {
        assertCounts(runTests(new File(Resources.getRoot(), "dig/hdl/model2/freqHalf.dig")), 4, 0, false);

        String splitter = Files.readString(new File(Resources.getRoot(), "dig/test/splitter/splitter1.dig").toPath());
        String block = "repeat(256) (n) ((n&gt;&gt;4)&amp;15) (n&amp;15) (n&amp;63)";
        assertTrue(splitter.contains(block));
        String wrong = "repeat(3000) 0 1 1 1";
        File f = File.createTempFile("next", ".dig");
        Files.writeString(f.toPath(), splitter.replace(block, (block + "\n").repeat(6)));
        assertCounts(runTests(f), 1536, 0, true);
        Files.writeString(f.toPath(), splitter.replace(block, block + "\n" + wrong));
        assertCounts(runTests(f), 3256, 3000, true);
        assertTrue(f.delete());
    }

    private JSONObject runTests(File file) {
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        return call("test.run", p("docId", doc)).getJSONArray("cases").getJSONObject(0);
    }

    private static void assertCounts(JSONObject test, int total, int failed, boolean truncated) {
        assertEquals(total, test.getInt("total"));
        assertEquals(failed, test.getInt("failed"));
        assertEquals(truncated, test.getBoolean("truncated"));
        assertEquals(failed == 0, test.getBoolean("passed"));
    }

    private int gateCircuit(String gate) {
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0, "attrs", p("Label", "A")));
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 40, "attrs", p("Label", "B")));
        JSONObject snapshot = call("doc.insertElement", p("docId", doc, "name", gate, "x", 100, "y", 0));
        JSONArray pins = snapshot.getJSONArray("elements").getJSONObject(2).getJSONArray("pins");
        call("doc.insertElement", p("docId", doc, "name", "Out", "x", 200, "y", 20, "attrs", p("Label", "Y")));
        call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[0,0],[100,0]]")));
        call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[0,40],[100,40]]")));
        for (int i = 0; i < pins.length(); i++) {
            JSONArray pin = pins.getJSONArray(i);
            if (pin.getInt(2) == 1)
                call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[" + pin.getInt(0) + ",20],[200,20]]")));
        }
        return doc;
    }

    public void testTraceDecidingInputs() {
        java.util.Random random = new java.util.Random(31);
        for (String gate : new String[]{"And", "Or", "XOr", "NAnd", "NOr", "XNOr"}) {
            int doc = gateCircuit(gate);
            JSONObject frame = call("sim.start", p("docId", doc));
            assertTrue(gate + frame.optString("error"), frame.has("wires"));
            JSONArray wires = frame.getJSONArray("wires");
            JSONObject query = p("docId", doc);
            for (int w = 0; w < wires.length(); w++)
                if (wires.getJSONObject(w).getInt("y1") == 20)
                    query.put("wire", w);
            for (int i = 0; i < 12; i++) {
                int source = random.nextInt(2);
                int neutral = gate.endsWith("And") ? 1 : 0;
                int state = random.nextInt(2);
                call("sim.setValue", p("docId", doc, "element", 1 - source, "value", "" + neutral));
                JSONObject set = p("docId", doc, "element", source, "value", "" + state);
                call("sim.setValue", set);
                JSONObject trace = call("sim.trace", query);
                assertTrue(trace.toString(), trace.getJSONArray("elements").toList().contains(source));
                assertTrue(trace.similar(call("sim.trace", query)));
                call("sim.setValue", set.put("value", "" + (1 - state)));
                JSONObject changed = call("sim.trace", query);
                assertFalse(trace.toString(), trace.getJSONArray("steps").getJSONObject(0).getString("state")
                        .equals(changed.getJSONArray("steps").getJSONObject(0).getString("state")));
            }
            call("sim.stop", query);
        }
    }

    public void testTraceFollowsOnlyTheSelectedMuxDataInput() {
        File file = new File(Resources.getRoot(), "dig/hdl/mux.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        call("sim.start", p("docId", doc));
        for (int i = 0; i < 2; i++) {
            call("sim.setValue", p("docId", doc, "element", 4, "value", "" + i));
            JSONObject trace = call("sim.trace", p("docId", doc, "wire", 2));
            java.util.List<Object> elements = trace.getJSONArray("elements").toList();
            assertTrue(elements.contains(i));
            assertTrue(elements.contains(4));
            assertFalse(elements.contains(1 - i));
        }
        call("sim.stop", p("docId", doc));
    }

    public void testTraceDisabledDriver() {
        File file = new File(Resources.getRoot(), "dig/test/vhdl/driver1.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        call("sim.start", p("docId", doc));
        JSONObject trace = call("sim.trace", p("docId", doc, "wire", 0));
        assertEquals("Z", trace.getJSONArray("steps").getJSONObject(0).getString("state"));
        assertEquals("traceOff", trace.getJSONArray("steps").getJSONObject(1).getString("reason"));
        assertEquals(2, trace.getJSONArray("elements").length());
        call("sim.stop", p("docId", doc));
    }

    public void testTraceClosedSwitchAndPullUp() {
        File file = new File(Resources.getRoot(), "dig/test/switch/switchAsInput.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        call("sim.start", p("docId", doc));
        JSONObject query = p("docId", doc, "wire", 0);
        JSONObject open = call("sim.trace", query);
        assertTrue(open.toString(), open.toString().contains("traceResistor"));
        assertFalse(open.toString().contains("traceBlackBox"));
        for (int y : new int[]{360, 300})
            call("sim.mouse", p("docId", doc, "type", "click", "x", 500, "y", y));
        JSONObject closed = call("sim.trace", query);
        assertTrue(closed.toString(), closed.toString().contains("Ground"));
        assertTrue(closed.toString().contains("traceClosed"));
        assertFalse(closed.toString().contains("traceFeedback"));
        assertTrue(closed.similar(call("sim.trace", query)));
    }

    public void testTraceFeedbackHasAName() {
        File root = Resources.getRoot().getParentFile().getParentFile();
        File file = new File(root, "main/dig/sequential/RS.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        call("sim.start", p("docId", doc));
        JSONArray steps = call("sim.trace", p("docId", doc, "wire", 0)).getJSONArray("steps");
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if ("traceFeedback".equals(step.getString("reason"))) {
                assertTrue(step.getString("name").contains("NOr"));
                return;
            }
        }
        fail(steps.toString());
    }

    public void testTraceSplitterOffset() {
        File file = new File(Resources.getRoot(), "dig/test/splitter/splitter1.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        call("sim.start", p("docId", doc));
        JSONObject trace = call("sim.trace", p("docId", doc, "wire", 2, "bit", 3));
        assertEquals(trace.toString(), 7, trace.getJSONArray("steps").getJSONObject(1).getInt("bit"));
        call("sim.stop", p("docId", doc));
    }

    private JSONObject extraction(JSONObject snapshot, String name, int... parts) {
        return p("docId", snapshot.getInt("docId"), "version", snapshot.getInt("version"),
                "file", snapshot.optString("file"),
                "name", name, "elements", new JSONArray(parts));
    }

    public void testExtractRoundTripAndUndo() throws Exception {
        File folder = Files.createTempDirectory("extract").toFile();
        File parent = new File(folder, "Parent.dig");
        int doc = gateCircuit("And");
        JSONObject target = p("docId", doc);
        JSONObject before = call("doc.save", p("docId", doc, "path", parent.getPath()));
        JSONArray rows = call("analyse.run", target).getJSONArray("rows");
        JSONObject after = call("doc.extract", extraction(before, "Logic", 2));
        assertEquals("Logic.dig", after.getJSONArray("elements").getJSONObject(3).getString("name"));
        assertTrue(rows.similar(call("analyse.run", target).getJSONArray("rows")));
        assertFalse(call("doc.undo", target).getBoolean("modified"));
        assertTrue(new File(folder, "Logic.dig").isFile());
        assertTrue(rows.similar(call("analyse.run", target).getJSONArray("rows")));
        call("doc.redo", target);
        call("doc.save", p("docId", doc, "path", parent.getPath()));
        call("doc.close", target);
        int reopened = call("doc.open", p("path", parent.getPath())).getInt("docId");
        assertTrue(rows.similar(call("analyse.run", p("docId", reopened)).getJSONArray("rows")));
    }

    public void testExtractRefusalsDoNotWrite() throws Exception {
        File folder = Files.createTempDirectory("extract").toFile();
        int doc = gateCircuit("Or");
        assertTrue(fails("doc.extract", extraction(call("doc.snapshot", p("docId", doc)), "Logic", 2)));
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        assertTrue(fails("doc.extract", extraction(saved, "../Bad", 2)));
        assertTrue(fails("doc.extract", extraction(saved, "Logic", 3)));
        assertTrue(fails("doc.extract", extraction(saved, "Logic").put("wires", new JSONArray("[0]"))));
        File existing = new File(folder, "Taken.dig");
        Files.writeString(existing.toPath(), "keep");
        assertTrue(fails("doc.extract", extraction(saved, "Taken", 2)));
        assertEquals("keep", Files.readString(existing.toPath()));
        assertEquals(saved.getInt("version"), call("doc.snapshot", p("docId", doc)).getInt("version"));
        call("doc.delete", p("docId", doc, "elements", new JSONArray("[3]")));
        assertTrue(call("doc.extract", extraction(saved, "Logic", 2)).getBoolean("outdated"));
        assertFalse(new File(folder, "Logic.dig").exists());
    }

    /** An edit that keeps the part numbers does not refuse the extraction, for example auto save or typed text. */
    public void testExtractAfterEditWithSameNumbers() throws Exception {
        File folder = Files.createTempDirectory("extract").toFile();
        int doc = gateCircuit("And");
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Label", "Changed")));
        JSONObject after = call("doc.extract", extraction(saved, "Logic", 2).put("label", "Teil erstellen"));
        assertEquals("Teil erstellen", after.getString("undoLabel"));
        JSONArray pins = after.getJSONArray("elements").getJSONObject(3).getJSONArray("pins");
        assertEquals("Changed", pins.getJSONArray(0).getString(3));
    }

    /** Every other open circuit of the folder can use the new part at once, or after its simulation stops. */
    public void testExtractUpdatesOtherCircuits() throws Exception {
        File folder = Files.createTempDirectory("extract").toFile();
        int doc = gateCircuit("And");
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        int idle = parentOf(folder, "Logic.dig", "Idle.dig");
        int running = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", running, "name", "In", "x", 0, "y", 0));
        save(running, folder, "Running.dig");
        call("sim.start", p("docId", running));

        call("doc.extract", extraction(saved, "Logic", 2));
        assertEquals(Set.of(doc, idle), events("lib.changed"));
        assertEquals(Set.of(idle), events("doc.changed"));
        assertEquals(3, pinsOf(idle));

        call("sim.stop", p("docId", running));
        assertEquals(Set.of(running), events("lib.changed"));
        JSONArray parts = call("doc.insertElement", p("docId", running, "name", "Logic.dig", "x", 200, "y", 0)).getJSONArray("elements");
        assertEquals(3, parts.getJSONObject(1).getJSONArray("pins").length());
    }

    public void testExtractRotatedGateAndDuplicateLabels() throws Exception {
        int doc = gateCircuit("And");
        call("doc.move", p("docId", doc, "elements", new JSONArray("[2]"), "rot", 1));
        call("doc.setAttrs", p("docId", doc, "element", 3, "values", p("Label", "A")));
        File folder = Files.createTempDirectory("rotated").toFile();
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        JSONObject result = call("doc.extract", extraction(saved, "Rotated", 2));
        JSONArray pins = result.getJSONArray("elements").getJSONObject(3).getJSONArray("pins");
        Set<String> names = new HashSet<>();
        for (int i = 0; i < pins.length(); i++)
            names.add(pins.getJSONArray(i).getString(3));
        assertEquals(new HashSet<>(Arrays.asList("A", "B", "A_2")), names);
        JSONObject child = call("doc.open", p("path", new File(folder, "Rotated.dig").getPath()));
        assertEquals(1, child.getJSONArray("elements").getJSONObject(0).getInt("rot"));
    }

    public void testExtractRejectsArrowsAndMultipleDrivers() throws Exception {
        int doc = gateCircuit("And");
        File folder = Files.createTempDirectory("refuse").toFile();
        call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        JSONArray notes = new JSONArray().put(p("text", "Gate", "x", 0, "y", -40, "arrow", p("x", 120, "y", 20)));
        JSONObject noted = call("doc.notes", p("docId", doc, "before", new JSONArray(), "notes", notes));
        assertTrue(fails("doc.extract", extraction(noted, "Logic", 2)));
        assertTrue(notes.similar(call("doc.snapshot", p("docId", doc)).getJSONArray("notes")));
        call("doc.undo", p("docId", doc));
        JSONObject shorted = call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[0,0],[0,40]]")));
        assertTrue(fails("doc.extract", extraction(shorted, "Logic", 2)));
        assertFalse(new File(folder, "Logic.dig").exists());
    }

    public void testExtractMajorityFanOut() throws Exception {
        File file = new File("docs/demo/Mehrheit.dig");
        int doc = call("doc.open", p("path", file.getAbsolutePath())).getInt("docId");
        File folder = Files.createTempDirectory("majority").toFile();
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        JSONObject target = p("docId", doc);
        JSONArray rows = call("analyse.run", target).getJSONArray("rows");
        JSONObject after = call("doc.extract", extraction(saved, "Vote", 0, 1, 2, 3, 4, 5, 6, 7, 8).put("wires", new JSONArray("[1,4,5]")));
        assertEquals(5, after.getJSONArray("kept").length());
        JSONArray parts = after.getJSONArray("elements");
        assertEquals(4, parts.getJSONObject(parts.length() - 1).getJSONArray("pins").length());
        assertTrue(rows.similar(call("analyse.run", target).getJSONArray("rows")));
    }

    public void testExtractKeepsTunnelNetsSeparate() throws Exception {
        File folder = Files.createTempDirectory("tunnels").toFile();
        int doc = gateCircuit("And");
        call("doc.insertElement", p("docId", doc, "name", "Tunnel", "x", 0, "y", 0, "attrs", p("NetName", "Vote_B")));
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        JSONObject target = p("docId", doc);
        JSONArray rows = call("analyse.run", target).getJSONArray("rows");
        JSONObject after = call("doc.extract", extraction(saved, "Vote", 2));
        assertTrue(after.getBoolean("addedTunnels"));
        JSONArray elements = after.getJSONArray("elements");
        int tunnels = 0;
        for (int i = 0; i < elements.length(); i++)
            if ("Tunnel".equals(elements.getJSONObject(i).getString("name")))
                tunnels++;
        assertEquals(2, tunnels);
        assertTrue(rows.similar(call("analyse.run", target).getJSONArray("rows")));
    }

    public void testExtractConstantLeavesOutputVisible() throws Exception {
        File folder = Files.createTempDirectory("constant").toFile();
        File file = new File(Resources.getRoot(), "dig/hdl/const3.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        JSONArray parts = call("doc.extract", extraction(saved, "Zero", 1)).getJSONArray("elements");
        JSONArray output = parts.getJSONObject(0).getJSONArray("box");
        JSONArray block = parts.getJSONObject(1).getJSONArray("box");
        assertTrue(block.getInt(2) < output.getInt(0) || output.getInt(2) < block.getInt(0)
                || block.getInt(3) < output.getInt(1) || output.getInt(3) < block.getInt(1));
    }

    public void testExtractReadOnlyFolder() throws Exception {
        File folder = Files.createTempDirectory("readonly").toFile();
        int doc = gateCircuit("And");
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        if (!folder.setWritable(false))
            return;
        try {
            if (!folder.canWrite()) {
                assertTrue(fails("doc.extract", extraction(saved, "Logic", 2)));
                assertEquals("extractWrite", new JSONObject(out.toString(StandardCharsets.UTF_8))
                        .getJSONObject("error").getString("message"));
                assertFalse(new File(folder, "Logic.dig").exists());
            }
        } finally {
            assertTrue(folder.setWritable(true));
        }
    }

    public void testExtractAvoidsExistingFlipFlops() throws Exception {
        Circuit parent = extractPart(new File("src/main/dig/test/CounterWithTest.dig"), 3);
        assertNoWireInside(parent, new Rectangle2D.Double(604, 180, 52, 40));
        assertNoWireInside(parent, new Rectangle2D.Double(604, 280, 52, 40));
    }

    public void testExtractAvoidsExistingPowerSupplyWithBothPinsOnLeft() throws Exception {
        Circuit parent = extractPart(new File(Resources.getRoot(), "dig/test/power/power.dig"), 1);
        assertNoWireInside(parent, new Rectangle2D.Double(404, 316, 48, 28));
    }

    private void assertNoWireInside(Circuit parent, Rectangle2D body) {
        for (Wire wire : parent.getWires())
            assertFalse(body.intersectsLine(wire.p1.x, wire.p1.y, wire.p2.x, wire.p2.y));
    }

    public void testExtractAvoidsExistingUnusedOutput() throws Exception {
        Circuit parent = extractPart(new File(Resources.getRoot(), "dig/backtrack/dif.dig"), 3);
        Vector unusedQ = new Vector(440, 280);
        for (Wire wire : parent.getWires())
            assertFalse(wire.isPosOnWire(unusedQ));
    }

    private Circuit extractPart(File source, int index) throws Exception {
        File file = new File(Files.createTempDirectory("route").toFile(), "Parent.dig");
        Files.copy(source.toPath(), file.toPath());
        DocumentSession doc = new DocumentSession(1, file);
        new ExtractSubcircuit(doc, new ItemSelection(new int[]{index}, new int[0])).create("Logic", "extract");
        return doc.getCircuit();
    }

    public void testExtractAvoidsPinInMiddleOfWire() {
        ShapeFactory shapes = new ShapeFactory(new ElementLibrary());
        Circuit parent = new Circuit();
        parent.getWires().add(new Wire(new Vector(100, 0), new Vector(100, 200)));
        SubcircuitWiring wiring = new SubcircuitWiring(parent, shapes);
        wiring.start();
        VisualElement part = new VisualElement("In").setShapeFactory(shapes);
        parent.add(part.setPos(new Vector(100, 80)));
        assertFalse(wiring.valid());
        part.setPos(new Vector(100, 0));
        assertTrue(wiring.valid());
    }

    public void testExtractDirectTunnelAtInputAndOutput() throws Exception {
        extractTunnelChain(1);
    }

    public void testExtractDirectTunnelBetweenSelectedGates() throws Exception {
        extractTunnelChain(1, 2);
    }

    private void extractTunnelChain(int... selection) throws Exception {
        int doc = call("doc.new", p()).getInt("docId");
        JSONObject target = p("docId", doc);
        String[] parts = {"In", "Not", "Not", "Out"};
        for (int i = 0; i < parts.length; i++)
            call("doc.insertElement", p("docId", doc, "name", parts[i], "x", i * 200, "y", 0,
                    "attrs", p("Label", "P" + i)));
        JSONArray elements = call("doc.snapshot", target).getJSONArray("elements");
        for (int i = 0; i < elements.length(); i++) {
            JSONArray pins = elements.getJSONObject(i).getJSONArray("pins");
            for (int j = 0; j < pins.length(); j++) {
                JSONArray pin = pins.getJSONArray(j);
                int link = pin.getInt(2) == 1 ? i : i - 1;
                call("doc.insertElement", p("docId", doc, "name", "Tunnel", "x", pin.getInt(0),
                        "y", pin.getInt(1), "attrs", p("NetName", "T" + link)));
            }
        }
        File folder = Files.createTempDirectory("direct").toFile();
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        JSONArray rows = call("analyse.run", target).getJSONArray("rows");
        JSONArray after = call("doc.extract", extraction(saved, "Logic", selection)).getJSONArray("elements");
        for (int i = 0; i < after.length(); i++)
            if (after.getJSONObject(i).getString("name").equals("Logic.dig"))
                assertEquals(2, after.getJSONObject(i).getJSONArray("pins").length());
        assertTrue(rows.similar(call("analyse.run", target).getJSONArray("rows")));
        assertTrue(saved.getJSONArray("elements").similar(call("doc.undo", target).getJSONArray("elements")));
    }

    public void testExtractSplitter() throws Exception {
        File file = new File(Resources.getRoot(), "dig/test/splitter/splitter1.dig");
        int doc = call("doc.open", p("path", file.getPath())).getInt("docId");
        File folder = Files.createTempDirectory("split").toFile();
        JSONObject saved = call("doc.save", p("docId", doc, "path", new File(folder, "Parent.dig").getPath()));
        assertCounts(call("test.run", p("docId", doc)).getJSONArray("cases").getJSONObject(0), 256, 0, false);
        call("doc.extract", extraction(saved, "Slices", 0, 5));
        call("doc.save", p("docId", doc));
        assertCounts(call("test.run", p("docId", doc)).getJSONArray("cases").getJSONObject(0), 256, 0, false);
    }

    public void testExtractRandomGateNetworks() throws Exception {
        java.util.Random random = new java.util.Random(613);
        String[] gates = {"And", "Or", "XOr", "NAnd", "NOr", "XNOr"};
        for (int i = 0; i < 32; i++) {
            int doc = call("doc.new", p()).getInt("docId");
            JSONObject target = p("docId", doc);
            for (int j = 0; j < 3; j++)
                call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", j == 2 ? 60 : j * 40,
                        "attrs", p("Label", "I" + j)));
            for (int j = 0; j < 2; j++) {
                JSONObject s = call("doc.insertElement", p("docId", doc, "name", gates[random.nextInt(gates.length)],
                        "x", 160 + j * 200, "y", j * 20));
                JSONArray pins = s.getJSONArray("elements").getJSONObject(3 + j).getJSONArray("pins");
                for (int k = 0; k < pins.length(); k++) {
                    JSONArray pin = pins.getJSONArray(k);
                    if (pin.getInt(2) == 1)
                        wire(doc, pin.getInt(0), 360 + j * 200, pin.getInt(1));
                }
            }
            call("doc.insertElement", p("docId", doc, "name", "Out", "x", 560, "y", 40, "attrs", p("Label", "Y")));
            wire(doc, 0, 160, 0);
            wire(doc, 0, 160, 40);
            wire(doc, 0, 360, 60);
            File file = new File(Files.createTempDirectory("random").toFile(), "Parent.dig");
            JSONObject saved = call("doc.save", p("docId", doc, "path", file.getPath()));
            JSONObject before = call("analyse.run", target);
            assertEquals(8, before.getJSONArray("rows").length());
            JSONObject request = i % 2 == 0 ? extraction(saved, "Logic", 3, 4) : extraction(saved, "Logic", 3);
            call("doc.extract", request);
            JSONObject after = call("analyse.run", target);
            for (String key : Arrays.asList("inputs", "outputs", "rows"))
                assertTrue(i + ": " + key, before.getJSONArray(key).similar(after.getJSONArray(key)));
            call("doc.close", target);
        }
    }

    private void wire(int doc, int start, int end, int y) {
        call("doc.insertWires", p("docId", doc, "points", new JSONArray(new int[][]{{start, y}, {end, y}})));
    }

    public void testAnalysis() throws Exception {
        int doc = gateCircuit("And");
        JSONObject a = call("analyse.run", p("docId", doc));
        assertEquals(4, a.getJSONArray("rows").length());
        assertEquals("Y", a.getJSONArray("outputs").getString(0));
        assertEquals(1, a.getJSONArray("expressions").length());
        assertEquals(1, a.getJSONArray("kmaps").length());
        JSONObject created = call("analyse.createCircuit", p("docId", doc, "mode", "nand"));
        assertTrue(created.getJSONArray("elements").length() > 0);
        assertTrue(created.getBoolean("modified"));
    }

    /** The interface compares the revisions to find out if test results are out of date. */
    public void testTestResultsBelongToOneRevision() throws Exception {
        File file = new File(Files.createTempDirectory("dn-tests").toFile(), "a.dig");
        int doc = call("doc.open", p("path", findAnyWithTests().getPath())).getInt("docId");
        JSONObject s = call("doc.save", p("docId", doc, "path", file.getPath()));
        int tested = call("test.run", p("docId", doc)).getInt("revision");
        assertEquals(s.getInt("revision"), tested);
        assertEquals("a save keeps the results", tested, call("doc.save", p("docId", doc, "path", file.getPath())).getInt("revision"));

        s = call("doc.delete", p("docId", doc, "elements", new JSONArray(), "wires", new JSONArray("[0]")));
        assertTrue(s.getInt("revision") != tested);
        s = call("doc.undo", p("docId", doc));
        assertTrue(s.getInt("revision") != tested);
        tested = call("test.run", p("docId", doc)).getInt("revision");
        assertEquals(s.getInt("revision"), tested);

        call("lib.reload", p("docId", doc));
        assertTrue("the window gets the new revision", out.toString(StandardCharsets.UTF_8).contains("\"doc.changed\""));
        assertTrue(call("doc.snapshot", p("docId", doc)).getInt("revision") != tested);

        // The folder decides which subcircuits the circuit gets.
        tested = call("test.run", p("docId", doc)).getInt("revision");
        File other = new File(Files.createTempDirectory("dn-tests").toFile(), "a.dig");
        s = call("doc.save", p("docId", doc, "path", other.getPath()));
        assertTrue("a save in another folder makes the results old", s.getInt("revision") != tested);
    }

    public void testClickTogglesInput() {
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0));
        call("doc.insertElement", p("docId", doc, "name", "Out", "x", 100, "y", 0));
        call("doc.insertWires", p("docId", doc, "points", new JSONArray("[[0,0],[100,0]]")));
        JSONObject f = call("sim.start", p("docId", doc));
        JSONObject in = f.getJSONArray("elements").getJSONObject(0);
        assertTrue(in.optBoolean("interactive"));
        JSONArray box = in.getJSONArray("box");
        int x = (box.getInt(0) + box.getInt(2)) / 2;
        int y = (box.getInt(1) + box.getInt(3)) / 2;
        call("sim.mouse", p("docId", doc, "type", "press", "x", x, "y", y));
        call("sim.mouse", p("docId", doc, "type", "release", "x", x, "y", y));
        call("sim.mouse", p("docId", doc, "type", "click", "x", x, "y", y));
        JSONObject f2 = call("sim.step", p("docId", doc));
        String all = f2.toString();
        assertTrue(all, all.contains("wire-high"));
        call("sim.stop", p("docId", doc));
    }

    public void testReadEndOfLargeMemory() {
        int doc = call("doc.open", p("path", "next/tests/fixtures/high-address.dig")).getInt("docId");
        JSONObject frame = call("sim.start", p("docId", doc));
        assertTrue(frame.toString(), frame.getBoolean("running"));
        JSONObject page = call("sim.memory", p("docId", doc, "element", 0, "offset", 131068));
        call("sim.stop", p("docId", doc));
        JSONArray words = page.getJSONArray("words");
        assertEquals(4, words.length());
        assertEquals("12345678", words.getString(1));
        assertEquals("0", words.getString(3));
        assertEquals(131072, page.getInt("size"));
    }

    public void testTerminalOutputReachesInterface() {
        int doc = call("doc.new", p()).getInt("docId");
        JSONObject s = call("doc.insertElement", p("docId", doc, "name", "Terminal", "x", 400, "y", 0));
        JSONArray pins = s.getJSONArray("elements").getJSONObject(0).getJSONArray("pins");
        // one input per terminal pin: D (7 bit), C, en
        for (int i = 0; i < pins.length(); i++) {
            JSONArray pin = pins.getJSONArray(i);
            int x = pin.getInt(0) - 100;
            int y = pin.getInt(1);
            JSONObject attrs = p("Label", pin.getString(3));
            if (i == 0)
                attrs.put("Bits", 7);
            call("doc.insertElement", p("docId", doc, "name", "In", "x", x, "y", y, "attrs", attrs));
            call("doc.insertWires", p("docId", doc, "points", new JSONArray().put(new JSONArray().put(x).put(y)).put(new JSONArray().put(pin.getInt(0)).put(y))));
        }
        JSONObject f = call("sim.start", p("docId", doc));
        assertTrue(f.toString(), f.has("io"));
        call("sim.setValue", p("docId", doc, "element", 1, "value", "65"));
        call("sim.setValue", p("docId", doc, "element", 3, "value", "1"));
        call("sim.setValue", p("docId", doc, "element", 2, "value", "1"));
        JSONObject f2 = call("sim.step", p("docId", doc));
        String io = f2.getJSONArray("io").toString();
        assertTrue(io, io.contains("\"text\":\"A\""));
        call("sim.stop", p("docId", doc));
    }

    public void testTableOutputHistory() {
        int id = call("table.new", p("inputs", 2, "outputs", 2)).getInt("tableId");
        JSONObject table = p("tableId", id);
        call("table.set", p("tableId", id, "row", 0, "output", 0, "value", "1"));
        JSONObject before = call("table.setColumn", p("tableId", id, "output", 1, "value", "x"));
        JSONObject inverted = call("table.modify", p("tableId", id, "action", "invert"));
        assertEquals("0", inverted.getJSONArray("rows").getJSONArray(0).getString(2));
        assertEquals("1", inverted.getJSONArray("rows").getJSONArray(1).getString(2));
        assertEquals("x", inverted.getJSONArray("rows").getJSONArray(1).getString(3));
        JSONObject restored = call("table.undo", table);
        assertTrue(restored.getBoolean("canRedo"));
        for (String key : Arrays.asList("rows", "kmaps", "expressions"))
            assertEquals(before.getJSONArray(key).toString(), restored.getJSONArray(key).toString());
        assertEquals(inverted.getJSONArray("rows").toString(), call("table.redo", table).getJSONArray("rows").toString());
        for (String action : Arrays.asList("x0", "x1", "x", "0", "1")) {
            JSONObject result = call("table.modify", p("tableId", id, "action", action));
            for (int row = 0; row < 4; row++) {
                JSONArray values = result.getJSONArray("rows").getJSONArray(row);
                assertEquals(action.substring(action.length() - 1), values.getString(3));
                assertEquals(action.length() == 1 ? action : row == 0 ? "0" : "1", values.getString(2));
            }
            call("table.undo", table);
        }
    }

    public void testUndoTableStructure() {
        int id = call("table.new", p("inputs", 3, "outputs", 1)).getInt("tableId");
        JSONObject table = p("tableId", id);
        call("table.addOutput", table);
        call("table.rename", p("tableId", id, "column", 4, "name", "Carry"));
        JSONObject before = call("table.set", p("tableId", id, "row", 7, "output", 1, "value", "1"));
        call("table.removeOutput", p("tableId", id, "output", 1));
        call("table.removeInput", table);
        call("table.undo", table);
        JSONObject restored = call("table.undo", table);
        assertEquals(before.getJSONArray("rows").toString(), restored.getJSONArray("rows").toString());
        assertEquals("Carry", restored.getJSONArray("outputs").getString(1));
        assertFalse(call("table.addInput", table).getBoolean("canRedo"));
        assertEquals(8, call("table.undo", table).getJSONArray("rows").length());
    }

    public void testTruthTableEditingAndExpressions() {
        JSONObject t = call("table.new", p("inputs", 2, "outputs", 1));
        int id = t.getInt("tableId");
        assertEquals(4, t.getJSONArray("rows").length());
        t = call("table.set", p("tableId", id, "row", 3, "output", 0, "value", "1"));
        assertEquals("1", t.getJSONArray("rows").getJSONArray(3).getString(2));
        assertTrue(t.getJSONArray("expressions").getJSONObject(0).getString("expr").contains("A"));
        t = call("table.addInput", p("tableId", id));
        assertEquals(8, t.getJSONArray("rows").length());
        t = call("table.rename", p("tableId", id, "column", 3, "name", "Q"));
        assertEquals("Q", t.getJSONArray("outputs").getString(0));
        JSONObject doc = call("table.createCircuit", p("tableId", id, "mode", "nand"));
        assertTrue(doc.getJSONArray("elements").length() > 0);

        JSONObject c = call("expr.createCircuit", p("text", "Y = A B + !C"));
        int countY = 0;
        for (int i = 0; i < c.getJSONArray("elements").length(); i++)
            if ("Y".equals(c.getJSONArray("elements").getJSONObject(i).optString("label")))
                countY++;
        assertEquals("Y is only the output", 1, countY);
    }

    public void testSpecialEditFunctions() {
        int doc = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0));
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 100));
        call("doc.insertElement", p("docId", doc, "name", "Out", "x", 200, "y", 0));
        JSONObject s = call("edit.labelPins", p("docId", doc));
        assertEquals("A", s.getJSONArray("elements").getJSONObject(0).getString("label"));
        assertEquals("Y", s.getJSONArray("elements").getJSONObject(2).getString("label"));
        s = call("edit.prefix", p("docId", doc, "prefix", "x_", "add", true));
        assertEquals("x_B", s.getJSONArray("elements").getJSONObject(1).getString("label"));
        call("edit.prefix", p("docId", doc, "add", false));
        JSONArray names = call("edit.order", p("docId", doc, "kind", "inputs")).getJSONArray("names");
        assertEquals("_A", names.getString(0));
        s = call("edit.setOrder", p("docId", doc, "kind", "inputs", "names", new JSONArray("[\"_B\",\"_A\"]")));
        assertEquals("_B", s.getJSONArray("elements").getJSONObject(0).getString("label"));
        String supply = call("edit.powerSupply", p("docId", doc)).getString("text");
        assertTrue(supply.contains("PowerSupply"));
        call("edit.setPinNumber", p("docId", doc, "element", 0, "pin", "3"));
        s = call("edit.removePinNumbers", p("docId", doc));
        assertTrue(s.getBoolean("canUndo"));
    }

    public void testLedMatrixReachesDisplayPanel() {
        int doc = call("doc.new", p()).getInt("docId");
        JSONObject s = call("doc.insertElement", p("docId", doc, "name", "LedMatrix", "x", 400, "y", 0));
        JSONArray pins = s.getJSONArray("elements").getJSONObject(0).getJSONArray("pins");
        for (int i = 0; i < pins.length(); i++) {
            JSONArray pin = pins.getJSONArray(i);
            int x = pin.getInt(0) - 100;
            int y = pin.getInt(1);
            call("doc.insertElement", p("docId", doc, "name", "In", "x", x, "y", y, "attrs", p("Bits", i == 0 ? 8 : 3)));
            call("doc.insertWires", p("docId", doc, "points", new JSONArray().put(new JSONArray().put(x).put(y)).put(new JSONArray().put(pin.getInt(0)).put(y))));
        }
        JSONObject f = call("sim.start", p("docId", doc));
        assertTrue(f.toString(), f.has("displays"));
        call("sim.setValue", p("docId", doc, "element", 1, "value", "255"));
        JSONObject f2 = call("sim.step", p("docId", doc));
        assertTrue(f2.toString(), f2.has("displays"));
        String d = f2.getJSONArray("displays").toString();
        assertTrue(d, d.contains("\"ff\""));
        call("sim.stop", p("docId", doc));
    }

    public void testZipViewsAndFolderTests() throws Exception {
        File f = findAnyWithTests();
        int doc = call("doc.open", p("path", f.getPath())).getInt("docId");
        File zip = File.createTempFile("next", ".zip");
        call("export.zip", p("docId", doc, "path", zip.getPath(), "name", "a.dig"));
        assertTrue(zip.length() > 100);
        zip.delete();

        call("view.set", p("docId", doc, "index", 3, "scale", 2.0, "x", 10, "y", 20));
        JSONArray views = call("view.get", p("docId", doc)).getJSONArray("views");
        assertEquals(2.0, views.getJSONObject(3).getDouble("scale"), 1e-9);
        assertTrue(views.isNull(4));

        File dir = new File(Resources.getRoot(), "dig/test/vhdl");
        JSONArray files = call("test.folder", p("folder", dir.getPath())).getJSONArray("files");
        assertTrue(files.length() > 0);
    }

    /**
     * A net without wires: the pins of a tunnel and an output touch directly.
     * Nets inside embedded circuits keep no wires either.
     */
    public void testSimErrorOnNetWithoutWires() throws Exception {
        File f = File.createTempFile("next", ".dig");
        Files.writeString(f.toPath(), "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<circuit><version>2</version><attributes/><visualElements>"
                + "<visualElement><elementName>Tunnel</elementName><elementAttributes><entry><string>NetName</string><string>x</string></entry></elementAttributes><pos x=\"0\" y=\"0\"/></visualElement>"
                + "<visualElement><elementName>Out</elementName><elementAttributes><entry><string>Label</string><string>Y</string></entry></elementAttributes><pos x=\"0\" y=\"0\"/></visualElement>"
                + "</visualElements><wires/><measurementOrdering/></circuit>");
        int doc = call("doc.open", p("path", f.getPath())).getInt("docId");
        JSONObject r = call("sim.start", p("docId", doc));
        assertTrue(r.toString(), r.getString("error").contains("x"));
        assertEquals(0, r.getJSONArray("errorWires").length());
        f.delete();
    }

    /** For example text that was typed directly before, and whose answer comes later. */
    public void testNoteConflictsOnlyWithOtherNotes() {
        int doc = call("doc.new", p()).getInt("docId");
        JSONArray none = new JSONArray();
        JSONArray one = new JSONArray().put(p("text", "A", "x", 0, "y", 0));
        call("doc.insertElement", p("docId", doc, "name", "In", "x", 0, "y", 0));
        JSONObject s = call("doc.notes", p("docId", doc, "notes", one, "before", none));
        assertTrue(one.similar(s.getJSONArray("notes")));
        assertTrue(call("doc.notes", p("docId", doc, "notes", none, "before", none)).isNull("value"));
        assertTrue(one.similar(call("doc.snapshot", p("docId", doc)).getJSONArray("notes")));
    }

    public void testNotesFollowSaveAsUndoRevertAndConflictChecks() throws Exception {
        File dir = Files.createTempDirectory("dn-notes").toFile();
        File file = new File(dir, "example.dig");
        int doc = call("doc.open", p("path", findAnyWithTests().getPath())).getInt("docId");
        JSONObject saved = call("doc.save", p("docId", doc, "path", file.getPath()));
        byte[] original = Files.readAllBytes(file.toPath());
        JSONObject request = p("docId", doc);
        JSONObject before = call("test.run", request);
        JSONArray items = new JSONArray();
        assertEquals(0, saved.getJSONArray("notes").length());
        for (int i = 0; i < 32; i++) {
            JSONArray old = new JSONArray(items.toString());
            items.put(p("text", "Ä <signal> " + i, "x", -i, "y", i, "arrow", p("x", 5, "y", 7)));
            saved = call("doc.notes", p("docId", doc, "notes", items, "before", old));
            assertTrue(saved.getBoolean("modified"));
            assertTrue(items.similar(saved.getJSONArray("notes")));
        }
        assertEquals(31, call("doc.undo", request).getJSONArray("notes").length());
        assertTrue(items.similar(call("doc.redo", request).getJSONArray("notes")));
        assertTrue(before.getJSONArray("cases").similar(call("test.run", request).getJSONArray("cases")));
        File copy = new File(dir, "copy.dig");
        call("doc.save", p("docId", doc, "path", copy.getPath()));
        assertTrue(Arrays.equals(original, Files.readAllBytes(file.toPath())));
        assertTrue(items.similar(call("doc.open", p("path", copy.getPath())).getJSONArray("notes")));
        File zip = new File(dir, "copy.zip");
        call("export.zip", p("docId", doc, "path", zip.getPath(), "name", copy.getName()));
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(zip)) {
            String xml = new String(z.getInputStream(z.getEntry(copy.getName())).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(xml.contains("DigitalNextNotes"));
        }
        call("doc.notes", p("docId", doc, "notes", new JSONArray(), "before", items));
        call("doc.save", p("docId", doc, "path", copy.getPath()));
        assertTrue(Arrays.equals(original, Files.readAllBytes(copy.toPath())));
        call("doc.undo", request);
        assertEquals(0, call("doc.revert", request).getJSONArray("notes").length());
        Files.writeString(copy.toPath(), "external change");
        assertTrue(call("doc.save", p("docId", doc, "path", copy.getPath(), "ifUnchanged", true)).getBoolean("conflict"));
        assertEquals("external change", Files.readString(copy.toPath()));
    }

    public void testStateMachine() throws Exception {
        JSONObject f = call("fsm.new", p());
        int id = f.getInt("fsmId");
        call("fsm.edit", p("fsmId", id, "op", "addState", "x", 0, "y", 0));
        f = call("fsm.edit", p("fsmId", id, "op", "addState", "x", 300, "y", 0));
        assertEquals(2, f.getJSONArray("states").length());
        assertTrue(f.getJSONArray("states").getJSONObject(0).getBoolean("initial"));
        call("fsm.edit", p("fsmId", id, "op", "addTransition", "from", 0, "to", 1, "condition", "A"));
        f = call("fsm.edit", p("fsmId", id, "op", "addTransition", "from", 1, "to", 0, "condition", "!A"));
        assertEquals(2, f.getJSONArray("transitions").length());
        f = call("fsm.edit", p("fsmId", id, "op", "updateState", "index", 1, "values", "Y=1"));
        assertEquals("Y=1", f.getJSONArray("states").getJSONObject(1).getString("values"));
        assertEquals("Y=1", call("fsm.describe", p("fsmId", id)).getJSONArray("states").getJSONObject(1).getString("values"));
        f = call("fsm.undo", p("fsmId", id));
        assertEquals("", f.getJSONArray("states").getJSONObject(1).getString("values"));
        call("fsm.redo", p("fsmId", id));
        JSONObject table = call("fsm.table", p("fsmId", id));
        assertTrue(table.getJSONArray("outputs").toString().contains("Y"));
        File file = File.createTempFile("next", ".fsm");
        f = call("fsm.save", p("fsmId", id, "path", file.getPath()));
        assertFalse(f.getBoolean("modified"));
        // an edit marks the machine as changed; undo back to the saved state makes it clean again
        f = call("fsm.edit", p("fsmId", id, "op", "updateState", "index", 1, "values", "Y=0"));
        assertTrue(f.getBoolean("modified"));
        f = call("fsm.undo", p("fsmId", id));
        assertFalse(f.getBoolean("modified"));
        f = call("fsm.redo", p("fsmId", id));
        assertTrue(f.getBoolean("modified"));
        JSONObject again = call("fsm.open", p("path", file.getPath()));
        assertFalse(again.getBoolean("modified"));
        assertEquals(2, again.getJSONArray("transitions").length());
        file.delete();
    }

    /** Only a new transition goes around a state. The transitions of a file stay where they are. */
    public void testNewTransitionGoesAroundState() throws Exception {
        int id = call("fsm.new", p()).getInt("fsmId");
        for (int x = 0; x <= 600; x += 300)
            call("fsm.edit", p("fsmId", id, "op", "addState", "x", x, "y", 0));
        JSONObject f = call("fsm.edit", p("fsmId", id, "op", "addTransition", "from", 2, "to", 0));
        assertTrue(f.getJSONArray("transitions").getJSONObject(0).getDouble("y") < -80);

        call("fsm.edit", p("fsmId", id, "op", "moveTransition", "index", 0, "x", 300, "y", 0));
        File file = File.createTempFile("dn-place", ".fsm");
        call("fsm.save", p("fsmId", id, "path", file.getPath()));
        int opened = call("fsm.open", p("path", file.getPath())).getInt("fsmId");
        f = call("fsm.edit", p("fsmId", opened, "op", "addTransition", "from", 0, "to", 1));
        assertEquals(0, f.getJSONArray("transitions").getJSONObject(0).getDouble("y"), 0.01);
        assertEquals(0, f.getJSONArray("transitions").getJSONObject(1).getDouble("y"), 0.01);
        file.delete();
    }

    private static File findAnyWithTests() throws Exception {
        File dir = new File(Resources.getRoot(), "dig/test");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".dig"));
        assertNotNull(files);
        // The directory order differs between systems; sort it so every run uses the same file.
        Arrays.sort(files);
        for (File f : files) {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            // A file with a data file path from another computer cannot be exported as a zip.
            if (text.contains("<elementName>Testcase</elementName>") && !text.contains("<elementName>" + "Clock")
                    && !text.contains("lastDataFile"))
                return f;
        }
        fail("no test file found");
        return null;
    }

    public void testNoIdIsUsedTwiceAfterARestart() {
        List<Integer> ids = new ArrayList<>();
        for (int firstId : new int[]{1, 1000001}) {
            sidecar = new Sidecar(new Protocol(new PrintStream(out, true)), firstId);
            ids.add(call("doc.new", p()).getInt("docId"));
            ids.add(call("fsm.new", p()).getInt("fsmId"));
            ids.add(call("table.new", p()).getInt("tableId"));
        }
        assertEquals("" + ids, 6, new HashSet<>(ids).size());
    }

    /** The parameters that the interface sends for a tab after a crash. */
    private JSONObject lost(JSONObject shown, String id) {
        JSONObject o = p(id, shown.getInt(id), "file", shown.get("file"), "fileHash", shown.getInt("fileHash"),
                "version", shown.getInt("version"), "label", "Unsaved");
        return shown.has("unsaved") ? o.put("unsaved", shown.getString("unsaved")) : o;
    }

    private void crash() {
        sidecar = new Sidecar(new Protocol(new PrintStream(out, true)), 1000001);
    }

    public void testRestoreCircuitAfterCrash() throws Exception {
        File file = new File(Files.createTempDirectory("dn-crash").toFile(), "a.dig");
        int doc = gateCircuit("And");
        JSONObject target = p("docId", doc);
        JSONArray rows = call("analyse.run", target).getJSONArray("rows");
        JSONObject untitled = call("doc.snapshot", target);
        crash();
        JSONObject restored = call("doc.restore", lost(untitled, "docId"));
        assertTrue(restored.getBoolean("modified"));
        assertTrue(restored.getInt("version") > untitled.getInt("version"));
        assertTrue(rows.similar(call("analyse.run", target).getJSONArray("rows")));

        String saved = call("doc.save", p("docId", doc, "path", file.getPath())).getString("file");
        assertEquals(file.getPath(), saved);
        JSONObject edited = call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Label", "Changed")));
        crash();
        call("doc.restore", lost(edited, "docId"));
        // The interface can still send a request with the version from before the crash.
        call("doc.setAttrs", p("docId", doc, "version", edited.getInt("version"), "element", 1, "values", p("Label", "Next")));
        assertEquals("Changed", attr(doc, "Label"));
        assertFalse(call("doc.save", p("docId", doc, "path", file.getPath(), "ifUnchanged", true)).optBoolean("conflict"));
        assertTrue(Files.readString(file.toPath()).contains("Changed"));
        call("doc.undo", target);
        assertFalse(call("doc.undo", target).getBoolean("canUndo"));
        assertEquals("A", attr(doc, "Label"));
    }

    /** Loading joins the wires again. A wire number from before the crash could mean another wire. */
    public void testRestoreRefusesOldWireNumbers() throws Exception {
        String file = new File("src/main/dig/combinatorial/FullSubNaive.dig").getPath();
        int doc = call("doc.open", p("path", file)).getInt("docId");
        JSONArray parts = call("doc.snapshot", p("docId", doc)).getJSONArray("elements");
        JSONArray all = new JSONArray();
        for (int i = 0; i < parts.length(); i++)
            all.put(i);
        JSONObject moved = call("doc.move", p("docId", doc, "elements", all, "dx", 20, "dy", 0));
        crash();
        JSONObject restored = call("doc.restore", lost(moved, "docId"));
        int count = restored.getJSONArray("wires").length();
        int other = 0;
        for (int i = 0; i < count; i++) {
            if (!wires(moved, i).equals(wires(restored, i)))
                other++;
            assertTrue(call("doc.delete", p("docId", doc, "version", moved.getInt("version"),
                    "wires", new JSONArray().put(i))).optBoolean("outdated"));
        }
        assertTrue("the test needs wires with other numbers", other > 0);
        // The numbers of the parts and the new numbers of the wires are valid.
        call("doc.setAttrs", p("docId", doc, "version", moved.getInt("version"), "element", 0, "values", p("Label", "Next")));
        JSONObject cut = call("doc.delete", p("docId", doc, "version", restored.getInt("version"), "wires", new JSONArray().put(0)));
        assertFalse(cut.optBoolean("outdated"));
    }

    /** Another program changed the file around the crash. Neither version may be lost without a question. */
    public void testRestoreKeepsExternalChanges() throws Exception {
        File file = new File(Files.createTempDirectory("dn-crash").toFile(), "a.dig");
        int doc = gateCircuit("And");
        call("doc.save", p("docId", doc, "path", file.getPath()));
        String first = Files.readString(file.toPath());
        JSONObject edited = call("doc.setAttrs", p("docId", doc, "element", 0, "values", p("Label", "Changed")));
        for (String content : new String[]{first + " ", "broken", null}) {
            if (content == null)
                assertTrue(file.delete());
            else
                Files.writeString(file.toPath(), content);
            crash();
            assertTrue(call("doc.restore", lost(edited, "docId")).getBoolean("modified"));
            assertTrue(call("doc.save", p("docId", doc, "path", file.getPath(), "ifUnchanged", true)).optBoolean("conflict"));
            assertEquals(content, file.exists() ? Files.readString(file.toPath()) : null);
            assertEquals("Changed", attr(doc, "Label"));
        }
        JSONObject clean = call("doc.save", p("docId", doc, "path", file.getPath()));
        Files.writeString(file.toPath(), first);
        crash();
        call("doc.restore", lost(clean, "docId"));
        assertEquals("A", attr(doc, "Label"));
        assertTrue(call("doc.delete", p("docId", doc, "version", clean.getInt("version"), "elements", new JSONArray("[0]"))).getBoolean("outdated"));
    }

    public void testRestoreStateMachineAndTableAfterCrash() throws Exception {
        File file = new File(Files.createTempDirectory("dn-crash").toFile(), "a.fsm");
        int fsm = call("fsm.new", p()).getInt("fsmId");
        JSONObject one = call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 0, "y", 0));
        crash();
        assertTrue(call("fsm.restore", lost(one, "fsmId")).getBoolean("modified"));
        call("fsm.save", p("fsmId", fsm, "path", file.getPath()));
        JSONObject two = call("fsm.edit", p("fsmId", fsm, "op", "addState", "x", 100, "y", 0));
        crash();
        JSONObject restored = call("fsm.restore", lost(two, "fsmId"));
        assertTrue(two.getJSONArray("states").similar(restored.getJSONArray("states")));
        assertFalse(call("fsm.save", p("fsmId", fsm, "path", file.getPath(), "ifUnchanged", true)).optBoolean("conflict"));

        int table = call("table.new", p("inputs", 2, "outputs", 2)).getInt("tableId");
        call("table.rename", p("tableId", table, "column", 0, "name", "In"));
        call("table.set", p("tableId", table, "row", 1, "output", 1, "value", "x"));
        JSONObject shown = call("table.set", p("tableId", table, "row", 3, "output", 0, "value", "1"));
        crash();
        assertTrue(shown.getBoolean("canUndo"));
        JSONObject recovered = call("table.restore", shown);
        assertFalse(recovered.getBoolean("canUndo"));
        assertFalse(recovered.getBoolean("canRedo"));
        assertTrue(shown.put("canUndo", false).similar(recovered));
    }

    /** The ZIP file has the circuit as the user sees it, and never an old subcircuit without a message. */
    public void testZipHasUnsavedChanges() throws Exception {
        File dir = Files.createTempDirectory("dn-zip").toFile();
        int child = call("doc.new", p()).getInt("docId");
        call("doc.insertElement", p("docId", child, "name", "In", "x", 0, "y", 0, "attrs", p("Label", "Old")));
        save(child, dir, "child.dig");
        int parent = parentOf(dir, "child.dig", "parent.dig");
        call("doc.insertElement", p("docId", parent, "name", "In", "x", 0, "y", 200, "attrs", p("Label", "Unsaved")));
        call("doc.notes", p("docId", parent, "before", new JSONArray(), "notes", new JSONArray().put(p("text", "Remark", "x", 0, "y", -40))));

        File zip = new File(dir, "a.zip");
        JSONObject export = p("docId", parent, "path", zip.getPath(), "name", "parent.dig");
        assertTrue(call("export.zip", export).getJSONArray("unsaved").isEmpty());
        try (ZipFile z = new ZipFile(zip)) {
            assertEquals(3, z.size());
            Circuit exported = Circuit.loadCircuit(z.getInputStream(z.getEntry("parent.dig")), null);
            assertEquals("Unsaved", exported.getElements().get(1).getElementAttributes().getLabel());
            assertTrue(new String(z.getInputStream(z.getEntry("parent.dig")).readAllBytes(), StandardCharsets.UTF_8).contains("Remark"));
            assertEquals("Main-Circuit: parent.dig\n", new String(z.getInputStream(z.getEntry("MANIFEST.TXT")).readAllBytes(), StandardCharsets.UTF_8));
        }
        assertTrue(zip.delete());

        call("doc.setAttrs", p("docId", child, "element", 0, "values", p("Label", "New")));
        assertEquals("child.dig", call("export.zip", export).getJSONArray("unsaved").getString(0));
        assertFalse(zip.exists());
        save(child, dir, "child.dig");
        assertTrue(call("export.zip", export).getJSONArray("unsaved").isEmpty());

        int untitled = gateCircuit("Or");
        call("export.zip", p("docId", untitled, "path", zip.getPath(), "name", "a.dig"));
        try (ZipFile z = new ZipFile(zip)) {
            assertEquals(4, Circuit.loadCircuit(z.getInputStream(z.getEntry("a.dig")), null).getElements().size());
        }
    }
}
