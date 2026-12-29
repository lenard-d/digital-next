/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Signal;
import de.neemann.digital.data.Value;
import de.neemann.digital.data.ValueTable;
import de.neemann.digital.testing.parser.TestRow;
import org.json.JSONArray;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/** Keeps the graph's column formats without keeping the simulation alive. */
final class TimingCsv {
    private final String[] names;
    private final ValueTable.ColumnInfo[] columns;

    TimingCsv(List<Signal> signals) {
        names = new String[signals.size()];
        columns = new ValueTable.ColumnInfo[signals.size()];
        for (int i = 0; i < signals.size(); i++) {
            Signal signal = signals.get(i);
            // ValueTable adds the outer quotes.
            names[i] = signal.getName().replace("\"", "\"\"");
            columns[i] = new ValueTable.ColumnInfo(signal.getFormat(), signal.getValue().getBits());
        }
    }

    void save(File file, JSONArray rows) throws IOException {
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".csv") || rows.length() == 0 || names.length == 0)
            throw new IllegalArgumentException("Expected samples and a CSV file");
        ValueTable table = new ValueTable(names);
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            if (row.length() != names.length)
                throw new IllegalArgumentException("Incomplete sample");
            Value[] values = new Value[names.length];
            for (int col = 0; col < names.length; col++)
                values[col] = sample(row.getString(col));
            table.add(new TestRow(values));
        }
        SafeFile.write(file, out -> table.saveCSV(new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8)), columns));
    }

    private static Value sample(String text) {
        // Simulation sends short hex or Z. A bare C is hexadecimal 12, never a clock token.
        if ("Z".equals(text))
            return Value.getHighZ();
        return new Value(Long.parseUnsignedLong(text.startsWith("0x") ? text.substring(2) : text, 16));
    }
}
