// Champ obligatoire : astérisque rouge après le libellé, ignoré des lecteurs d'écran (le champ porte aria-required).

export default function RequiredMark() {
  return <span className="pt-required" aria-hidden="true">*</span>
}

/** Légende des astérisques, une fois par formulaire. */
export function RequiredLegend() {
  return (
    <span className="pt-required-legend">
      <RequiredMark />champ obligatoire
    </span>
  )
}
