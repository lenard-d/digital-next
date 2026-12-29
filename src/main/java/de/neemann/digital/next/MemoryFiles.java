/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Bits;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.memory.DataField;
import de.neemann.digital.core.memory.importer.DataFieldValueArray;
import de.neemann.digital.core.memory.importer.Importer;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.gui.components.modification.ModifyAttribute;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.BitSet;
import java.util.Locale;

/** File operations on the stored data of a part. Never accesses a running model. */
final class MemoryFiles {
    private MemoryFiles() {
    }

    static void describe(JSONArray fields, DocumentSession doc, int index, ElementAttributes attr) {
        for (int i = 0; i < fields.length(); i++) {
            JSONObject field = fields.getJSONObject(i);
            if (Keys.DATA.getKey().equals(field.getString("key"))) {
                boolean preload = attr.get(Keys.AUTO_RELOAD_ROM)
                        || (attr.isProgramMemory() && doc.getCircuit().getAttributes().get(Keys.PRELOAD_PROGRAM));
                field.put("memory", new JSONObject().put("docId", doc.getId()).put("element", index)
                        .put("revision", doc.getVersion()).put("bits", attr.get(Keys.BITS)).put("preload", preload));
            }
        }
    }

    static void transfer(DocumentSession doc, JSONObject p, boolean save) throws Exception {
        if (doc.getVersion() != p.getInt("revision"))
            throw new IllegalArgumentException("memoryChanged");
        VisualElement part = doc.getCircuit().getElements().get(p.getInt("element"));
        if (!doc.getType(part).getAttributeList().contains(Keys.DATA))
            throw new IllegalArgumentException("memoryChanged");
        ElementAttributes attr = part.getElementAttributes();
        int addressBits = attr.contains(Keys.INPUT_COUNT) ? attr.get(Keys.INPUT_COUNT) : attr.get(Keys.ADDR_BITS);
        int bits = attr.get(Keys.BITS);
        File file = new File(p.getString("path"));
        DataField stored = attr.get(Keys.DATA);
        if (save) {
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".hex"))
                throw new IllegalArgumentException("memoryExtension");
            DataField copy = new DataField(stored);
            check(copy, bits, 1 << addressBits);
            SafeFile.write(file, out -> copy.saveTo(new OutputStreamWriter(out, StandardCharsets.UTF_8)));
            return;
        }

        DataField data = read(file, bits, 1 << addressBits, p.has("bigEndian") ? p.getBoolean("bigEndian") : null);
        if (!data.equals(stored))
            doc.modify(new ModifyAttribute<>(part, Keys.DATA, data));
    }

    static DataField read(File file, int bits, int capacity, Boolean bigEndian) {
        if (!file.isFile() || !file.canRead())
            throw new IllegalArgumentException("memoryRead");
        if (file.length() == 0)
            throw new IllegalArgumentException("memoryFormat");
        DataField data = new DataField();
        BoundedWords target = new BoundedWords(data, bits, capacity);
        try {
            Importer.read(file, target, Boolean.TRUE.equals(bigEndian));
            if (file.getName().toLowerCase(Locale.ROOT).endsWith(".hex"))
                checkEndRecord(file);
        } catch (IOException | IndexOutOfBoundsException | NumberFormatException e) {
            throw new IllegalArgumentException("memoryFormat");
        }
        if (bigEndian == null && target.byteInput && bits > 8) {
            int shift = 64 - 8 * target.getBytesPerValue();
            for (long word : data.getData())
                if (word != (Long.reverseBytes(word) >>> shift))
                    throw new IllegalArgumentException("memoryOrder");
        }
        check(data, bits, capacity);
        return data;
    }

    /** An Intel HEX file ends with an end record (type 01). Without it, the file was cut off. */
    private static void checkEndRecord(File file) throws IOException {
        String last = "";
        try (BufferedReader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = reader.readLine()) != null)
                if (!line.isBlank())
                    last = line;
        }
        if (last.startsWith(":") && !last.startsWith("01", 7))
            throw new IllegalArgumentException("memoryFormat");
    }

    private static void check(DataField data, int bits, int capacity) {
        if (data.trim() > capacity)
            throw new IllegalArgumentException("memorySize");
        for (long word : data.getData())
            if ((word & ~Bits.mask(bits)) != 0)
                throw new IllegalArgumentException("memoryWidth");
    }

    /** Stop expansion at the part boundary, including zero runs and sparse Intel HEX records. */
    private static final class BoundedWords extends DataFieldValueArray {
        private final int capacity;
        private final BitSet written = new BitSet();
        private boolean byteInput;

        private BoundedWords(DataField data, int bits, int capacity) {
            super(data, bits);
            this.capacity = capacity;
        }

        @Override
        public void checkLiteral(String token, int start, int radix) {
            // Bits.decode wraps above 64 bits. Repeat counts are narrowed to int.
            while (start < token.length() && token.charAt(start) == '0')
                start++;
            int digits = token.length() - start;
            if (radix == 16 && digits > 16)
                throw new IllegalArgumentException("memoryWidth");
            if (radix == 10 && digits > 9)
                throw new IllegalArgumentException("memorySize");
        }

        @Override
        public void checkByteAddress(int address) {
            byteInput = true;
            if (address < 0 || address >= capacity * getBytesPerValue())
                throw new IllegalArgumentException("memorySize");
            // The importer combines the bits of two bytes with the same address. Both would be lost.
            if (written.get(address))
                throw new IllegalArgumentException("memoryFormat");
            written.set(address);
        }

        @Override
        public void set(int index, long value) {
            if (index < 0 || index >= capacity)
                throw new IllegalArgumentException("memorySize");
            super.set(index, value);
        }
    }
}
