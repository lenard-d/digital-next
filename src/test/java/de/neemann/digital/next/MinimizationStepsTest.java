/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.analyse.TruthTable;
import junit.framework.TestCase;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * The minimization table against two examples calculated by hand, and against a slow search
 * that shares no code with Digital's minimizer.
 */
public class MinimizationStepsTest extends TestCase {

    /** Ones at 4, 8, 10, 11, 12, 15, don't care at 9 and 14. Two essential terms, then a free choice for 8. */
    public void testExampleWithDontCares() throws Exception {
        JSONObject r = MinimizationSteps.describe(table("000010001x1110x1", 4, true), 0);

        assertEquals(3, r.getJSONArray("rounds").length());
        assertEquals(List.of("0100 [4] []", "1000 [8] []", "1001 [] [9]", "1010 [10] []", "1100 [12] []",
                "1011 [11] []", "1110 [] [14]", "1111 [15] []"), terms(r.getJSONArray("rounds").getJSONArray(0)));
        assertEquals(Set.of("-100 [4,12] []", "100- [8] [9]", "10-0 [8,10] []", "1-00 [8,12] []", "10-1 [11] [9]",
                "101- [10,11] []", "1-10 [10] [14]", "11-0 [12] [14]", "1-11 [11,15] []", "111- [15] [14]"),
                new HashSet<>(terms(r.getJSONArray("rounds").getJSONArray(1))));

        assertEquals(List.of("-100 [4,12] []", "10-- [8,10,11] [9]", "1--0 [8,10,12] [14]", "1-1- [10,11,15] [14]"),
                terms(r.getJSONArray("primes")));
        assertEquals("[true,false,false,true]", essential(r));
        assertEquals(Set.of("[0,1,3]", "[0,2,3]"), chosen(r));
    }

    /** Ones at 0, 1, 2, 5, 6, 7: six terms in a ring, none is essential, and every second one is a solution. */
    public void testRingWithoutEssentialTerm() throws Exception {
        JSONObject r = MinimizationSteps.describe(table("11100111", 3, false), 0);
        assertEquals(List.of("00- [0,1] []", "0-0 [0,2] []", "-01 [1,5] []", "-10 [2,6] []", "1-1 [5,7] []", "11- [6,7] []"),
                terms(r.getJSONArray("primes")));
        assertEquals("[false,false,false,false,false,false]", essential(r));
        assertEquals(Set.of("[0,3,4]", "[1,2,5]"), chosen(r));
    }

    public void testConstants() throws Exception {
        assertEquals("0", MinimizationSteps.describe(table("0000", 2, false), 0).getString("constant"));
        assertEquals("0", MinimizationSteps.describe(table("0xxx", 2, false), 0).getString("constant"));
        assertEquals("1", MinimizationSteps.describe(table("1x11", 2, false), 0).getString("constant"));
    }

    public void testTooManyInputs() throws Exception {
        try {
            MinimizationSteps.describe(table("0".repeat(32), 5, false), 0);
            fail();
        } catch (IllegalArgumentException e) {
            // expected
        }
    }

    /** All functions of up to three inputs, and random functions of four, with and without x. */
    public void testAgainstSearch() throws Exception {
        Random random = new Random(7);
        for (int inputs = 1; inputs <= 4; inputs++) {
            int rows = 1 << inputs;
            int all = (int) Math.pow(3, rows);
            for (int n = 0; n < Math.min(all, inputs == 4 ? 2000 : 6561); n++) {
                StringBuilder f = new StringBuilder();
                for (int i = 0, rest = n; i < rows; i++, rest /= 3)
                    f.append("01x".charAt(inputs == 4 ? random.nextInt(2 + n % 2) : rest % 3));
                check(f.toString(), inputs);
            }
        }
    }

    private static void check(String f, int inputs) throws Exception {
        TruthTable tt = table(f, inputs, false);
        JSONObject r = MinimizationSteps.describe(tt, 0);
        JSONArray expressions = Features.describeTable(tt).getJSONArray("expressions");
        if (r.has("constant")) {
            assertEquals(f, r.getString("constant"), expressions.getJSONObject(0).getString("expr"));
            assertFalse(f, f.contains(r.getString("constant").equals("1") ? "0" : "1"));
            return;
        }

        // The largest terms without a 0 that contain a 1, found by trying all terms.
        ArrayList<String> terms = new ArrayList<>();
        for (String t : allTerms(inputs))
            if (rows(t, f, '0') == 0)
                terms.add(t);
        Set<String> expected = new HashSet<>();
        for (String t : terms)
            if (rows(t, f, '1') != 0 && terms.stream().noneMatch(o -> !o.equals(t) && (all(t) & ~all(o)) == 0))
                expected.add(t);

        JSONArray primes = r.getJSONArray("primes");
        ArrayList<String> found = new ArrayList<>();
        for (int i = 0; i < primes.length(); i++)
            found.add(primes.getJSONObject(i).getString("pattern"));
        assertEquals(f, expected, new HashSet<>(found));
        assertEquals(f, expected.size(), found.size());

        // The rounds contain every term without a 0, and only a term that is part of a larger one is ticked.
        Set<String> inRounds = new HashSet<>();
        for (Object round : r.getJSONArray("rounds"))
            for (Object o : (JSONArray) round) {
                JSONObject t = (JSONObject) o;
                String pattern = t.getString("pattern");
                assertTrue(f, inRounds.add(pattern));
                assertEquals(f + " " + pattern, terms.stream().anyMatch(x -> !x.equals(pattern) && (all(pattern) & ~all(x)) == 0),
                        t.getBoolean("combined"));
                assertEquals(f + " " + pattern, found.indexOf(pattern), t.optInt("prime", -1));
            }
        assertEquals(f, new HashSet<>(terms), inRounds);

        // Without an essential term the other ones cannot cover the function.
        long ones = rows("-".repeat(inputs), f, '1');
        for (int i = 0; i < found.size(); i++) {
            long others = 0;
            for (String o : found)
                if (!o.equals(found.get(i)))
                    others |= all(o);
            assertEquals(f, (ones & ~others) != 0, primes.getJSONObject(i).getBoolean("essential"));
        }

        // The solutions are exactly the smallest sets of terms, and the first one is the expression of the app.
        Set<Integer> smallest = new HashSet<>();
        int best = Integer.MAX_VALUE;
        for (int set = 1; set < 1 << found.size(); set++)
            if ((ones & ~covered(found, set)) == 0 && cost(found, set) <= best) {
                if (cost(found, set) < best)
                    smallest.clear();
                best = cost(found, set);
                smallest.add(set);
            }
        Set<Integer> solutions = new HashSet<>();
        for (Object s : r.getJSONArray("solutions")) {
            int set = 0;
            for (Object p : ((JSONObject) s).getJSONArray("primes"))
                set |= 1 << (Integer) p;
            assertTrue(f, solutions.add(set));
        }
        assertEquals(f, smallest, solutions);
        assertEquals(f, expressions.getJSONObject(0).getString("expr"),
                r.getJSONArray("solutions").getJSONObject(0).getString("expr"));
    }

    /** First the number of terms, then the inputs of their gates. */
    private static int cost(List<String> primes, int set) {
        int cost = 0;
        for (int i = 0; i < primes.size(); i++)
            if ((set >> i & 1) == 1) {
                int literals = (int) primes.get(i).chars().filter(c -> c != '-').count();
                cost += 1000 + (literals > 1 ? literals + 1 : 1);
            }
        return cost;
    }

    private static long covered(List<String> primes, int set) {
        long rows = 0;
        for (int i = 0; i < primes.size(); i++)
            if ((set >> i & 1) == 1)
                rows |= all(primes.get(i));
        return rows;
    }

    private static List<String> allTerms(int inputs) {
        List<String> terms = List.of("");
        for (int i = 0; i < inputs; i++) {
            ArrayList<String> longer = new ArrayList<>();
            for (String t : terms)
                longer.addAll(Arrays.asList(t + "0", t + "1", t + "-"));
            terms = longer;
        }
        return terms;
    }

    private static long all(String term) {
        return rows(term, null, ' ');
    }

    /** The rows of a term as bits; with a function only the rows with the given value. */
    private static long rows(String term, String f, char value) {
        long rows = 0;
        for (int row = 0; row < 1 << term.length(); row++) {
            String bits = Integer.toBinaryString(row | 1 << term.length()).substring(1);
            if (bits.matches(term.replace('-', '.')) && (f == null || f.charAt(row) == value))
                rows |= 1L << row;
        }
        return rows;
    }

    private static TruthTable table(String f, int inputs, boolean secondOutput) {
        assertEquals(1 << inputs, f.length());
        TruthTable tt = new TruthTable();
        for (int i = 0; i < inputs; i++)
            tt.addVariable();
        tt.addResult();
        if (secondOutput)
            tt.addResult();
        for (int row = 0; row < f.length(); row++)
            tt.setValue(row, inputs, "01x".indexOf(f.charAt(row)));
        return tt;
    }

    private static List<String> terms(JSONArray list) {
        ArrayList<String> result = new ArrayList<>();
        for (Object o : list) {
            JSONObject t = (JSONObject) o;
            result.add(t.getString("pattern") + " " + t.getJSONArray("minterms") + " " + t.getJSONArray("dontCares"));
        }
        return result;
    }

    private static String essential(JSONObject r) {
        JSONArray result = new JSONArray();
        for (Object p : r.getJSONArray("primes"))
            result.put(((JSONObject) p).getBoolean("essential"));
        return result.toString();
    }

    private static Set<String> chosen(JSONObject r) {
        Set<String> result = new HashSet<>();
        for (Object s : r.getJSONArray("solutions"))
            result.add(((JSONObject) s).getJSONArray("primes").toString());
        return result;
    }
}
