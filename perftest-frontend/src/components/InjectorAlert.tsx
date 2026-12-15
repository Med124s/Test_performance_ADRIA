import { BackendInjectorStatus } from '../types/backendContracts'

// Alerte du suivi en direct quand LoadPilot lui-même sature (CPU au-delà du seuil) ; rien sinon.

export default function InjectorAlert({ injector }: { injector?: BackendInjectorStatus | null }) {
  if (!injector?.overloaded || !injector.warning) return null
  return (
    <div className="pt-alert-banner danger mb-3" role="alert" data-testid="injector-alert">
      <i className="bi bi-exclamation-triangle-fill" aria-hidden="true"></i>
      <span>{injector.warning}</span>
    </div>
  )
}
