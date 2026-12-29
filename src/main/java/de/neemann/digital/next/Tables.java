/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.analyse.TruthTable;
import de.neemann.digital.analyse.quinemc.BoolTableByteArray;
import de.neemann.digital.undo.Modification;
import de.neemann.digital.undo.ModifyException;
import de.neemann.digital.undo.UndoManager;
import de.neemann.digital.analyse.format.TruthTableFormatter;
import de.neemann.digital.analyse.format.TruthTableFormatterCSV;
import de.neemann.digital.analyse.format.TruthTableFormatterHex;
import de.neemann.digital.analyse.format.TruthTableFormatterLaTeX;
import de.neemann.digital.analyse.format.TruthTableFormatterTestCase;
import de.neemann.digital.analyse.expression.Expression;
import de.neemann.digital.analyse.expression.Variable;
import de.neemann.digital.analyse.expression.NamedExpression;
import de.neemann.digital.analyse.parser.Parser;
import de.neemann.digital.builder.circuit.CircuitBuilder;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.shapes.ShapeFactory;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Editable truth tables: create a table, change outputs, add or remove columns,
 * see the minimized expressions and K-maps at once, and create a circuit from it.
 * Replaces Digital's truth table window. Also turns typed expressions into circuits.
 */
public final class Tables {
    private static final String TABLE_ID = "tableId";
    /** Largest table that can be edited cell by cell; 2^10 rows. */
    private static final int MAX_INPUTS = 10;

    private final HashMap<Integer, UndoManager<TruthTable>> histories = new HashMap<>();
    private final HashMap<Integer, TruthTable> tables = new HashMap<>();
    private final ShapeFactory shapeFactory = new ShapeFactory(new ElementLibrary());
    private final Sidecar sidecar;

    private Tables(Sidecar sidecar) {
        this.sidecar = sidecar;
    }

    /**
     * Registers the request handlers
     *
     * @param sidecar  the sidecar
     * @param handlers the handler map
     * @return the table sessions
     */
    static Tables register(Sidecar sidecar, Map<String, Sidecar.Handler> handlers) {
        Tables t = new Tables(sidecar);
        handlers.put("table.new", p -> {
            TruthTable tt = new TruthTable();
            int inputs = Math.max(1, Math.min(MAX_INPUTS, p.optInt("inputs", 3)));
            for (int i = 0; i < inputs; i++)
                tt.addVariable();
            for (int i = 0; i < Math.max(1, p.optInt("outputs", 1)); i++)
                tt.addResult();
            return t.add(tt);
        });
        handlers.put("table.fromCircuit", p -> {
            DocumentSession d = sidecar.doc(p);
            return t.add(Features.truthTableOf(d).createDeepCopy());
        });
        handlers.put("table.set", p -> {
            int row = p.getInt("row");
            int col = t.get(p).getVars().size() + p.getInt("output");
            int value = valueOf(p);
            if (t.get(p).getValue(row, col) == value)
                return t.describe(p.getInt(TABLE_ID));
            return t.edit(p, tt -> tt.setValue(row, col, value));
        });
        handlers.put("table.setColumn", p -> {
            int col = t.get(p).getVars().size() + p.getInt("output");
            int value = valueOf(p);
            return t.edit(p, tt -> {
                for (int r = 0; r < tt.getRows(); r++)
                    tt.setValue(r, col, value);
            });
        });
        handlers.put("table.modify", p -> {
            BoolTableByteArray.TableModifier change = modifier(p.getString("action"));
            return t.edit(p, tt -> tt.modifyValues(change));
        });
        handlers.put("table.undo", p -> {
            t.history(p.getInt(TABLE_ID)).undo();
            return t.describe(p.getInt(TABLE_ID));
        });
        handlers.put("table.redo", p -> {
            t.history(p.getInt(TABLE_ID)).redo();
            return t.describe(p.getInt(TABLE_ID));
        });
        handlers.put("table.rename", p -> {
            String name = p.getString("name").trim();
            int col = p.getInt("column");
            if (name.isEmpty() || name.equals(t.get(p).getColumnName(col)))
                return t.describe(p.getInt(TABLE_ID));
            return t.edit(p, tt -> tt.setColumnName(col, name));
        });
        handlers.put("table.addInput", p -> t.get(p).getVars().size() < MAX_INPUTS
                ? t.edit(p, TruthTable::addVariable) : t.describe(p.getInt(TABLE_ID)));
        handlers.put("table.removeInput", p -> t.get(p).getVars().size() > 1
                ? t.edit(p, Tables::removeLastInput) : t.describe(p.getInt(TABLE_ID)));
        handlers.put("table.addOutput", p -> t.edit(p, TruthTable::addResult));
        handlers.put("table.removeOutput", p -> {
            int output = p.getInt("output");
            return t.get(p).getResultCount() > 1
                    ? t.edit(p, tt -> tt.removeResult(output)) : t.describe(p.getInt(TABLE_ID));
        });
        handlers.put("table.save", p -> {
            t.get(p).save(new File(p.getString("path")));
            return null;
        });
        handlers.put("table.export", p -> {
            TruthTable tt = t.get(p);
            TruthTableFormatter f;
            switch (p.getString("format")) {
                case "csv":
                    f = new TruthTableFormatterCSV();
                    break;
                case "latex":
                    f = new TruthTableFormatterLaTeX();
                    break;
                case "hex":
                    f = new TruthTableFormatterHex();
                    break;
                default:
                    f = new TruthTableFormatterTestCase(tt.getModelAnalyzerInfo());
                    break;
            }
            String text = f.format(tt);
            if (p.has("path"))
                java.nio.file.Files.write(new File(p.getString("path")).toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new JSONObject().put("text", text);
        });
        handlers.put("table.open", p -> t.add(TruthTable.readFromFile(new File(p.getString("path")))));
        handlers.put("table.restore", p -> {
            int id = p.getInt(TABLE_ID);
            if (!t.tables.containsKey(id))
                t.tables.put(id, restore(p));
            return t.describe(id);
        });
        handlers.put("table.createCircuit", p ->
                sidecar.addDocument(Features.synthesize(t.get(p), t.shapeFactory, p.optString("mode", "normal")), null));
        handlers.put("table.close", p -> {
            t.histories.remove(p.getInt(TABLE_ID));
            t.tables.remove(p.getInt(TABLE_ID));
            return null;
        });
        handlers.put("expr.createCircuit", p -> {
            ArrayList<Expression> list = new Parser(p.getString("text")).parse();
            CircuitBuilder cb = new CircuitBuilder(t.shapeFactory);
            int n = 0;
            for (Expression e : list) {
                if (e instanceof NamedExpression)
                    cb.addCombinatorial(((NamedExpression) e).getName(), ((NamedExpression) e).getExpression());
                else
                    cb.addCombinatorial(list.size() == 1 ? "Y" : "Y" + n, e);
                n++;
            }
            return sidecar.addDocument(cb.createCircuit(), null);
        });
        return t;
    }

    /** Creates a table again after a crash of the core, from what {@link #describe(int)} sent. */
    private static TruthTable restore(JSONObject p) {
        TruthTable tt = new TruthTable();
        for (Object name : p.getJSONArray("inputs"))
            tt.addVariable((String) name);
        for (Object name : p.getJSONArray("outputs"))
            tt.addResult((String) name);
        JSONArray rows = p.getJSONArray("rows");
        for (int r = 0; r < rows.length(); r++)
            for (int c = tt.getVars().size(); c < tt.getCols(); c++) {
                String v = rows.getJSONArray(r).getString(c);
                tt.setValue(r, c, v.equals("x") ? 2 : Integer.parseInt(v));
            }
        return tt;
    }

    /**
     * Adds a table session
     *
     * @param tt the table
     * @return the description of the new table
     */
    JSONObject add(TruthTable tt) {
        int id = sidecar.newId();
        tables.put(id, tt);
        return describe(id);
    }

    private static int valueOf(JSONObject p) {
        String value = p.getString("value");
        return value.equals("x") ? 2 : Integer.parseInt(value);
    }

    private static BoolTableByteArray.TableModifier modifier(String action) {
        switch (action) {
            case "invert":
                return v -> v > 1 ? v : (byte) (1 - v);
            case "x0":
                return v -> v > 1 ? 0 : v;
            case "x1":
                return v -> v > 1 ? 1 : v;
            case "0":
                return v -> 0;
            case "1":
                return v -> 1;
            case "x":
                return v -> 2;
            default:
                throw new IllegalArgumentException("Unknown table operation");
        }
    }

    private static void removeLastInput(TruthTable tt) {
        ArrayList<Variable> vars = new ArrayList<>(tt.getVars());
        vars.remove(vars.size() - 1);
        ArrayList<String> outputs = tt.getResultNames();
        tt.clear(vars);
        tt.setModelAnalyzerInfo(null);
        for (String name : outputs)
            tt.addResult(name);
    }

    private JSONObject edit(JSONObject p, Modification<TruthTable> change) throws ModifyException {
        int id = p.getInt(TABLE_ID);
        history(id).apply(change);
        return describe(id);
    }

    private UndoManager<TruthTable> history(int id) {
        TruthTable initial = tables.get(id);
        if (initial == null)
            throw new IllegalArgumentException("unknown table");
        return histories.computeIfAbsent(id, key -> new UndoManager<>(initial));
    }

    private TruthTable get(JSONObject p) {
        return history(p.getInt(TABLE_ID)).getActual();
    }

    private JSONObject describe(int id) {
        UndoManager<TruthTable> history = history(id);
        JSONObject o = Features.describeTable(history.getActual());
        o.put(TABLE_ID, id);
        o.put("canUndo", history.undoAvailable());
        o.put("canRedo", history.redoAvailable());
        return o;
    }
}
