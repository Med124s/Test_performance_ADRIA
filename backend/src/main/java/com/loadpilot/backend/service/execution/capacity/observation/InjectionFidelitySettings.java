package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Reglages de l'indicateur de fidelite d'injection observe (sous-phase P4-QI du mode stress V2) :
 * Qi = operations lancees / (debit offert moyen x duree de la fenetre).
 *
 * PROVISOIRES : fixes le 30/12/2026 d'apres la sante de LoadPilot de la conception (POINT_DE_RUPTURE_V2.md, 7.3) et trois
 * executions sur cible simulee ; a recalibrer. Ils ne decident rien. Toute valeur modifiee impose une nouvelle VERSION.
 */
public final class InjectionFidelitySettings {

    public static final String VERSION = "P4-QI-1";

    /** Fenetre limitee par LoadPilot si lancees < LIMITED_RATIO x attendues - TOLERANCE_OPERATIONS. */
    public static final double LIMITED_RATIO = 0.95;
    /** Rattrapage (information) si lancees > CATCH_UP_RATIO x attendues + TOLERANCE_OPERATIONS. */
    public static final double CATCH_UP_RATIO = 1.05;
    /** Tolerance d'une operation : un creneau peut tomber de l'autre cote de la limite d'une fenetre. */
    public static final int TOLERANCE_OPERATIONS = 1;
    /** Operations attendues minimales pour juger une fenetre (en dessous, une operation pese plus de 5 %). */
    public static final int MIN_EXPECTED_OPERATIONS = 20;
    /** Consigne notee a chaque seconde d'une fenetre complete. */
    public static final int LOAD_LEVELS_PER_WINDOW = 5;
    /** Premiere fenetre de la montee : creneaux encore reserves a l'espacement de la reference (P3.4, transition). */
    public static final int TRANSITION_WINDOW = 8;

    // Indices de cause (sans verdict), seuils de la sante de LoadPilot (7.3).

    /**
     * Retard de reveil (P95) signale au-dela de max(WAKE_LAG_FLOOR_MS, WAKE_LAG_REFERENCE_PERCENT % du P95 de reference),
     * calcule en entiers (un pourcentage flottant donnerait 30 701 us au lieu de 30 700 pour 307 ms).
     */
    public static final long WAKE_LAG_FLOOR_MS = 20;
    public static final int WAKE_LAG_REFERENCE_PERCENT = 10;
    /** CPU du processus LoadPilot (% de la machine), valeur par defaut de LOADPILOT_INJECTOR_CPU_WARNING_PERCENT. */
    public static final double INJECTOR_CPU_PERCENT = 85.0;
    /** Temps en GC (% de la fenetre). */
    public static final double GC_PERCENT = 10.0;
    /** Fenetres de la reference de depart, dont le P95 (le plus haut) sert au seuil du retard de reveil. */
    public static final int FIRST_REFERENCE_WINDOW = 2;
    public static final int LAST_REFERENCE_WINDOW = 7;

    private InjectionFidelitySettings() {
    }
}
