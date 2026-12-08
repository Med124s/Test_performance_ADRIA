// Champ obligatoire : astérisque rouge après le libellé, ignoré des lecteurs d'écran (le champ porte aria-required).

export default function RequiredMark() {
  return <span className="pt-required" aria-hidden="true">*</span>
}

/** Champ facultatif : mention discrète après le libellé. */
export function Optional() {
  return <span className="pt-optional">optionnel</span>
}

/** Légende des astérisques, une fois par formulaire. */
export function RequiredLegend() {
  return (
    <span className="pt-required-legend">
      <RequiredMark />champ obligatoire
    </span>
  )
}
