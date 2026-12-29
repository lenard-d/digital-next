const SUPER: Record<string, string> = { '0': '⁰', '1': '¹', '2': '²', '3': '³', '4': '⁴', '5': '⁵', '6': '⁶', '7': '⁷', '8': '⁸', '9': '⁹', '+': '⁺', '-': '⁻', n: 'ⁿ' }
const SUB = '₀₁₂₃₄₅₆₇₈₉'

/** A signal name as it is written on paper: `Z_1^{n+1}` becomes Z₁ⁿ⁺¹. Other text stays as it is. */
export function signalName(name: string): string {
  const parts = /^([^_^]+)(?:_(\d+|\{\d+\}))?(?:\^([\dn+-]|\{[\dn+-]+\}))?$/.exec(name)
  if (!parts) return name
  const inner = (s = ''): string[] => [...s.replace(/[{}]/g, '')]
  return parts[1] + inner(parts[2]).map((c) => SUB[Number(c)]).join('') + inner(parts[3]).map((c) => SUPER[c]).join('')
}
