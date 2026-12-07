package com.loadpilot.backend.enums;

/** Format du corps de la requete de connexion du mode Session. */
public enum LoginBodyFormat {
    /** Corps JSON envoye tel quel, variables ${...} remplacees (defaut). */
    JSON,
    /** Champs du JSON envoyes en application/x-www-form-urlencoded (formulaire de connexion). */
    FORM
}
