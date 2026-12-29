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
import java.util.List;

/**
 * The K-maps and expressions that the truth table window shows.
 */
public class TableDescriptionTest extends TestCase {

    /** Y has two solutions. Its map comes once, and Z has its own map. */
    public void testOneMapForEachOutput() {
        JSONArray maps = Features.describeTable(table(3, "11100111", "00000001")).getJSONArray("kmaps");
        assertEquals(2, maps.length());
        assertEquals("Y", maps.getJSONObject(0).getString("output"));
        assertEquals("Z", maps.getJSONObject(1).getString("output"));
        assertEquals(6, ones(maps.getJSONObject(0)));
        assertEquals(1, ones(maps.getJSONObject(1)));
    }

    /** Digital finds three solutions with three terms. One has a term with three inputs and is larger than the others. */
    public void testNoLargerSolution() {
        assertEquals(List.of("Y = (A ∧ D) ∨ (¬B ∧ ¬C) ∨ (¬C ∧ ¬D)", "Y = (A ∧ ¬C) ∨ (¬B ∧ ¬C) ∨ (¬C ∧ ¬D)", "Z = A ∧ B"),
                expressions(Features.describeTable(table(4, "110010x0x10x110x", "0000000000001111"))));
    }

    public void testEqualNamesKeepTheirOwnExpressionsAndMaps() {
        TruthTable tt = table(2, "0000", "0001");
        tt.setColumnName(3, "Y");
        JSONObject description = Features.describeTable(tt);
        assertEquals(List.of("Y = 0", "Y = A ∧ B"), expressions(description));
        JSONArray maps = description.getJSONArray("kmaps");
        assertEquals(2, maps.length());
        assertEquals(0, ones(maps.getJSONObject(0)));
        assertEquals(1, ones(maps.getJSONObject(1)));
    }

    public void testEqualFunctionsKeepBothMaps() {
        JSONObject description = Features.describeTable(table(3, "11100111", "11100111"));
        assertEquals(4, expressions(description).size());
        JSONArray maps = description.getJSONArray("kmaps");
        assertEquals(2, maps.length());
        assertEquals("Z", maps.getJSONObject(1).getString("output"));
        assertEquals(6, ones(maps.getJSONObject(1)));
    }

    public void testSmallestSolutionCanComeLaterWithFiveInputs() {
        TruthTable tt = table(5, "11000x011xxxx11010x11xx000x11xx0", "0".repeat(32));
        JSONObject description = Features.describeTable(tt);
        assertEquals(0, description.getJSONArray("kmaps").length());
        List<String> results = expressions(description);
        assertEquals(5, results.size());
        for (int i = 0; i < 4; i++)
            assertEquals(19L, results.get(i).chars().filter(c -> c >= 'A' && c <= 'E').count());
        assertEquals("Z = 0", results.get(4));
    }

    private static int ones(JSONObject map) {
        int ones = 0;
        for (Object cell : map.getJSONArray("cells"))
            if (((JSONObject) cell).getString("value").equals("1"))
                ones++;
        return ones;
    }

    private static List<String> expressions(JSONObject table) {
        ArrayList<String> list = new ArrayList<>();
        for (Object e : table.getJSONArray("expressions"))
            list.add(((JSONObject) e).getString("name") + " = " + ((JSONObject) e).getString("expr"));
        return list;
    }

    private static TruthTable table(int inputs, String y, String z) {
        TruthTable tt = new TruthTable();
        for (int i = 0; i < inputs; i++)
            tt.addVariable();
        tt.addResult("Y");
        tt.addResult("Z");
        for (int row = 0; row < tt.getRows(); row++) {
            tt.setValue(row, inputs, "01x".indexOf(y.charAt(row)));
            tt.setValue(row, inputs + 1, "01x".indexOf(z.charAt(row)));
        }
        return tt;
    }
}
