import { fireEvent, screen, within } from '@testing-library/react'

// Tests : texte des info-bulles (InfoTip), ouvertes au survol puis refermées.

/** Texte de l'info-bulle contenue dans {@code element}. */
export function infoTipText(element: HTMLElement): string {
  const tip = within(element).getByRole('button', { name: 'Aide' })
  fireEvent.mouseEnter(tip)
  const text = screen.getByRole('tooltip').textContent ?? ''
  fireEvent.mouseLeave(tip)
  return text
}

/** Textes de toutes les info-bulles affichées. */
export function allInfoTipTexts(): string[] {
  return screen.queryAllByRole('button', { name: 'Aide' }).map((tip) => {
    fireEvent.mouseEnter(tip)
    const text = screen.getByRole('tooltip').textContent ?? ''
    fireEvent.mouseLeave(tip)
    return text
  })
}
