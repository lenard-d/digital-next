/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.IntFormat;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.Signal;
import de.neemann.digital.data.Value;
import de.neemann.digital.data.ValueTable;
import de.neemann.digital.testing.parser.TestRow;
import junit.framework.TestCase;
import org.json.JSONArray;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class TimingCsvTest extends TestCase {
    public void testMatchesOriginalGraph() throws Exception {
        Signal bus = new Signal("D", new ObservableValue("D", 64));
        Signal count = new Signal("Zähler", new ObservableValue("count", 8)).setFormat(IntFormat.decSigned.createFormatter(null));
        ValueTable original = new ValueTable(bus.getName(), count.getName());
        JSONArray rows = new JSONArray();
        for (long word : new long[]{0, 12, 16, -1, Long.MIN_VALUE}) {
            Value a = new Value(word);
            Value b = word == 0 ? Value.getHighZ() : new Value(word & 255);
            original.add(new TestRow(a, b));
            rows.put(new JSONArray().put(a.toString()).put(b.toString()));
        }
        Path expected = Files.createTempFile("original", ".csv");
        Path actual = Files.createTempFile("samples", ".csv");
        try {
            original.saveCSV(expected.toFile(), new ValueTable.ColumnInfo[]{
                    new ValueTable.ColumnInfo(bus.getFormat(), 64), new ValueTable.ColumnInfo(count.getFormat(), 8)});
            new TimingCsv(Arrays.asList(bus, count)).save(actual.toFile(), rows);
            assertTrue(Arrays.equals(Files.readAllBytes(expected), Files.readAllBytes(actual)));
        } finally {
            Files.deleteIfExists(expected);
            Files.deleteIfExists(actual);
        }
    }

    public void testInvalidSampleKeepsFile() throws Exception {
        TimingCsv csv = new TimingCsv(Arrays.asList(new Signal("A", new ObservableValue("A", 1))));
        Path file = Files.createTempFile("samples", ".csv");
        try {
            Files.writeString(file, "previous");
            csv.save(file.toFile(), new JSONArray("[[\"1\"],[]]"));
            fail("Accepted incomplete row");
        } catch (IllegalArgumentException e) {
            assertEquals("previous", Files.readString(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
