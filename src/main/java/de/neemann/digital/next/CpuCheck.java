/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Node;
import de.neemann.digital.core.element.Key;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.library.ElementNotFoundException;
import de.neemann.digital.draw.library.LibraryInterface;
import de.neemann.digital.draw.model.ModelEntry;
import de.neemann.digital.next.cpu.CpuComparison;
import de.neemann.digital.next.cpu.CpuParts;
import de.neemann.digital.next.cpu.CpuProblem;
import de.neemann.digital.next.cpu.CpuTrace;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The requests that compare a RISC-V CPU in the open circuit with a correct one, see {@link CpuComparison}.
 */
final class CpuCheck {
    /** The parts that the user chose, role to part. Parts that the app found by itself are not stored. */
    private static final Key<String> PARTS = new Key<>("DigitalNextCpu", "");
    private static final String[] PROGRAMS = {"arithmetic", "memory", "branches", "loop", "functions"};
    /** Instructions to show before the wrong one. */
    private static final int CONTEXT = 4;

    private CpuCheck() {
    }

    static void register(Sidecar sidecar, Map<String, Sidecar.Handler> handlers) {
        handlers.put("cpu.parts", p -> parts(sidecar.doc(p)));
        handlers.put("cpu.choose", p -> {
            DocumentSession doc = sidecar.editable(p);
            JSONObject stored = stored(doc.getCircuit());
            stored.put(p.getString("role"), p.getString("part"));
            doc.setText(PARTS, stored.toString());
            return sidecar.snapshot(doc);
        });
        handlers.put("cpu.compare", p -> compare(sidecar.doc(p), p));
        handlers.put("cpu.source", p -> {
            try (InputStream in = resource(p.getString("program"), ".S")) {
                return new JSONObject().put("text", new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        });
    }

    private static JSONObject stored(Circuit circuit) {
        try {
            return new JSONObject(circuit.getAttributes().get(PARTS));
        } catch (JSONException e) {
            return new JSONObject(); // empty or damaged: guess
        }
    }

    private static Map<CpuParts.Role, String> ids(JSONObject choice) {
        EnumMap<CpuParts.Role, String> ids = new EnumMap<>(CpuParts.Role.class);
        for (CpuParts.Role r : CpuParts.Role.values())
            if (choice.opt(name(r)) instanceof String)
                ids.put(r, choice.getString(name(r)));
        return ids;
    }

    private static String name(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static JSONObject parts(DocumentSession doc) throws Exception {
        CpuParts parts = CpuParts.create(doc.getCircuit(), doc.getLibrary());
        try {
            parts.choose(ids(stored(doc.getCircuit())));
            JSONObject roles = new JSONObject();
            for (CpuParts.Role r : CpuParts.Role.values()) {
                JSONArray options = new JSONArray();
                for (CpuParts.Part p : parts.getCandidates(r))
                    options.put(new JSONObject().put("id", p.getId()).put("name", p.getName()).put("place", p.getPlace()));
                roles.put(name(r), new JSONObject().put("options", options).put("chosen", chosen(parts, r)));
            }
            return new JSONObject().put("roles", roles).put("programs", new JSONArray(PROGRAMS)).put("revision", doc.getRevision());
        } finally {
            parts.getModel().close();
        }
    }

    private static String chosen(CpuParts parts, CpuParts.Role role) {
        CpuParts.Part p = parts.getChosen(role);
        return p == null ? "" : p.getId();
    }

    /** "program" is one of the programs of the app, "path" a trace file. */
    private static CpuTrace trace(JSONObject p) throws IOException, CpuProblem {
        Reader reader = p.has("path")
                ? Files.newBufferedReader(new File(p.getString("path")).toPath(), StandardCharsets.UTF_8)
                : new InputStreamReader(resource(p.getString("program"), ".trace"), StandardCharsets.UTF_8);
        try {
            return new CpuTrace(reader);
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new CpuProblem("noTrace");
        }
    }

    private static InputStream resource(String program, String type) {
        for (String known : PROGRAMS)
            if (known.equals(program))
                return CpuCheck.class.getResourceAsStream("/riscv/" + program + type);
        throw new IllegalArgumentException("unknown program " + program);
    }

    private static JSONObject compare(DocumentSession doc, JSONObject p) throws Exception {
        CpuParts parts = CpuParts.create(doc.getCircuit(), doc.getLibrary());
        try {
            CpuTrace trace = trace(p);
            parts.choose(ids(stored(doc.getCircuit())));
            JSONObject o = describe(new CpuComparison(parts, trace).run(), trace.getSteps())
                    .put("wholeProgram", trace.endsInLoop());
            JSONObject used = new JSONObject();
            for (CpuParts.Role r : CpuParts.Role.values())
                used.put(name(r), chosen(parts, r));
            return o.put("parts", used).put("revision", doc.getRevision());
        } catch (CpuProblem e) {
            return new JSONObject().put("problem", e.getCode()).put("args", new JSONArray(e.getArgs())).put("revision", doc.getRevision());
        } finally {
            parts.getModel().close();
        }
    }

    private static JSONObject describe(CpuComparison.Result r, List<CpuTrace.Step> steps) {
        JSONObject o = new JSONObject()
                .put("kind", name(r.getKind()))
                .put("steps", steps.size())
                .put("pipeline", r.isPipeline())
                .put("pcAhead", r.isPcAhead())
                .put("memoryCompared", r.isMemoryCompared());
        if (r.getKind() == CpuComparison.Kind.EQUAL)
            return o;
        o.put("place", r.getPlace()).put("expected", r.getExpected()).put("actual", r.getActual()).put("halfCycles", r.getHalfCycles()).put("missing", r.isMissing());
        if (r.getOtherPlace() >= 0)
            o.put("other", new JSONObject().put("place", r.getOtherPlace()).put("value", r.getOtherValue()));
        if (r.getZeroStep() >= 0)
            o.put("zero", instruction(r.getZeroStep(), steps.get(r.getZeroStep())).put("stored", r.getZeroValue()));
        JSONArray context = new JSONArray();
        for (int i = Math.max(0, r.getStep() - CONTEXT); i <= r.getStep(); i++)
            context.put(instruction(i, steps.get(i)));
        return o.put("context", context);
    }

    private static JSONObject instruction(int index, CpuTrace.Step s) {
        JSONObject o = new JSONObject().put("number", index + 1).put("address", s.getAddress()).put("text", s.getText());
        if (s.getRegister() > 0)
            o.put("register", s.getRegister()).put("value", s.getValue());
        if (s.getStoreSize() > 0)
            o.put("store", s.getStoreAddress()).put("size", s.getStoreSize()).put("value", s.getStoreValue());
        return o;
    }

    /**
     * Tells where the first difference is
     *
     * @param cpu     the difference as the comparison describes it
     * @param parts   the parts of the running model
     * @param all     all elements of the running model
     * @param circuit the circuit on the screen
     * @param library the library
     * @return the numbers of the elements on the screen and what they are. No elements: the place is not known.
     * @throws ElementNotFoundException ElementNotFoundException
     */
    static JSONObject place(JSONObject cpu, CpuParts parts, Iterable<ModelEntry> all, Circuit circuit, LibraryInterface library) throws ElementNotFoundException {
        CpuComparison.Kind kind = CpuComparison.Kind.valueOf(cpu.getString("kind").toUpperCase(Locale.ROOT));
        List<ModelEntry> found = parts.holding(kind, cpu.getLong("place"), cpu.getLong("expected") ^ cpu.getLong("actual"));
        JSONArray elements = new JSONArray();
        JSONArray labels = new JSONArray();
        for (ModelEntry e : found) {
            int index = indexOf(circuit, e.getContainingVisualElement());
            if (index < 0)
                return new JSONObject().put("elements", new JSONArray());
            if (!elements.toList().contains(index))
                elements.put(index);
            if (!label(e.getVisualElement()).isEmpty())
                labels.put(label(e.getVisualElement()));
        }
        JSONObject o = new JSONObject().put("elements", elements).put("labels", labels);
        if (found.isEmpty())
            return o;
        ModelEntry first = found.get(0);
        VisualElement part = first.getVisualElement();
        VisualElement outer = first.getContainingVisualElement();
        o.put("type", library.getElementType(part.getElementName(), part.getElementAttributes()).getTranslatedName());
        if (outer != part) {
            o.put("inside", label(outer).isEmpty() ? outer.getElementName() : label(outer));
            // The part can be deeper than one level. The file is the one that contains it.
            if (first.getElement() instanceof Node && ((Node) first.getElement()).getOrigin() != null)
                o.put("file", ((Node) first.getElement()).getOrigin().getName());
        }
        int same = 0;
        for (ModelEntry e : all)
            if ((outer == part ? e.getContainingVisualElement() == e.getVisualElement() : e.getContainingVisualElement() == outer)
                    && e.getVisualElement().getElementName().equals(part.getElementName())
                    && label(e.getVisualElement()).equals(label(part)))
                same++;
        return o.put("same", same);
    }

    private static int indexOf(Circuit circuit, VisualElement element) {
        for (int i = 0; i < circuit.getElements().size(); i++)
            if (circuit.getElements().get(i) == element)
                return i;
        return -1;
    }

    private static String label(VisualElement element) {
        return element.getElementAttributes().getLabel().trim();
    }

    /**
     * Loads the program of a comparison into a model that does not run yet
     *
     * @param cpu   program or path, and the parts that the comparison used
     * @param parts the parts of the model
     * @return the parts
     * @throws IOException IOException
     * @throws CpuProblem  CpuProblem
     */
    static CpuParts prepare(JSONObject cpu, CpuParts parts) throws IOException, CpuProblem {
        parts.choose(ids(cpu.getJSONObject("parts")));
        parts.load(trace(cpu));
        return parts;
    }
}
