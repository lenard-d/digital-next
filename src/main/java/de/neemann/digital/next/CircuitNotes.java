/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

/** An optional companion file. Never add annotations to the simulation model or the circuit XML. */
final class CircuitNotes {
    private static final int MAX_BYTES = 1024 * 1024;

    private CircuitNotes() {
    }

    static void register(Sidecar sidecar, Map<String, Sidecar.Handler> handlers) {
        handlers.put("notes.read", p -> read(path(sidecar.doc(p), p)));
        handlers.put("notes.write", p -> write(path(sidecar.editable(p), p), p));
    }

    private static Path path(DocumentSession doc, JSONObject params) throws IOException {
        File file = doc.getFile();
        if (file == null || !file.getPath().equals(params.getString("file")))
            throw new IOException("The circuit file changed.");
        Path path = file.toPath().resolveSibling(file.getName() + ".notes.json");
        if (Files.isSymbolicLink(path))
            throw new IOException("Cannot use a link as a notes file.");
        return path;
    }

    private static JSONObject read(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
            return result(new JSONArray(), null);
        if (!Files.isRegularFile(path) || Files.size(path) > MAX_BYTES)
            throw new IOException("Invalid notes file.");
        byte[] bytes = Files.readAllBytes(path);
        JSONObject data = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (data.getInt("version") != 1)
            throw new IOException("Unsupported notes version.");
        return result(validate(data.getJSONArray("notes")), bytes);
    }

    private static JSONArray validate(JSONArray notes) throws IOException {
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.getJSONObject(i);
            String text = note.getString("text");
            if (text.trim().isEmpty() || text.length() > 2000)
                throw new IOException("Invalid note text.");
            checkPoint(note);
            if (note.has("arrow"))
                checkPoint(note.getJSONObject("arrow"));
        }
        return notes;
    }

    private static void checkPoint(JSONObject point) throws IOException {
        for (String key : new String[]{"x", "y"}) {
            Object value = point.get(key);
            if (!(value instanceof Integer) || Math.abs((long) (Integer) value) > 10000000)
                throw new IOException("Invalid note position.");
        }
    }

    private static JSONObject write(Path path, JSONObject params) throws IOException {
        JSONArray notes = validate(params.getJSONArray("notes"));
        byte[] bytes = new JSONObject().put("version", 1).put("notes", notes)
                .toString(2).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES)
            throw new IOException("Notes exceed 1 MiB.");
        if (params.isNull("previous")) {
            // Moving without REPLACE_EXISTING protects a file created since the last read.
            Path tmp = Files.createTempFile(path.toAbsolutePath().getParent(), ".notes-", ".tmp");
            try {
                Files.write(tmp, bytes);
                Files.move(tmp, path);
            } catch (FileAlreadyExistsException ex) {
                return new JSONObject().put("conflict", true);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } else {
            byte[] expected = Base64.getDecoder().decode(params.getString("previous"));
            if (SafeFile.write(path.toFile(), out -> out.write(bytes), expected) == null)
                return new JSONObject().put("conflict", true);
        }
        return result(notes, bytes);
    }

    private static JSONObject result(JSONArray notes, byte[] bytes) {
        return new JSONObject().put("notes", notes)
                .put("previous", bytes == null ? JSONObject.NULL : Base64.getEncoder().encodeToString(bytes));
    }
}
