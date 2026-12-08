import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import './formTabs.css'

const BUBBLE_WIDTH = 300
const MARGIN = 8

/**
 * Icône « i » et son explication, dans une bulle ouverte au survol, au clavier (focus) ou au clic (épinglée jusqu'au
 * clic suivant, à Échap ou à un clic ailleurs). La bulle est rendue hors du libellé (portail) : elle ne s'ajoute pas au
 * nom du champ, et n'est pas coupée par une modale qui défile.
 */
export default function InfoTip({ text }: { text: string }) {
  const id = useId()
  // Pas un <button> : un fieldset désactivé (lecture seule) le désactiverait, et l'aide ne s'ouvrirait plus.
  const button = useRef<HTMLSpanElement>(null)
  const [hovered, setHovered] = useState(false)
  const [focused, setFocused] = useState(false)
  const [pinned, setPinned] = useState(false)
  const [position, setPosition] = useState<{ top: number; left: number } | null>(null)
  const open = hovered || focused || pinned

  // Sous l'icône, à l'intérieur de la fenêtre.
  useLayoutEffect(() => {
    if (!open || !button.current) return
    const rect = button.current.getBoundingClientRect()
    const width = Math.min(BUBBLE_WIDTH, window.innerWidth - 2 * MARGIN)
    setPosition({
      top: rect.bottom + 6,
      left: Math.max(MARGIN, Math.min(rect.left - 12, window.innerWidth - width - MARGIN)),
    })
  }, [open])

  // Fermée par Échap, un clic ailleurs ou un défilement (la bulle ne suit pas l'icône).
  useEffect(() => {
    if (!open) return
    const close = () => {
      setPinned(false)
      setHovered(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        close()
        setFocused(false)
      }
    }
    const onPointer = (e: MouseEvent) => {
      if (!button.current?.contains(e.target as Node)) close()
    }
    document.addEventListener('keydown', onKey)
    document.addEventListener('mousedown', onPointer)
    window.addEventListener('scroll', close, true)
    return () => {
      document.removeEventListener('keydown', onKey)
      document.removeEventListener('mousedown', onPointer)
      window.removeEventListener('scroll', close, true)
    }
  }, [open])

  return (
    <>
      <span
        ref={button}
        role="button"
        tabIndex={0}
        className="ft-info"
        aria-label="Aide"
        aria-expanded={open}
        aria-describedby={open ? id : undefined}
        onMouseEnter={() => setHovered(true)}
        onMouseLeave={() => setHovered(false)}
        onFocus={() => setFocused(true)}
        onBlur={() => setFocused(false)}
        onClick={(e) => {
          // Dans un libellé : ne coche pas la case et ne place pas le curseur dans le champ.
          e.preventDefault()
          e.stopPropagation()
          setPinned((p) => !p)
        }}
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault()
            setPinned((p) => !p)
          }
        }}
      >
        <i className="bi bi-info-circle" aria-hidden="true"></i>
      </span>
      {open && createPortal(
        <span role="tooltip" id={id} className="ft-info-bubble"
          style={position ? { top: position.top, left: position.left, maxWidth: BUBBLE_WIDTH } : { visibility: 'hidden' }}>
          {text}
        </span>,
        document.body,
      )}
    </>
  )
}
