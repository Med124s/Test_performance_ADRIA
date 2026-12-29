package com.loadpilot.backend.service.execution.capacity.observation;

import java.math.BigDecimal;

/**
 * Reglages du critere d'erreurs techniques observe (sous-phase P3-ERR du mode stress V2).
 *
 * PROVISOIRES : fixes le 29/12/2026, avant la campagne de mesures M0 a M13, sur des cibles simulees seulement ; a
 * recalibrer sur une cible reelle (POINT_DE_RUPTURE_V2.md, P3-ERR). Ils ne decident rien : le critere est observe apres
 * le test et n'a aucun effet sur la V1. Toute valeur modifiee impose une nouvelle VERSION, renvoyee avec chaque
 * observation.
 */
public final class ErrorCriterionSettings {

    public static final String VERSION = "P3-ERR-1";

    /** Echelle du test A3 : logit (variabilite naturelle supposee multiplicative ; choix definitif apres la mesure M5). */
    public static final String SCALE = "LOGIT";
    /**
     * Variance de A3 : sous l'hypothese nulle, V = (1/n + 1/N) / (q(1 - q)) + kappa tau^2, q = (E + e + 1/2) / (N + n + 1).
     * Choix prudent : niveau par fenetre jamais au-dessus de alpha / T dans les cas calcules exactement ; la variance de
     * Wald le depasse sur les petits effectifs.
     */
    public static final String VARIANCE = "NULL_HYPOTHESIS";
    /** kappa : facteur de la variance de l'ecart naturel fenetre / reference ; 4 = robuste, mais moins sensible que 1. */
    public static final double KAPPA = 4.0;
    /** tau : ecart type maximal de la variabilite naturelle d'une fenetre, echelle logit ; constante du domaine, jamais estimee. */
    public static final double TAU = 0.1;
    /** alpha : probabilite maximale de fausse alerte par execution, tout le budget etant donne au critere d'erreurs. */
    public static final double ALPHA = 0.01;
    /** T : fenetres jugees au plus par execution, d'apres la duree maximale par defaut ((3 600 - 40) / 5 = 712). */
    public static final int MAX_JUDGED_WINDOWS = 712;
    /** z* = Phi^-1(1 - alpha / T) = 4,1884 pour alpha = 1 % et T = 712. */
    public static final double Z_STAR = StatMath.normalUpperQuantile(ALPHA / MAX_JUDGED_WINDOWS);
    /** A2 : queue binomiale P(X >= e | Bin(n, p)), la reference traitee comme connue (Fisher non retenu tant que D-ERR est ouverte). */
    public static final String A2_TEST = "BINOMIAL_TAIL";
    /** Seuil de A2 : Phi(-3), constante decimale (P3.8). */
    public static final BigDecimal A2_THRESHOLD = new BigDecimal("0.0013498980316300945266518147675949773778");
    /** A0 : operations minimales dans une fenetre pour la juger. */
    public static final int MIN_OPERATIONS = 20;
    /** A1 : hausse minimale du taux d'erreurs, en points de pourcentage (comparaison entiere). */
    public static final int MIN_RISE_POINTS = 1;
    /** Defaillance : au moins 1 operation sur FAILURE_DIVISOR en erreur technique (20 : 5 %). */
    public static final int FAILURE_DIVISOR = 20;
    /** A3 vrai seulement si l'ecart depasse le seuil d'au moins cette part de |Delta| (egalite comptee non significative). */
    public static final double EQUALITY_TOLERANCE = 1e-12;

    /** Premiere fenetre jugee (seconde 40) et fenetres de la reference de depart ([10 s, 40 s[, calendrier de la V1). */
    public static final int FIRST_JUDGED_WINDOW = 8;
    public static final int FIRST_REFERENCE_WINDOW = 2;
    public static final int LAST_REFERENCE_WINDOW = 7;
    /** Reference inexploitable sous 30 reponses (comme la V1) ou sous 90 % de reussites (D9). */
    public static final int REFERENCE_MIN_RESPONSES = 30;
    public static final int REFERENCE_MIN_SUCCESS_PERCENT = 90;
    /** Series : 3 fenetres vraies, au plus 2 fenetres non jugees consecutives entre deux vraies (G = 2). */
    public static final int CONFIRMATION_WINDOWS = 3;
    public static final int MAX_GAP = 2;

    private ErrorCriterionSettings() {
    }
}
