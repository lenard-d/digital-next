/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.graphics.Vector;
import junit.framework.TestCase;

import java.io.File;
import java.nio.file.Files;

/** The interface keeps marks and measured values as long as the revision stays the same. */
public class RevisionTest extends TestCase {
    private File folder;
    private DocumentSession doc;

    @Override
    protected void setUp() throws Exception {
        folder = Files.createTempDirectory("dn-revision").toFile();
        doc = new DocumentSession(1, null);
        insert("In", 0);
        doc.save(new File(folder, "a.dig"));
    }

    @Override
    protected void tearDown() {
        for (File f : folder.listFiles()) {
            if (f.isDirectory())
                for (File inner : f.listFiles())
                    inner.delete();
            f.delete();
        }
        folder.delete();
    }

    private void insert(String name, int x) throws Exception {
        doc.insertElement(doc.createElement(name, null).setPos(new Vector(x, 0)));
    }

    /** Runs a step and tells if the revision is a new one. It must never go back to an older one. */
    private boolean changes(Step step) throws Exception {
        int revision = doc.getRevision();
        int version = doc.getVersion();
        step.run();
        assertTrue("each step gives a new version", doc.getVersion() > version);
        assertTrue("the revision does not go back", doc.getRevision() >= revision);
        return doc.getRevision() != revision;
    }

    public void testOnlyASaveInTheSameFolderKeepsTheRevision() throws Exception {
        assertTrue(changes(() -> insert("Out", 100)));
        assertFalse(changes(() -> doc.save(doc.getFile())));
        assertFalse("another name", changes(() -> doc.save(new File(folder, "b.dig"))));
        assertTrue("undo after a save", changes(doc::undo));
        assertFalse(changes(() -> doc.save(doc.getFile())));
        assertTrue("redo after a save", changes(doc::redo));

        File other = new File(folder, "other");
        assertTrue(other.mkdir());
        assertTrue("another folder can have other parts", changes(() -> doc.save(new File(other, "a.dig"))));
    }

    public void testChangesFromOutsideGiveANewRevision() throws Exception {
        File sub = new File(folder, "sub.dig");
        new DocumentSession(3, null).save(sub);
        insert("sub.dig", 200);
        doc.save(doc.getFile());
        assertTrue("a subcircuit was saved", changes(() -> doc.fileSaved(sub)));

        DocumentSession second = new DocumentSession(2, doc.getFile());
        second.insertElement(second.createElement("Out", null).setPos(new Vector(100, 0)));
        second.save(second.getFile());
        assertTrue(doc.getFile().setLastModified(System.currentTimeMillis() + 5000));
        assertTrue("another program changed the file", changes(() -> assertTrue(doc.reloadIfChanged())));
        assertEquals(3, doc.getCircuit().getElements().size());
        assertFalse(changes(() -> doc.save(doc.getFile())));
    }

    private interface Step {
        void run() throws Exception;
    }
}
