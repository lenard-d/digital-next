import { useEffect, useRef, useState } from 'react'

/**
 * Sends the content of a sheet or popover, and closes it when the core has accepted it.
 * Lock the fields while `busy`, because the close would drop newer input.
 */
export function useApply(close: () => void): { busy: boolean; apply: (send: () => Promise<boolean>) => Promise<void> } {
  const [busy, setBusy] = useState(false)
  // After Cancel or Escape the answer must not close what is open next.
  const open = useRef(false)
  useEffect(() => {
    open.current = true
    return () => void (open.current = false)
  }, [])
  const apply = async (send: () => Promise<boolean>): Promise<void> => {
    if (busy) return
    setBusy(true)
    const done = await send()
    if (!open.current) return
    setBusy(false)
    if (done) close()
  }
  return { busy, apply }
}
