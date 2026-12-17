// Erreurs aléatoires sur les lectures (ERROR_RATE_READS, voir config.js) — bruit d'erreurs pour les essais
// de référence du mode stress (R6) sans créer de données de démo. Désactivées par défaut : les lectures
// répondent alors exactement comme avant (aucun tirage, aucune métrique en plus).
//
// Mêmes taux que les écritures (ERROR_RATE, CONFLICT_RATE, SERVER_ERROR_RATE), tirés après la validation
// de l'authentification : un 401 reste déterministe.

/** Routes de lecture métier concernées ; l'authentification, CSRF, la santé et les démos ne le sont jamais. */
export const READ_ERROR_ROUTES = ['/api/account/balance', '/api/agent/history']

/**
 * Renvoie simulate(req, res) : true si une erreur simulée a été envoyée (le handler s'arrête), false sinon.
 * onError(route, status) est appelé pour chaque erreur envoyée (compteur Prometheus).
 */
export function createReadErrorSimulator(config, { random = Math.random, onError = () => {} } = {}) {
  if (!config.reads) return () => false
  return (req, res) => {
    const r = random()
    let status = null
    if (r < config.conflict409Probability) status = 409
    else if (r < config.conflict409Probability + config.serverError500Probability) status = 500
    if (status === null) return false
    onError(req.path, status)
    res.status(status).json({
      success: false,
      error: status === 409 ? 'Lecture en conflit (simulation ERROR_RATE_READS).' : 'Erreur interne simulée (ERROR_RATE_READS).',
    })
    return true
  }
}
