import { isAutoSaveFile, useStore, type DocState } from './store'

/**
 * The user's folder that a circuit belongs to, with the separator at its end.
 * The folder of the bundled examples does not count: a new circuit cannot be saved there.
 */
export function folderOf(d: DocState | undefined): string | undefined {
  const file = d?.snapshot.file
  if (!file) return d?.folder
  return isAutoSaveFile(file, useStore.getState().examplesFolder, true) ? file.replace(/[^\\/]*$/, '') : undefined
}
