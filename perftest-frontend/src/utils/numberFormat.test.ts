import { describe, expect, it } from 'vitest'
import { formatShare } from './numberFormat'

const spaces = (s: string) => s.replace(/[  ]/g, ' ')

describe('formatShare', () => {
  it('part arrondie au dixième, jamais 0 % ni 100 % quand ce n’est pas exact', () => {
    expect(spaces(formatShare(24, 14_820))).toBe('0,2 %')
    expect(spaces(formatShare(4073, 4095))).toBe('99,5 %')
    expect(spaces(formatShare(9999, 10_000))).toBe('99,9 %')
    expect(spaces(formatShare(1, 100_000))).toBe('< 0,1 %')
    expect(formatShare(0, 10)).toBe('0 %')
    expect(formatShare(10, 10)).toBe('100 %')
    expect(formatShare(0, 0)).toBe('—')
  })
})
