# Digital Next

Desktop interface for the Digital logic simulator. Electron, React, TypeScript and Vite in front,
Digital's unchanged Java core as a sidecar process behind. See [../PLAN.md](../PLAN.md),
[../FEATURES.md](../FEATURES.md) and [../REDESIGN.md](../REDESIGN.md).

## Create a subcircuit from a selection

Save a copy of the circuit. Select the parts, run "Create subcircuit from selection" in the command
palette and enter a new name. Digital Next writes the block beside the parent. Undo restores the
parent in one step and keeps the new file.

You can include logic, registers, counters, flip-flops, dual-port block RAM and existing subcircuits.
Clocks stay in the parent because Digital treats a clock inside a block as an input. The editor lists
the parts it kept, including inputs, outputs and tests. Existing labels can still connect wires through
tunnels. The editor uses direct wires where it can verify the connections.

Keep program memory, program counters, registers marked as probes and shared-bus RAM outside the
selection. Parts can read a tri-state output, such as a ROM instruction, when all selected contacts on that
wire are inputs. A nested block can also read a shared bus under the same condition.
The editor refuses to move a bidirectional connection or a driver of a shared bus across the boundary.

## Layout

| Path | Owns |
|---|---|
| `src/main` | Electron main process: window, native menu, dialogs, files, sidecar process |
| `src/preload` | The only bridge between page and system (`window.dn`) |
| `src/shared` | Command list and interface strings (German, English) used by main and renderer |
| `src/renderer/src/canvas` | Drawing surface: pan, zoom, selection, gestures, wire drawing, placing |
| `src/renderer/src/palette`, `inspector`, `panels`, `analysis`, `shell` | Sidebars, bottom panel, sheets |
| `../src/main/java/de/neemann/digital/next` | Java sidecar: JSON protocol over the core |

## Commands

```sh
pnpm install
node scripts/build-sidecar.mjs      # builds ../target/Digital.jar and copies it with the examples
node scripts/build-runtime.mjs      # trimmed Java runtime for this machine (jlink)
pnpm dev                            # development (needs JAVA_HOME or Java 25)
pnpm typecheck
pnpm test:e2e                       # UI tests; runs off screen, never takes the focus
SHOTS=1 npx playwright test tests/screenshots.spec.ts   # writes ../docs/screenshots/after
pnpm dist:mac                       # dist/mac-arm64/Digital Next.app (ad-hoc signed)
node scripts/build-runtime.mjs linux-x64 && pnpm dist:linux   # AppImage and .deb (cross-build)
node scripts/build-runtime.mjs windows-x64 && pnpm dist:win   # NSIS installer (cross-build)
scripts/compat-check.sh <Digital.jar v0.31> <out> <folder>...  # compatibility with the original
```

`pnpm test:e2e` marks the development Electron as a background app (`LSUIElement`), so
`pnpm dev` then also runs without a Dock icon. Run `pnpm install --force` to undo that.
