import { describe, expect, it } from 'vitest'
import { formatDate, formatPause, formatStartedAt } from './dateFormat'
import { inUserZone, setUserTimezone } from './userTimezone'

// formatDate donne le même résultat que les anciennes fonctions locales des pages.

/** Anciennes implémentations, recopiées telles quelles pour la comparaison. */
const oldFormatDate = (iso: string) => {
  const d = new Date(iso)
  if (isNaN(d.getTime())) return iso
  return d.toLocaleDateString('fr-FR', inUserZone()) + ' ' + d.toLocaleTimeString('fr-FR', inUserZone({ hour: '2-digit', minute: '2-digit' }))
}
const oldFormatDateWithSeconds = (iso: string) => {
  const d = new Date(iso)
  if (isNaN(d.getTime())) return iso
  return d.toLocaleDateString('fr-FR', inUserZone()) + ' ' + d.toLocaleTimeString('fr-FR', inUserZone({ hour: '2-digit', minute: '2-digit', second: '2-digit' }))
}

const SAMPLES = ['2026-10-11T08:00:15Z', '2026-01-01T00:00:00Z', '2026-12-31T23:59:59.999Z', '2026-03-29T01:30:00Z']

describe('formatDate (commune)', () => {
  for (const zone of [null, 'Africa/Casablanca', 'America/New_York', 'Asia/Tokyo']) {
    it(`identique aux anciennes copies — fuseau ${zone ?? 'du navigateur'}`, () => {
      setUserTimezone(zone)
      for (const iso of SAMPLES) {
        expect(formatDate(iso)).toBe(oldFormatDate(iso))
        expect(formatDate(iso, { seconds: true })).toBe(oldFormatDateWithSeconds(iso))
      }
    })
  }

  it('format attendu ; date illisible renvoyée telle quelle', () => {
    setUserTimezone('UTC')
    expect(formatDate('2026-10-11T08:00:15Z')).toBe('11/10/2026 08:00')
    expect(formatDate('2026-10-11T08:00:15Z', { seconds: true })).toBe('11/10/2026 08:00:15')
    expect(formatDate('pas une date')).toBe('pas une date')
    expect(formatDate('')).toBe('')
  })
})

describe('suivi en direct : pause et heure de lancement', () => {
  it('durée de pause : secondes, puis minutes et secondes sur deux chiffres', () => {
    expect(formatPause(42_400)).toBe('42 s')
    expect(formatPause(65_000)).toBe('1 min 05 s')
    expect(formatPause(-5)).toBe('0 s')
  })

  it('heure seule le jour même, date et heure sinon, dans le fuseau de l’utilisateur', () => {
    setUserTimezone('UTC')
    expect(formatStartedAt('2026-12-15T14:32:10Z', new Date('2026-12-15T18:00:00Z'))).toBe('à 14:32')
    expect(formatStartedAt('2026-12-14T23:50:00Z', new Date('2026-12-15T08:00:00Z'))).toBe('le 14/12/2026 à 23:50')
    // 23:50 UTC est déjà le lendemain à Tokyo.
    setUserTimezone('Asia/Tokyo')
    expect(formatStartedAt('2026-12-14T23:50:00Z', new Date('2026-12-15T08:00:00Z'))).toBe('à 08:50')
    expect(formatStartedAt('pas une date')).toBe('')
    setUserTimezone(null)
  })
})
