import { afterEach, describe, expect, it } from 'vitest'
import { folderOf } from './folder'
import { useStore, type DocState } from './store'

const doc = (file: string | null, folder?: string): DocState => ({ snapshot: { file }, folder }) as unknown as DocState

describe('the folder of a circuit', () => {
  afterEach(() => useStore.setState({ examplesFolder: null }))

  it('is the folder of its file', () => {
    expect(folderOf(doc('/home/me/uni/Half.dig'))).toBe('/home/me/uni/')
    expect(folderOf(doc('C:\\uni\\Half.dig'))).toBe('C:\\uni\\')
  })

  it('is kept by a circuit without a file', () => {
    expect(folderOf(doc(null, '/home/me/uni/'))).toBe('/home/me/uni/')
    expect(folderOf(doc(null))).toBeUndefined()
    expect(folderOf(undefined)).toBeUndefined()
  })

  it('is never the folder of the bundled examples', () => {
    useStore.setState({ examplesFolder: '/app/examples' })
    expect(folderOf(doc('/app/examples/combinatorial/FullAdder.dig'))).toBeUndefined()
  })
})
