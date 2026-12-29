/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.analyse.expression.Expression;
import de.neemann.digital.analyse.expression.NamedExpression;
import de.neemann.digital.analyse.expression.Variable;
import de.neemann.digital.analyse.expression.VariableVisitor;
import de.neemann.digital.analyse.parser.ParseException;
import de.neemann.digital.analyse.parser.Parser;
import de.neemann.digital.builder.BuilderException;
import de.neemann.digital.builder.circuit.CircuitBuilder;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.io.Out;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.lang.Lang;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static de.neemann.digital.draw.shapes.GenericShape.SIZE;

/**
 * Creates a circuit from typed equations like "S = A ^ B, C = A B".
 * Digital's parser reads "=" as a comparison and names an output only with "let". Here a name and
 * "=" at the start name the output, as on paper. A comparison needs parentheses: "Y = (A = B)".
 * The "let" form works as in Digital.
 */
final class Equations {
    /** The identifiers are those of Digital's tokenizer. */
    private static final Pattern NAMED = Pattern.compile("\\s*([a-zA-Z_\\\\][a-zA-Z0-9_\\\\]*)\\s*=(.*)", Pattern.DOTALL);
    private static final String LET = "let";

    private Equations() {
    }

    /**
     * Creates the circuit
     *
     * @param text         the equations, separated by "," or ";"
     * @param shapeFactory the shape factory
     * @return the circuit
     * @throws IOException      IOException
     * @throws ParseException   if the text is wrong or not clear
     * @throws BuilderException BuilderException
     */
    static Circuit createCircuit(String text, ShapeFactory shapeFactory) throws IOException, ParseException, BuilderException {
        LinkedHashMap<String, Expression> open = parse(text);
        CircuitBuilder cb = new CircuitBuilder(shapeFactory).setResolveLocalVars(true);
        // The builder reuses an output in another equation only if the output already exists.
        while (!open.isEmpty()) {
            String next = null;
            for (Map.Entry<String, Expression> e : open.entrySet())
                if (next == null && !usesOneOf(e.getValue(), open))
                    next = e.getKey();
            if (next == null)
                throw new ParseException(Lang.get("err_outputDependsOnItself_N", cycleMember(open)));
            cb.addCombinatorial(next, open.remove(next));
        }
        Circuit circuit = cb.createCircuit();
        addMissingOutputs(circuit, shapeFactory);
        return circuit;
    }

    /** The builder turns an output that is used in another equation into a tunnel. It stays visible as an output. */
    private static void addMissingOutputs(Circuit circuit, ShapeFactory shapeFactory) {
        ArrayList<VisualElement> column = new ArrayList<>();
        for (VisualElement ve : circuit.getElements())
            // the tunnels at the input side are rotated
            if (ve.equalsDescription(Out.DESCRIPTION) || ve.equalsDescription(Tunnel.DESCRIPTION) && ve.getRotate() == 0)
                column.add(ve);
        // from bottom to top, the order of the builder is from top to bottom
        int nextY = Integer.MAX_VALUE;
        for (int i = column.size() - 1; i >= 0; i--) {
            VisualElement ve = column.get(i);
            Vector pos = ve.getPos();
            if (ve.equalsDescription(Tunnel.DESCRIPTION)) {
                // the next output is at least two units below
                Vector below = pos.add(0, nextY - pos.y >= SIZE * 4 ? SIZE * 2 : SIZE);
                ve.setPos(below);
                circuit.add(new Wire(pos, below));
                circuit.add(new VisualElement(Out.DESCRIPTION.getName())
                        .setShapeFactory(shapeFactory)
                        .setAttribute(Keys.LABEL, ve.getElementAttributes().get(Keys.NETNAME))
                        .setPos(pos));
            }
            nextY = pos.y;
        }
    }

    private static LinkedHashMap<String, Expression> parse(String text) throws IOException, ParseException {
        ArrayList<NamedExpression> list = new ArrayList<>();
        HashSet<String> used = new HashSet<>();
        for (String part : text.split("[,;]", -1)) {
            NamedExpression e = parseEquation(part);
            if (e.getName() != null && !used.add(e.getName()))
                throw new ParseException(Lang.get("err_outputDefinedTwice_N", e.getName()));
            list.add(e);
        }
        for (NamedExpression e : list)
            for (Variable v : variables(e.getExpression())) {
                if (v.getIdentifier().equals(LET))
                    throw new ParseException(Lang.get("err_parserUnexpectedToken_N", LET));
                used.add(v.getIdentifier());
            }

        LinkedHashMap<String, Expression> outputs = new LinkedHashMap<>();
        for (int i = 0; i < list.size(); i++) {
            String name = list.get(i).getName();
            if (name == null) {
                name = list.size() == 1 ? "Y" : "Y" + i;
                for (int n = i; !used.add(name); n++)
                    name = "Y" + n;
            }
            outputs.put(name, list.get(i).getExpression());
        }
        return outputs;
    }

    /** The name is null if the equation has none. */
    private static NamedExpression parseEquation(String text) throws IOException, ParseException {
        Matcher m = NAMED.matcher(text);
        if (m.matches() && !m.group(1).equals(LET)) {
            checkComparisons(m.group(2));
            return new NamedExpression(m.group(1), new Parser(m.group(2)).parse().get(0));
        }
        Expression e = new Parser(text).parse().get(0);
        if (e instanceof NamedExpression)
            return (NamedExpression) e;
        checkComparisons(text);
        return new NamedExpression(null, e);
    }

    /** Outside of parentheses, "=" could also name an output or follow a forgotten comma. */
    private static void checkComparisons(String text) throws ParseException {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(')
                depth++;
            else if (c == ')')
                depth--;
            else if (c == '=' && depth == 0 && (i == 0 || "!~¬".indexOf(text.charAt(i - 1)) < 0))
                throw new ParseException(Lang.get("err_comparisonNeedsParentheses"));
        }
    }

    // When no equation is ready, follow unresolved dependencies until a name repeats.
    private static String cycleMember(Map<String, Expression> open) {
        HashSet<String> seen = new HashSet<>();
        String name = open.keySet().iterator().next();
        while (seen.add(name))
            for (Variable v : variables(open.get(name)))
                if (open.containsKey(v.getIdentifier())) {
                    name = v.getIdentifier();
                    break;
                }
        return name;
    }

    private static boolean usesOneOf(Expression e, Map<String, Expression> outputs) {
        for (Variable v : variables(e))
            if (outputs.containsKey(v.getIdentifier()))
                return true;
        return false;
    }

    private static Iterable<Variable> variables(Expression e) {
        return e.traverse(new VariableVisitor()).getVariables();
    }
}
