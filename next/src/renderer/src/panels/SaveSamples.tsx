import { useState } from 'react'
import { t } from '../../../shared/i18n'
import { core, dn } from '../api'
import { toast } from '../store'
import { useValuesStore, type Recording } from './values'

export function SaveSamples({ docId, recording }: { docId: number; recording: Recording }): React.JSX.Element {
  const [busy, setBusy] = useState(false)
  async function save(): Promise<void> {
    setBusy(true)
    try {
      const path: string | null = await dn.saveDialog({
        defaultPath: 'timing.csv',
        filters: [{ name: 'CSV', extensions: ['csv'] }],
      })
      if (!path) return
      // Appending rows keeps the same names array. A new run replaces it and the signal formats.
      if (useValuesStore.getState().byDoc[docId]?.names !== recording.names) {
        toast(t('samplesChanged'), 'error')
        return
      }
      await core('sim.saveCsv', { docId, path, rows: recording.rows })
      toast(t('savedTo', path.split(/[\\/]/).pop()!))
    } catch {
      toast(t('samplesFailed'), 'error')
    } finally {
      setBusy(false)
    }
  }

  return (
    <button type="button" style={{ whiteSpace: 'nowrap' }} disabled={busy || !recording.rows.length} title={t('sampleCount', recording.rows.length)}
      onClick={() => void save()}>
      {t('saveSamples')}
    </button>
  )
}
