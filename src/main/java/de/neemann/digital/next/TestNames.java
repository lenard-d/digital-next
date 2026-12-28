/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.testing.parser.Parser;
import de.neemann.digital.testing.parser.ParserException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renames a signal in the text of a test case. Everything else, also comments and spaces, stays as it is.
 * It reads the text like {@link de.neemann.digital.testing.parser.Tokenizer}.
 */
final class TestNames {
    /** Digital adds this to the name of a two-way input to test the value of its net. */
    private static final String OUT = "_out";
    private static final Pattern HEADER = Pattern.compile("#[^\n]*|[^ \t\r\n#]+");
    private static final Pattern BODY = Pattern.compile("#[^\n]*|[A-Za-z_][A-Za-z_0-9]*|[0-9][0-9a-fA-FxX:.]*|[^ \t]");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");
    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "end", "loop", "repeat", "bits", "let", "resetRandom", "while", "declare", "program", "init", "memory"));

    private final String text;
    private final String oldName;
    private final String newName;
    private final int bodyStart;
    /** Start and end of each place that changes. */
    private final ArrayList<int[]> places = new ArrayList<>();
    /** Names of the first line, and names that the test itself declares. */
    private final HashSet<String> header = new HashSet<>();
    private final HashSet<String> declared = new HashSet<>();
    private final HashSet<String> variables = new HashSet<>();
    private final boolean twoWay;
    private boolean usedInBody;

    /** With twoWay, the name with "_out" belongs to this signal too. If not, it is the name of another signal. */
    TestNames(String text, String oldName, String newName, boolean twoWay) {
        this.twoWay = twoWay;
        this.text = text;
        this.oldName = oldName;
        this.newName = newName;
        int first = findHeader();
        int end = text.indexOf('\n', first);
        bodyStart = end < 0 ? text.length() : end;
        findDeclared();
        readHeader(first);
        readBody();
    }

    /** @return true if the text contains the signal */
    boolean isUsed() {
        return !places.isEmpty();
    }

    /** @return true if the new name is possible in this text */
    boolean isPossible() {
        if (header.contains(newName) || (twoWay && header.contains(newName + OUT)) || declared.contains(newName) || !newName.matches("[^/\\s#][^\\s#]*"))
            return false;
        if (usedInBody && (!IDENT.matcher(newName).matches() || KEYWORDS.contains(newName) || variables.contains(newName)))
            return false;
        return parses(rename());
    }

    /** @return true if the text has no errors */
    static boolean parses(String text) {
        try {
            new Parser(text).parse();
            return true;
        } catch (IOException | ParserException | RuntimeException e) {
            return false;
        }
    }

    /** @return the text with the new name */
    String rename() {
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        for (int[] p : places) {
            sb.append(text, pos, p[0]).append(newName);
            pos = p[1];
        }
        return sb.append(text.substring(pos)).toString();
    }

    /** Empty lines and comments can stand before the first line. */
    private int findHeader() {
        int i = 0;
        while (i < text.length()) {
            if (text.charAt(i) == '#') {
                int end = text.indexOf('\n', i);
                i = end < 0 ? text.length() : end;
            } else if (Character.isWhitespace(text.charAt(i)))
                i++;
            else
                return i;
        }
        return i;
    }

    private void findDeclared() {
        String last = "";
        String beforeLast = "";
        Matcher m = BODY.matcher(text).region(bodyStart, text.length());
        while (m.find()) {
            String token = m.group();
            if (token.startsWith("#"))
                continue;
            if (last.equals("declare"))
                declared.add(token);
            else if (last.equals("let") || (beforeLast.equals("loop") && last.equals("(")))
                variables.add(token);
            else if (token.equals("repeat"))
                variables.add("n");
            beforeLast = last;
            last = token;
        }
    }

    private void readHeader(int start) {
        Matcher m = HEADER.matcher(text).region(start, bodyStart);
        while (m.find()) {
            String token = m.group();
            if (token.startsWith("#"))
                continue;
            header.add(token);
            // A signal that the test declares is not the signal of the circuit.
            if (declared.contains(token))
                continue;
            if (token.equals(oldName) || (twoWay && token.equals(oldName + OUT)))
                places.add(new int[]{m.start(), m.start() + oldName.length()});
        }
    }

    private void readBody() {
        // In an expression only an identifier is a name. "1" is always the number.
        boolean ownName = declared.contains(oldName) || variables.contains(oldName) || !IDENT.matcher(oldName).matches();
        boolean statement = false;
        int depth = 0;
        String last = "";
        Matcher m = BODY.matcher(text).region(bodyStart, text.length());
        while (m.find()) {
            String token = m.group();
            if (token.startsWith("#"))
                continue;
            boolean initialized = last.equals("init") || last.equals("memory");
            // Outside of an expression a name is a value: X, C or Z.
            boolean expression = (depth > 0 || statement) && !ownName && !isFunction(m.end());
            if (token.equals(oldName) && (initialized || expression)) {
                places.add(new int[]{m.start(), m.end()});
                usedInBody = true;
            }
            if (token.equals("("))
                depth++;
            else if (token.equals(")"))
                depth--;
            else if (token.equals(";"))
                statement = false;
            else if (token.equals("let") || token.equals("declare"))
                statement = true;
            last = token;
        }
    }

    private boolean isFunction(int end) {
        int i = end;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t'))
            i++;
        return i < text.length() && text.charAt(i) == '(';
    }
}
