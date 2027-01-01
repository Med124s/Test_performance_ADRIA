package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Reglages du critere de saturation en observation (sous-phase SAT-OBS du mode stress V2, POINT_DE_RUPTURE_V2.md 4.2 et
 * P3.6). PROVISOIRES (31/12/2026), a recalibrer sur des cibles reelles. Toute valeur modifiee impose une nouvelle VERSION.
 *
 * Ecart valide le 31/12/2026 : la charge presentee doit varier d'au moins MIN_LOAD_VARIATION_RPS sur le bloc, sans le
 * terme "20 % de sa moyenne" de la conception, qui rendait la saturation non jugeable au-dela d'environ 125 x la vitesse
 * de montee (le bloc ne couvre que 25 x la vitesse).
 */
public final class SaturationSettings {

    public static final String VERSION = "SAT-1";

    /** Premiere fenetre jugeable : le bloc [k - 5, k] commence a la fenetre 8. */
    public static final int FIRST_JUDGED_WINDOW = 13;
    public static final int FIRST_RAMP_WINDOW = 8;
    public static final int BLOCK_WINDOWS = 6;
    /** Verdict vrai : pente du traite sur la charge presentee alignee < MAX_SLOPE et efficacite de la fenetre < MAX_EFFICIENCY. */
    public static final double MAX_SLOPE = 0.5;
    public static final double MAX_EFFICIENCY = 0.9;
    /** Resultats minimaux par fenetre du bloc (hors NOT_SENT et INTERRUPTED). */
    public static final int MIN_RESULTS = 20;
    /** Variation minimale de la charge presentee alignee sur le bloc (max - min), en req/s. */
    public static final double MIN_LOAD_VARIATION_RPS = 10.0;
    /**
     * Indice "file qui se remplit" : pente de "en vol / charge presentee alignee" sur le bloc > QUEUE_STD_ERRORS erreurs
     * standard. Ecart a la conception (pente des requetes en vol seules), qui etait vraie sur toute montee saine.
     */
    public static final double QUEUE_STD_ERRORS = 3.0;
    /** Garde-fou des requetes auxiliaires : part > AUXILIARY_SHARE_FLOOR et variation > AUXILIARY_VARIATION_RATIO x sa valeur haute. */
    public static final double AUXILIARY_SHARE_FLOOR = 0.05;
    public static final double AUXILIARY_VARIATION_RATIO = 0.2;
    /** Points minimaux de part et d'autre du point de rupture de pente (ajustement en deux segments). */
    public static final int MIN_SEGMENT_POINTS = 2;

    private SaturationSettings() {
    }
}
