// Captures d'écran du formulaire d'application (avant / après une évolution visuelle), avec Playwright.
//
//   node scripts/capture-ui.mjs <dossier de sortie>
//
// Prérequis : frontend (http://localhost:3000), backend et Keycloak démarrés ; compte Testeur ou Super administrateur
// dans perftest-frontend/.env.e2e.local (ignoré par Git) :
//   E2E_USERNAME=…
//   E2E_PASSWORD=…
//   E2E_BASE_URL=http://localhost:3000     (facultatif)
//   E2E_APPLICATION=Nom d'une application  (facultatif : sinon la première de la liste)
// Rien n'est enregistré : la modale est fermée sans « Enregistrer », et la validation n'est montrée que sur un
// formulaire vide, refusé avant tout envoi. Le mot de passe n'est jamais affiché.
import { chromium } from 'playwright'
import { existsSync, mkdirSync, readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const envFile = join(root, '.env.e2e.local')
if (!existsSync(envFile)) {
  console.error('Fichier .env.e2e.local absent : indiquez E2E_USERNAME et E2E_PASSWORD (voir l\'en-tête du script).')
  process.exit(1)
}
const env = Object.fromEntries(readFileSync(envFile, 'utf8').split(/\r?\n/)
  .map((line) => line.trim()).filter((line) => line && !line.startsWith('#') && line.includes('='))
  .map((line) => [line.slice(0, line.indexOf('=')).trim(), line.slice(line.indexOf('=') + 1).trim()]))
if (!env.E2E_USERNAME || !env.E2E_PASSWORD) {
  console.error('E2E_USERNAME et E2E_PASSWORD sont obligatoires dans .env.e2e.local.')
  process.exit(1)
}
const base = (env.E2E_BASE_URL || 'http://localhost:3000').replace(/\/+$/, '')
const out = resolve(process.argv[2] || join(root, 'captures'))
mkdirSync(out, { recursive: true })

const browser = await chromium.launch()
// Fenêtre haute : la modale (90 % de la hauteur) tient sans défilement interne.
const page = await browser.newPage({ viewport: { width: 1280, height: 2400 }, locale: 'fr-FR' })
let shots = 0
const dialog = () => page.getByRole('dialog')
async function shot(name) {
  await page.waitForTimeout(250)
  await dialog().screenshot({ path: join(out, `${String(++shots).padStart(2, '0')}-${name}.png`) })
  console.log('capture', `${String(shots).padStart(2, '0')}-${name}.png`)
}

try {
  // Connexion Keycloak.
  await page.goto(`${base}/applications`)
  await page.locator('input[name="username"]').waitFor({ timeout: 30_000 })
  await page.fill('input[name="username"]', env.E2E_USERNAME)
  await page.fill('input[name="password"]', env.E2E_PASSWORD)
  await page.click('#kc-login')
  await page.waitForURL((url) => url.href.startsWith(base), { timeout: 30_000 })
  await page.goto(`${base}/applications`)

  // Ajout : formulaire vide, validation montrée (refusée avant tout envoi).
  await page.getByRole('button', { name: /Ajouter une application/ }).first().click()
  await shot('ajout-general')
  await dialog().getByRole('button', { name: /Tester et ajouter/ }).click()
  await shot('ajout-general-erreurs')
  await page.getByRole('button', { name: 'Fermer' }).click()

  // Modification : chaque onglet, puis chaque famille de types d'authentification et la protection CSRF.
  const row = env.E2E_APPLICATION ? page.getByRole('row', { name: new RegExp(env.E2E_APPLICATION) }) : page
  await row.getByTitle('Modifier').first().click()
  await shot('modifier-general')
  await page.getByRole('tab', { name: /Authentification/ }).click()
  await shot('modifier-authentification')
  for (const [type, name] of [['Jeton Bearer', 'bearer'], ['Connexion auto', 'connexion-auto'], ['Session', 'session'], ['OAuth2', 'oauth2']]) {
    // Dans le groupe des types : le nom accessible du bouton ne se réduit pas à son libellé (icône).
    await dialog().getByRole('radiogroup', { name: 'Type d’authentification' }).getByRole('radio', { name: type }).click()
    await shot(`authentification-${name}`)
  }
  const csrf = page.getByRole('switch', { name: /Protection CSRF/ })
  if (!(await csrf.isChecked())) await csrf.check()
  await shot('authentification-oauth2-csrf')
  // Une explication ouverte : info-bulle de la portée du jeton CSRF.
  const scopeTip = page.locator('#csrf-scope-label').getByRole('button', { name: 'Aide' })
  if (await scopeTip.count()) {
    await scopeTip.hover()
    await shot('authentification-infobulle-ouverte')
    await page.mouse.move(0, 0)
  }
  await page.getByRole('tab', { name: /Réseau/ }).click()
  await shot('modifier-reseau')
  await page.getByRole('tab', { name: /Monitoring/ }).click()
  await shot('modifier-monitoring')
  await page.getByRole('button', { name: 'Fermer' }).click()
} finally {
  await browser.close()
}
console.log(`${shots} captures dans ${out}`)
