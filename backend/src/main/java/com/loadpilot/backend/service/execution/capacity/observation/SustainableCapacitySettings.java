package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Reglages de la capacite maximale soutenable observee (sous-phase CAP-OBS du mode stress V2) : synthese des fenetres
 * deja jugees, sans detecteur statistique nouveau. La saturation garde ses propres reglages (SaturationSettings).
 *
 * Les deux regles deterministes ajoutees (latence severe, refus) reprennent les seuils de la V1, RECOPIES ici et non
 * importes : la V1 garde les siens, et cette observation ne lit jamais ses verdicts. PROVISOIRES (30/12/2026), a
 * reprendre avec les detecteurs complets de P3b. Toute valeur modifiee impose une nouvelle VERSION.
 */
public final class SustainableCapacitySettings {

    /** CAP-2 (01/01/2027) : saturation (SAT-OBS) ajoutee comme cinquieme critere. */
    public static final String VERSION = "CAP-2";

    /** Latence severe : P95 de la fenetre > LATENCY_FACTOR x P95 de reference et > reference + LATENCY_MARGIN_MS (seuils de la V1). */
    public static final long LATENCY_FACTOR = 3;
    public static final long LATENCY_MARGIN_MS = 200;
    /** Reponses minimales pour juger la latence d'une fenetre. */
    public static final int MIN_LATENCY_SAMPLES = 20;
    /** Refus : 429, 502 a 504, delais depasses et connexions refusees >= 1 / REFUSAL_DIVISOR des operations (5 %, seuil de la V1). */
    public static final int REFUSAL_DIVISOR = 20;
    /** Operations minimales pour juger les refus d'une fenetre. */
    public static final int MIN_OPERATIONS = 20;
    /** Fenetres de la reference de depart ; le plus haut de leurs P95 sert de P95 de reference. */
    public static final int FIRST_REFERENCE_WINDOW = 2;
    public static final int LAST_REFERENCE_WINDOW = 7;
    public static final int FIRST_JUDGED_WINDOW = 8;

    private SustainableCapacitySettings() {
    }
}
