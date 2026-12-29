export type WireReading = { name: string; bits: number; value: string; floating: string }

/** Keep all 64 bits. Z marks a floating bit, which has no numeric value. */
export function wireNumber({ bits, value, floating }: WireReading) {
  const number = BigInt(value)
  const mask = BigInt(floating)
  const binary = number.toString(2).padStart(bits, '0')
  if (mask !== 0n) {
    const digits = [...binary].map((bit, i) => mask & (1n << BigInt(bits - i - 1)) ? 'Z' : bit)
    return { binary: digits.join('') }
  }
  return {
    binary,
    hex: '0x' + number.toString(16).toUpperCase().padStart(Math.ceil(bits / 4), '0'),
    decimal: number.toString(),
    signed: BigInt.asIntN(bits, number).toString(),
  }
}
