/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.memory.DataField;
import de.neemann.digital.core.memory.importer.Importer;
import de.neemann.digital.draw.elements.VisualElement;
import junit.framework.TestCase;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class MemoryFilesTest extends TestCase {
    private DocumentSession doc;
    private JSONObject target;
    private Path hex;

    @Override
    protected void setUp() throws Exception {
        doc = new DocumentSession(1, null);
        VisualElement rom = doc.createElement("ROM", null);
        rom.getElementAttributes().set(Keys.BITS, 16);
        rom.getElementAttributes().set(Keys.DATA, new DataField(new long[]{7}));
        doc.getCircuit().getElements().add(rom);
        hex = Files.createTempFile("memory", ".hex");
        target = new JSONObject().put("element", 0).put("revision", doc.getVersion()).put("path", hex.toString());
    }

    @Override
    protected void tearDown() throws Exception {
        Files.deleteIfExists(hex);
    }

    private DataField stored() {
        return doc.getCircuit().getElements().get(0).getElementAttributes().get(Keys.DATA);
    }

    public void testNativeFileAndUndo() throws Exception {
        Files.writeString(hex, "v2.0 raw\n# instructions\n2*1234 abcd\n");
        MemoryFiles.transfer(doc, target, false);
        assertEquals(0xabcd, stored().getDataWord(2));
        target.put("revision", doc.getVersion());
        MemoryFiles.transfer(doc, target, true);
        assertEquals(stored(), Importer.read(hex.toFile(), 16, false).trimValues(2, 16));
        doc.undo();
        assertEquals(7, stored().getDataWord(0));
        assertEquals(0, stored().getDataWord(2));
    }

    public void testOriginalImporterReadsEveryBit() throws Exception {
        VisualElement part = doc.getCircuit().getElements().get(0);
        part.getElementAttributes().set(Keys.BITS, 64);
        long[] words = {Long.MIN_VALUE, -1, 0, 0x123456789abcdef0L};
        part.getElementAttributes().set(Keys.DATA, new DataField(words));
        MemoryFiles.transfer(doc, target, true);
        DataField roundTrip = Importer.read(hex.toFile(), 64, true);
        assertTrue(Arrays.equals(words, Arrays.copyOf(roundTrip.getData(), words.length)));
    }

    public void testRefusedLoadsDoNotEdit() throws Exception {
        refuse("", "memoryFormat");
        refuse("not hex", "memoryFormat");
        refuse("v2.0 raw\n12 ff !", "memoryFormat");
        refuse("v2.0 raw\n12 10000", "memoryWidth");
        refuse("v2.0 raw\n10000000000000000", "memoryWidth");
        refuse("v2.0 raw\n5*0", "memorySize");
        refuse("v2.0 raw\n4294967297*0", "memorySize");
        refuse(":02000000123400", "memoryFormat");
        refuse(":020008001234B0", "memorySize");
        // Intel HEX without an end record, and two records for the same address
        refuse(":02000000ABCD86", "memoryFormat");
        refuse(":02000000ABCD86\n\n", "memoryFormat");
        refuse(":02000000ABCD86\n \n", "memoryFormat");
        refuse(":02000000ABCD86\n:020000001234B8\n:00000001FF", "memoryFormat");
        assertFalse(doc.getUndo().undoAvailable());
    }

    private void refuse(String content, String reason) throws Exception {
        Files.writeString(hex, content);
        try {
            MemoryFiles.transfer(doc, target, false);
            fail("accepted " + content);
        } catch (IllegalArgumentException e) {
            assertEquals(reason, e.getMessage());
        }
        assertEquals(new DataField(new long[]{7}), stored());
    }

    public void testIntelHexOrderAndSparseAddress() throws Exception {
        refuse(":020002001234B6\n:00000001FF", "memoryOrder");
        assertEquals(0x3412, MemoryFiles.read(hex.toFile(), 16, 4, false).getDataWord(1));
        assertEquals(0x1234, MemoryFiles.read(hex.toFile(), 16, 4, true).getDataWord(1));
        assertEquals(0x12, MemoryFiles.read(hex.toFile(), 8, 4, null).getDataWord(2));
    }

    public void testBinaryOrder() throws Exception {
        File bin = File.createTempFile("memory", ".bin");
        try {
            Files.write(bin.toPath(), new byte[]{1, 2, 3});
            assertEquals(0x0201, MemoryFiles.read(bin, 16, 4, false).getDataWord(0));
            assertEquals(0x0300, MemoryFiles.read(bin, 16, 4, true).getDataWord(1));
            Files.write(bin.toPath(), new byte[]{1, 1});
            assertEquals(0x0101, MemoryFiles.read(bin, 16, 4, null).getDataWord(0));
        } finally {
            Files.deleteIfExists(bin.toPath());
        }
    }

    public void testRefuseStaleTarget() throws Exception {
        target.put("revision", -1);
        refuse("v2.0 raw\n12", "memoryChanged");
    }
}
