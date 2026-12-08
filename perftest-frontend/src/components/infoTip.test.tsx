import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import InfoTip from './InfoTip'

describe('Info-bulle (ⓘ)', () => {
  it('ouverte au survol, refermée en sortant', () => {
    render(<InfoTip text="Explication courte." />)
    const tip = screen.getByRole('button', { name: 'Aide' })
    expect(screen.queryByRole('tooltip')).toBeNull()
    fireEvent.mouseEnter(tip)
    expect(screen.getByRole('tooltip').textContent).toBe('Explication courte.')
    expect(tip).toHaveAttribute('aria-describedby', screen.getByRole('tooltip').id)
    fireEvent.mouseLeave(tip)
    expect(screen.queryByRole('tooltip')).toBeNull()
  })

  it('clic : épinglée jusqu’au clic suivant, à Échap ou à un clic ailleurs', () => {
    render(<><InfoTip text="Explication." /><p>ailleurs</p></>)
    const tip = screen.getByRole('button', { name: 'Aide' })
    fireEvent.click(tip)
    fireEvent.mouseLeave(tip)
    expect(screen.getByRole('tooltip')).toBeInTheDocument()
    fireEvent.click(tip)
    expect(screen.queryByRole('tooltip')).toBeNull()

    fireEvent.click(tip)
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(screen.queryByRole('tooltip')).toBeNull()

    fireEvent.click(tip)
    fireEvent.mouseDown(screen.getByText('ailleurs'))
    expect(screen.queryByRole('tooltip')).toBeNull()
  })

  it('clavier : ouverte au focus, Entrée l’épingle', () => {
    render(<InfoTip text="Au clavier." />)
    const tip = screen.getByRole('button', { name: 'Aide' })
    fireEvent.focus(tip)
    expect(screen.getByRole('tooltip')).toBeInTheDocument()
    fireEvent.keyDown(tip, { key: 'Enter' })
    fireEvent.blur(tip)
    expect(screen.getByRole('tooltip')).toBeInTheDocument()
  })

  it('dans un libellé : ne coche pas la case, et la bulle ne s’ajoute pas au nom du champ', () => {
    render(
      <>
        <input type="checkbox" id="opt" />
        <label htmlFor="opt">Option<InfoTip text="Longue explication de l’option." /></label>
      </>,
    )
    fireEvent.click(screen.getByRole('button', { name: 'Aide' }))
    expect(screen.getByRole('tooltip')).toBeInTheDocument()
    expect(screen.getByRole('checkbox')).not.toBeChecked()
    expect(screen.getByLabelText(/^Option/)).toBe(screen.getByRole('checkbox'))
    expect(screen.queryByLabelText(/Longue explication/)).toBeNull()
  })
})
