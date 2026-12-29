/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.integration.Resources;
import de.neemann.digital.lang.Lang;
import junit.framework.TestCase;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Creates circuits from typed equations and compares their truth tables with values that are
 * calculated here, without Digital's parser.
 */
public class EquationsTest extends TestCase {
    private ByteArrayOutputStream out;
    private Sidecar sidecar;
    private long id;

    /** Inputs and outputs that are 1. */
    private interface Row extends Predicate<String> {
    }

    @Override
    protected void setUp() {
        out = new ByteArrayOutputStream();
        sidecar = new Sidecar(new Protocol(new PrintStream(out, true)));
    }

    private JSONObject send(String method, Object... kv) {
        out.reset();
        JSONObject params = new JSONObject();
        for (int i = 0; i < kv.length; i += 2)
            params.put((String) kv[i], kv[i + 1]);
        long reqId = ++id;
        sidecar.handle(new JSONObject().put("id", reqId).put("method", method).put("params", params).toString());
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            JSONObject o = new JSONObject(line);
            if (o.optLong("id", -1) == reqId)
                return o;
        }
        throw new AssertionError("no response for " + method);
    }

    private JSONObject call(String method, Object... kv) {
        JSONObject o = send(method, kv);
        assertFalse(Arrays.toString(kv) + ": " + o.opt("error"), o.has("error"));
        return o.optJSONObject("result");
    }

    private JSONObject table(String text) {
        int doc = call("expr.createCircuit", "text", text).getInt("docId");
        JSONObject table = call("analyse.run", "docId", doc);
        call("doc.close", "docId", doc);
        return table;
    }

    private static void checkNames(String text, String expected, JSONArray names) {
        List<Object> found = names.toList();
        found.sort(null);
        assertEquals(text, expected, String.join(" ", found.toArray(new String[0])));
    }

    private static void check(String text, JSONObject table, String inputs, Map<String, Predicate<Row>> expected) {
        checkNames(text, inputs, table.getJSONArray("inputs"));
        checkNames(text, String.join(" ", expected.keySet()), table.getJSONArray("outputs"));
        List<Object> names = table.getJSONArray("inputs").toList();
        int in = names.size();
        names.addAll(table.getJSONArray("outputs").toList());
        assertEquals(text, 1 << in, table.getJSONArray("rows").length());
        for (Object r : table.getJSONArray("rows")) {
            JSONArray row = (JSONArray) r;
            for (int c = in; c < names.size(); c++)
                assertEquals(text + ", " + names.get(c) + " in row " + row,
                        expected.get(names.get(c)).test(n -> row.getString(names.indexOf(n)).equals("1")) ? "1" : "0", row.getString(c));
        }
    }

    private void check(String text, String inputs, Map<String, Predicate<Row>> expected) {
        check(text, table(text), inputs, expected);
    }

    private void check(String text, String inputs, String output, Predicate<Row> expected) {
        check(text, inputs, new TreeMap<>(Map.of(output, expected)));
    }

    private void checkError(String text, String key, Object... args) {
        JSONObject o = send("expr.createCircuit", "text", text);
        assertTrue(text + " creates a circuit", o.has("error"));
        assertEquals(text, Lang.get(key, args), o.getJSONObject("error").getString("message"));
    }

    public void testNameOfOutput() {
        Predicate<Row> f = r -> r.test("A") && r.test("B") || !r.test("C");
        for (String text : new String[]{"Y = A B + !C", "Y=A B+!C", "  Y  =  A B + !C ", "Y\t=\nA*B + ~C", "let Y = A B + !C", "A B + !C", "Y = (A B + !C)"})
            check(text, "A B C", "Y", f);
        for (String name : new String[]{"Y1", "Y_1", "Q_neu", "sum", "Y_1a2", "letter"})
            check(name + " = A B + !C", "A B C", name, f);
        check("Y1 = A1 A_2", "A1 A_2", "Y1", r -> r.test("A1") && r.test("A_2"));
        check("Y = A", "A", "Y", r -> r.test("A"));
        // Without a name, the output gets one that is still free.
        check("Y A", "A Y", "Y0", r -> r.test("A") && r.test("Y"));
    }

    public void testSeveralOutputs() {
        Map<String, Predicate<Row>> half = new TreeMap<>(Map.of(
                "S", r -> r.test("A") ^ r.test("B"),
                "C", r -> r.test("A") && r.test("B")));
        for (String text : new String[]{"S = A ^ B, C = A B", "S=A^B;C=A B", "let S = A ^ B, C = A B", "S = A ^ B; let C = A & B"})
            check(text, "A B", half);
        check("A, B", "A B", new TreeMap<>(Map.of("Y0", r -> r.test("A"), "Y1", r -> r.test("B"))));
        check("Y1 = A, B", "A B", new TreeMap<>(Map.of("Y1", r -> r.test("A"), "Y2", r -> r.test("B"))));
    }

    /** An output used in another equation is that output, and not a second input with its name. */
    public void testOutputInAnotherEquation() {
        Map<String, Predicate<Row>> full = new TreeMap<>(Map.of(
                "P", r -> r.test("A") ^ r.test("B"),
                "S", r -> r.test("A") ^ r.test("B") ^ r.test("C"),
                "U", r -> r.test("A") && r.test("B") || r.test("C") && (r.test("A") ^ r.test("B"))));
        for (String text : new String[]{
                "P = A ^ B, S = P ^ C, U = A B + C P",
                "S = P ^ C, U = A B + C P, P = A ^ B",
                "let P = A ^ B, let S = P ^ C, let U = A B + C P"})
            check(text, "A B C", full);
    }

    public void testComparison() {
        Predicate<Row> equal = r -> r.test("A") == r.test("B");
        check("(A = B)", "A B", "Y", equal);
        check("Y = (A = B)", "A B", "Y", equal);
        check("let Y = A = B", "A B", "Y", equal);
        check("A != B", "A B", "Y", r -> r.test("A") != r.test("B"));
        check("Y = A != B", "A B", "Y", r -> r.test("A") != r.test("B"));
        check("Y = C (A = B)", "A B C", "Y", r -> r.test("C") && equal.test(r));
        check("Y = (A = (B = C))", "A B C", "Y", r -> r.test("A") == (r.test("B") == r.test("C")));
    }

    public void testNotClear() {
        // the last one but one is what remains of two pasted lines without a comma
        for (String text : new String[]{"Y = A = B", "Y == A", "A B = C", "!Y = A", "Y' = A", "A + B = Y", "Z_1^n = A", "S = A ^ B C = A B", "(A) = B"})
            checkError(text, "err_comparisonNeedsParentheses");
        checkError("Y = A, Y = B", "err_outputDefinedTwice_N", "Y");
        checkError("Y = Y + A", "err_outputDependsOnItself_N", "Y");
        checkError("Q = !(R + P), P = !(S + Q)", "err_outputDependsOnItself_N", "Q");
        checkError("let U=A let V=B", "err_parserUnexpectedToken_N", "let");
        for (String text : new String[]{"Y =", "= A", "Y = A,", ", Y = A", "let = A", "Y = (A", "Y = A)", "Y_{1} = A", "Ä = B"})
            assertTrue(text, send("expr.createCircuit", "text", text).has("error"));
    }

    private static String read(String path) throws Exception {
        return Files.readString(new File(Resources.getRoot(), "../../../" + path).toPath());
    }

    private static String find(String text, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(text);
        assertTrue(regex, m.find());
        return m.group(1);
    }

    /** Creates a circuit from each example the app shows, read from the place where it is shown. */
    public void testExamplesInTheApp() throws Exception {
        String field = find(read("next/src/renderer/src/analysis/AnalysisView.tsx"), "placeholder=\"([^\"]*=[^\"]*)\"");
        assertEquals("Y = A B + !C", field);
        check(field, "A B C", "Y", r -> r.test("A") && r.test("B") || !r.test("C"));

        // the operators of the line below the field, German and English
        Matcher hint = Pattern.compile("exprHint: '(.*?)'").matcher(read("next/src/shared/i18n.ts"));
        for (int i = 0; i < 2; i++) {
            assertTrue(hint.find());
            assertTrue(hint.group(1), hint.group(1).matches("(UND|AND): (Leerzeichen oder|space or) & .* (ODER|OR): \\+ (oder|or) \\| .* (NICHT|NOT): ! .* XOR: \\^"));
        }
        for (String and : new String[]{" ", " & "})
            check("Y = A" + and + "B", "A B", "Y", r -> r.test("A") && r.test("B"));
        for (String or : new String[]{" + ", " | "})
            check("Y = A" + or + "B", "A B", "Y", r -> r.test("A") || r.test("B"));
        check("Y = !A", "A", "Y", r -> !r.test("A"));
        check("Y = A ^ B", "A B", "Y", r -> r.test("A") ^ r.test("B"));

        for (String lang : new String[]{"de", "en"}) {
            String xml = read("src/main/resources/lang/lang_" + lang + ".xml");
            check(find(xml, "name=\"msg_expressionHelp\">.*?\"(let [^\"]*)\""), "A B", new TreeMap<>(Map.of(
                    "U", r -> r.test("A") || r.test("B"),
                    "V", r -> r.test("A") && r.test("B"))));
            check(find(xml, "name=\"err_comparisonNeedsParentheses\">.*?: (Y = \\(.*?\\))"), "A B", "Y", r -> r.test("A") == r.test("B"));
        }
    }

    /** The conditions and outputs of the state machine have their own rules: "=" compares or sets a value. */
    public void testExamplesOfStateMachine() throws Exception {
        String i18n = read("next/src/shared/i18n.ts");
        Matcher cond = Pattern.compile("fsmConditionHint: '[^:]*: (.*?)\\.").matcher(i18n);
        Matcher outputs = Pattern.compile("fsmOutputsHint: '[^:]*: (.*?)'").matcher(i18n);
        for (int i = 0; i < 2; i++) {
            assertTrue(cond.find() && outputs.find());
            checkCondition(cond.group(1), outputs.group(1), r -> r.test("A") && !r.test("B"));
        }
        checkCondition("A = B", "Y=1, Z=0", r -> r.test("A") == r.test("B"));
        checkCondition("A = 1 & B = 0", "Y=1, Z=0", r -> r.test("A") && !r.test("B"));
    }

    private void checkCondition(String condition, String values, Predicate<Row> expected) {
        int fsm = call("fsm.new").getInt("fsmId");
        call("fsm.edit", "fsmId", fsm, "op", "addState", "x", 0, "y", 0);
        call("fsm.edit", "fsmId", fsm, "op", "addState", "x", 300, "y", 0);
        call("fsm.edit", "fsmId", fsm, "op", "updateState", "index", 0, "values", values);
        call("fsm.edit", "fsmId", fsm, "op", "addTransition", "from", 0, "to", 1, "condition", condition);
        JSONObject table = call("fsm.table", "fsmId", fsm);
        String state = table.getJSONArray("inputs").getString(0);
        check(condition, table, "A B " + state, new TreeMap<>(Map.of(
                table.getJSONArray("outputs").getString(0), r -> r.test(state) || expected.test(r),
                "Y", r -> !r.test(state),
                "Z", r -> false)));
    }

    /** Writes a random expression and calculates it, without Digital's parser. */
    private static final class Generator {
        private final Random random;
        private final StringBuilder text = new StringBuilder();
        private final Map<String, Predicate<Row>> outputs = new TreeMap<>();

        private Generator(long seed) {
            random = new Random(seed);
        }

        private String any(String... s) {
            return s[random.nextInt(s.length)];
        }

        private Predicate<Row> or(int depth) {
            Predicate<Row> a = and(depth);
            while (random.nextInt(5) < 2) {
                String op = any(" + ", "+", " | ", " || ", " ^ ", " ∨ ");
                text.append(op);
                Predicate<Row> l = a, b = and(depth);
                a = op.contains("^") ? r -> l.test(r) ^ b.test(r) : r -> l.test(r) | b.test(r);
            }
            return a;
        }

        private Predicate<Row> and(int depth) {
            Predicate<Row> a = not(depth);
            while (random.nextInt(5) < 2) {
                text.append(any(" ", " ", " & ", " && ", "*", " ∧ "));
                Predicate<Row> l = a, b = not(depth);
                a = r -> l.test(r) & b.test(r);
            }
            return a;
        }

        private Predicate<Row> not(int depth) {
            if (random.nextInt(3) > 0)
                return simple(depth);
            if (random.nextInt(4) == 0) {
                Predicate<Row> a = simple(depth);
                text.append("'");
                return a.negate();
            }
            text.append(any("!", "~", "¬"));
            return simple(depth).negate();
        }

        private Predicate<Row> simple(int depth) {
            if (!outputs.isEmpty() && random.nextInt(6) == 0) {
                String name = any(outputs.keySet().toArray(new String[0]));
                text.append(name);
                return outputs.get(name);
            }
            if (depth == 0 || random.nextInt(3) > 0) {
                String name = any("A", "B", "C", "D1", "E_2");
                text.append(name);
                return r -> r.test(name);
            }
            text.append("(");
            Predicate<Row> a;
            if (random.nextInt(3) == 0) {
                Predicate<Row> l = not(depth - 1);
                boolean equal = random.nextBoolean();
                text.append(equal ? " = " : " != ");
                Predicate<Row> b = not(depth - 1);
                a = r -> l.test(r) == b.test(r) == equal;
            } else
                a = or(depth - 1);
            text.append(")");
            return a;
        }
    }

    public void testRandomEquations() {
        for (int seed = 0; seed < 300; seed++) {
            Generator g = new Generator(seed);
            for (int i = 0; i <= seed % 3; i++) {
                String name = new String[]{"Y", "S_1", "Q2"}[i];
                g.text.append(i == 0 ? "" : g.any(", ", "; ")).append(name).append(g.any(" = ", "="));
                g.outputs.put(name, g.or(3));
            }
            String text = g.text.toString();
            StringBuilder inputs = new StringBuilder();
            for (String name : new String[]{"A", "B", "C", "D1", "E_2"})
                if (text.contains(name))
                    inputs.append(inputs.length() == 0 ? "" : " ").append(name);
            check(text, inputs.toString(), g.outputs);
        }
    }
}
