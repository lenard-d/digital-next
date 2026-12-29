/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.analyse.TruthTable;
import de.neemann.digital.analyse.expression.ComplexityVisitor;
import de.neemann.digital.analyse.expression.Constant;
import de.neemann.digital.analyse.expression.Expression;
import de.neemann.digital.analyse.expression.Not;
import de.neemann.digital.analyse.expression.Operation;
import de.neemann.digital.analyse.expression.Variable;
import de.neemann.digital.analyse.expression.format.FormatToExpression;
import de.neemann.digital.analyse.quinemc.BoolTable;
import de.neemann.digital.analyse.quinemc.QuineMcCluskey;
import de.neemann.digital.analyse.quinemc.TableRow;
import de.neemann.digital.analyse.quinemc.ThreeStateValue;
import de.neemann.digital.gui.components.table.ExpressionCreator;
import de.neemann.digital.gui.components.table.ExpressionListenerStore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The steps of the Quine-McCluskey method for one output of a truth table, as written on paper.
 * The rounds and the prime implicants come from Digital's {@link QuineMcCluskey}, the solutions from
 * {@link ExpressionCreator}, so its first expression is the one that circuits are created from.
 */
final class MinimizationSteps {
    /**
     * Largest number of inputs. Up to here Digital finds all smallest solutions. With more inputs its
     * minimizer is made for speed, and its result can have more literals than necessary.
     */
    static final int MAX_INPUTS = 4;

    private final ArrayList<Variable> vars;
    private final BoolTable values;

    private MinimizationSteps(TruthTable tt, int output) {
        vars = tt.getVars();
        values = tt.getResult(output);
    }

    /**
     * Describes the steps for one output
     *
     * @param tt     the table
     * @param output the number of the output
     * @return the JSON object
     * @throws Exception if the table is too large
     */
    static JSONObject describe(TruthTable tt, int output) throws Exception {
        if (tt.getVars().size() > MAX_INPUTS)
            throw new IllegalArgumentException("more than " + MAX_INPUTS + " inputs");
        return new MinimizationSteps(tt, output).describe();
    }

    private JSONObject describe() throws Exception {
        ExpressionListenerStore store = new ExpressionListenerStore(null);
        new ExpressionCreator(new TruthTable(vars).addResult("Y", values)).create(store);
        Expression first = store.getFirst();
        if (first instanceof Constant)
            return new JSONObject().put("constant", first == Constant.ONE ? "1" : "0");

        ArrayList<String> primes = new ArrayList<>();
        JSONArray rounds = rounds(primes);
        JSONArray solutions = new JSONArray();
        // The first solution has the smallest size. Digital can add larger ones after it.
        for (ExpressionListenerStore.Result r : store.getResults())
            if (size(r.getExpression()) == size(first))
                solutions.put(new JSONObject()
                        .put("expr", format(r.getExpression()))
                        .put("primes", primeNumbers(r.getExpression(), primes)));
        return new JSONObject()
                .put("rounds", rounds)
                .put("primes", describePrimes(primes))
                .put("solutions", solutions);
    }

    /** Collects the terms of each round. The rows without a larger term become the prime implicants. */
    private JSONArray rounds(ArrayList<String> primes) throws Exception {
        QuineMcCluskey qmc = new QuineMcCluskey(vars).fillTableWith(values);
        JSONArray rounds = new JSONArray();
        while (!qmc.isFinished()) {
            ArrayList<TableRow> rows = new ArrayList<>();
            for (TableRow row : qmc.getRows())
                rows.add(row);
            rows.sort(Comparator.<TableRow>comparingInt(row -> ones(pattern(row)))
                    .thenComparing(row -> pattern(row).replace('-', '0'))
                    .thenComparing(row -> pattern(row).replace('-', '2')));
            qmc.simplifyStep();

            JSONArray round = new JSONArray();
            for (TableRow row : rows) {
                String pattern = pattern(row);
                JSONObject o = term(pattern).put("ones", ones(pattern)).put("combined", row.isUsed());
                // Like Digital, leave out a term that only covers x.
                if (!row.isUsed() && !row.getSource().isEmpty()) {
                    o.put("prime", primes.size());
                    primes.add(pattern);
                }
                round.put(o);
            }
            rounds.put(round);
        }
        return rounds;
    }

    private JSONArray describePrimes(List<String> primes) {
        JSONArray list = new JSONArray();
        for (String pattern : primes) {
            boolean essential = false;
            for (int m = 0; m < values.size(); m++)
                if (values.get(m) == ThreeStateValue.one && covers(pattern, m)) {
                    int count = 0;
                    for (String other : primes)
                        if (covers(other, m))
                            count++;
                    essential |= count == 1;
                }
            list.put(term(pattern).put("expr", format(expression(pattern))).put("essential", essential));
        }
        return list;
    }

    /** A term with the rows it covers, divided into rows with 1 and rows with x. */
    private JSONObject term(String pattern) {
        JSONArray minterms = new JSONArray();
        JSONArray dontCares = new JSONArray();
        for (int m = 0; m < values.size(); m++)
            if (covers(pattern, m))
                (values.get(m) == ThreeStateValue.one ? minterms : dontCares).put(m);
        return new JSONObject().put("pattern", pattern).put("minterms", minterms).put("dontCares", dontCares);
    }

    private Expression expression(String pattern) {
        ArrayList<Expression> literals = new ArrayList<>();
        for (int i = 0; i < pattern.length(); i++)
            if (pattern.charAt(i) != '-')
                literals.add(pattern.charAt(i) == '1' ? vars.get(i) : Not.not(vars.get(i)));
        return Operation.and(literals);
    }

    /** Finds the terms of a solution in the list of prime implicants. */
    private JSONArray primeNumbers(Expression solution, List<String> primes) {
        List<Expression> terms = solution instanceof Operation.Or
                ? ((Operation.Or) solution).getExpressions() : Arrays.asList(solution);
        ArrayList<Integer> numbers = new ArrayList<>();
        for (Expression term : terms) {
            List<Expression> literals = term instanceof Operation.And
                    ? ((Operation.And) term).getExpressions() : Arrays.asList(term);
            StringBuilder pattern = new StringBuilder();
            for (Variable v : vars)
                pattern.append(literal(literals, v));
            numbers.add(primes.indexOf(pattern.toString()));
        }
        numbers.sort(null);
        return new JSONArray(numbers);
    }

    /** Compares the variables themselves, because two columns can have the same name. */
    private static char literal(List<Expression> literals, Variable v) {
        for (Expression e : literals)
            if (e == v)
                return '1';
            else if (e instanceof Not && ((Not) e).getExpression() == v)
                return '0';
        return '-';
    }

    private static int size(Expression e) {
        return e.traverse(new ComplexityVisitor()).getComplexity();
    }

    private static String format(Expression e) {
        return FormatToExpression.getDefaultFormat().format(e);
    }

    /** The first columns of the text form are the inputs: 0, 1 or - for each. */
    private static String pattern(TableRow row) {
        return row.toString().substring(0, row.size());
    }

    private static int ones(String pattern) {
        return (int) pattern.chars().filter(c -> c == '1').count();
    }

    private static boolean covers(String pattern, int minterm) {
        for (int i = 0; i < pattern.length(); i++) {
            int bit = (minterm >> (pattern.length() - 1 - i)) & 1;
            if (pattern.charAt(i) != '-' && pattern.charAt(i) - '0' != bit)
                return false;
        }
        return true;
    }
}
