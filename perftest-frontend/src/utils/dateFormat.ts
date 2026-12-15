import { inUserZone } from './userTimezone'

/** Date et heure courtes dans le fuseau de l'utilisateur : « 11/10/2026 08:00 » (avec secondes si `seconds`). */
export function formatDate(iso: string, options: { seconds?: boolean } = {}): string {
  const d = new Date(iso)
  if (isNaN(d.getTime())) return iso
  const time: Intl.DateTimeFormatOptions = options.seconds
    ? { hour: '2-digit', minute: '2-digit', second: '2-digit' }
    : { hour: '2-digit', minute: '2-digit' }
  return d.toLocaleDateString('fr-FR', inUserZone()) + ' ' + d.toLocaleTimeString('fr-FR', inUserZone(time))
}

/** Durée de pause : « 1 min 05 s », « 42 s ». */
export function formatPause(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000))
  const min = Math.floor(total / 60)
  const sec = total % 60
  return min > 0 ? `${min} min ${String(sec).padStart(2, '0')} s` : `${sec} s`
}

/** Heure de lancement dans le fuseau de l’utilisateur : « à 14:32 » le jour même, sinon « le 12/12/2026 à 14:32 ». */
export function formatStartedAt(iso: string, now: Date = new Date()): string {
  const d = new Date(iso)
  if (isNaN(d.getTime())) return ''
  const day = (x: Date) => x.toLocaleDateString('fr-FR', inUserZone())
  const time = d.toLocaleTimeString('fr-FR', inUserZone({ hour: '2-digit', minute: '2-digit' }))
  return day(d) === day(now) ? `à ${time}` : `le ${day(d)} à ${time}`
}
