package com.loadpilot.backend.service.report.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;

/** Rapport PDF d'un test de stress : mode, point de rupture, reperes du graphique et conclusion. */
class StressReportPdfTest {

    /** Texte de tout le PDF, espaces et retours normalises. */
    private static String text(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        PdfTextExtractor extractor = new PdfTextExtractor(reader);
        StringBuilder out = new StringBuilder();
        for (int page = 1; page <= reader.getNumberOfPages(); page++) out.append(extractor.getTextFromPage(page)).append(' ');
        reader.close();
        return out.toString().replaceAll("[\\s\\u00A0\\u202F]+", " ");
    }

    @Test
    void stressReport_showsTheModeTheBreakpointAndItsMarkers() throws Exception {
        String text = text(new ReportPdfWriter().write(ReportPdfSamples.stressData()));

        assertThat(text).contains("Point de rupture (montée automatique, +1 req/s par seconde)");
        // Precision du debut de la rupture : la montee pendant une fenetre de 5 s.
        assertThat(text).contains("Précision").contains("± 5 req/s (montée de +1 req/s par seconde, fenêtres de 5 s)");
        assertThat(text).contains("Utilisateurs virtuels (pic)").doesNotContain("Ramp-up");
        assertThat(text).contains("Point de rupture vers 182 req/s offertes");
        assertThat(text).contains("Mesure au début de l’anomalie").contains("temps de réponse (P95)");
        // Synthese en tete du resultat ; precision collee a la valeur ; P95 rapporte a la reference ; debit en % de l'offert.
        assertThat(text).contains("L'application tient jusqu'à environ 182 req/s (± 5 req/s) avec 57 utilisateurs virtuels. "
                + "Au-delà, les temps de réponse sont multipliés par 4,1 (P95 1 240 ms contre 300 ms à la mesure de référence).");
        assertThat(text).contains("182 req/s offertes (± 5 req/s)").contains("1 240 ms, ×4,1 la référence (300 ms)")
                .contains("171,5 req/s, soit 93 % des 184 req/s offertes en moyenne sur la fenêtre");
        // Precision suffisante (± 5 pour 182 req/s) : pas d'alerte.
        assertThat(text).doesNotContain("Précision faible");
        // Libelles des graphiques dessines dans l'image : seule la note qui les explique est du texte.
        assertThat(text).contains("Zone verte : mesure de référence");
        // Pas de tableau de seuils : sans objet en mode stress.
        assertThat(text).doesNotContain("Seuil de réussite");
        // Protection CSRF : requetes de recuperation du jeton ajoutees au debit offert.
        assertThat(text).contains("Protection CSRF : 1 200 requêtes de récupération du jeton. Ces requêtes ne comptent pas dans les résultats. "
                + "Pendant la montée, elles se sont ajoutées au débit offert à la cible.");
    }

    @Test
    void csrfNote_sameTextAsTheReportPage() {
        assertThat(ReportPdfWriter.csrfNote(null, false)).isNull();
        assertThat(ReportPdfWriter.csrfNote(new com.loadpilot.backend.dto.response.CsrfCountersResponse(0, 0, 0), true)).isNull();
        assertThat(ReportPdfWriter.csrfNote(new com.loadpilot.backend.dto.response.CsrfCountersResponse(1, 1, 1), false))
                .isEqualTo("Protection CSRF : 1 requête de récupération du jeton, dont 1 sans jeton ; 1 jeton renouvelé après un refus 403. "
                        + "Ces requêtes ne comptent pas dans les résultats.");
    }

    @Test
    void sessionNote_sameTextAsTheReportPage() {
        assertThat(ReportPdfWriter.sessionNote(null, false)).isNull();
        assertThat(ReportPdfWriter.sessionNote(new com.loadpilot.backend.dto.response.SessionCountersResponse(0, 0, 0), true)).isNull();
        assertThat(ReportPdfWriter.sessionNote(new com.loadpilot.backend.dto.response.SessionCountersResponse(26, 1, 3), false))
                .isEqualTo("Mode Session : 26 requêtes de connexion, dont 1 connexion échouée ; 3 reconnexions après une session expirée. "
                        + "Ces requêtes ne comptent pas dans les résultats.");
        assertThat(ReportPdfWriter.sessionNote(new com.loadpilot.backend.dto.response.SessionCountersResponse(1, 0, 0), true))
                .isEqualTo("Mode Session : 1 requête de connexion. Ces requêtes ne comptent pas dans les résultats. "
                        + "Pendant la montée, elles se sont ajoutées au débit offert à la cible.");
    }

    @Test
    void authTokenNote_sameTextAsTheReportPage() {
        assertThat(ReportPdfWriter.authTokenNote(null, false)).isNull();
        assertThat(ReportPdfWriter.authTokenNote(new com.loadpilot.backend.dto.response.AuthTokenCountersResponse(7, 1, 4, 1), false))
                .isEqualTo("Jeton de l'application : 7 demandes de jeton, dont 1 échouée ; 4 jetons renouvelés avant expiration ; "
                        + "1 jeton renouvelé après un refus 401. Ces requêtes ne comptent pas dans les résultats.");
        // Une seule demande, faite avant la montee : rien ne s'est ajoute au debit offert.
        assertThat(ReportPdfWriter.authTokenNote(new com.loadpilot.backend.dto.response.AuthTokenCountersResponse(1, 0, 0, 0), true))
                .isEqualTo("Jeton de l'application : 1 demande de jeton. Ces requêtes ne comptent pas dans les résultats.");
        assertThat(ReportPdfWriter.authTokenNote(new com.loadpilot.backend.dto.response.AuthTokenCountersResponse(3, 0, 2, 0), true))
                .endsWith("Pendant la montée, elles se sont ajoutées au débit offert à la cible.");
    }

    @Test
    void chartMarkers_baselineBand_onset_andConfirmation() {
        var markers = ReportPdfWriter.stressMarkers(ReportPdfSamples.stressData().report().stress());

        assertThat(markers).extracting(m -> m.label().replaceAll("[\\u00A0\\u202F]", " "))
                .containsExactly("Mesure de référence", "Début de la rupture (182 req/s)", "Rupture confirmée");
        assertThat(markers.get(0).band()).isTrue();
        assertThat(markers.get(0).fromSeconds()).isEqualTo(10);
        assertThat(markers.get(0).toSeconds()).isEqualTo(40);
        assertThat(markers.get(1).fromSeconds()).isEqualTo(222);
        assertThat(markers.get(2).fromSeconds()).isEqualTo(237);
        assertThat(ReportPdfWriter.stressMarkers(null)).isEmpty();
    }

    @Test
    void manualReport_isUnchanged() throws Exception {
        String text = text(new ReportPdfWriter().write(ReportPdfSamples.data(com.loadpilot.backend.enums.ExecutionStatus.THRESHOLDS_EXCEEDED, true)));

        assertThat(text).contains("Ramp-up").contains("Seuil de réussite").doesNotContain("Point de rupture").doesNotContain("Mesure de référence")
                .doesNotContain("Protection CSRF");
    }

    @Test
    void conclusion_startsWithTheSynthesis() {
        var data = ReportPdfSamples.stressData();
        var lines = ReportConclusion.lines(data.report(), data.timeline());

        assertThat(lines.get(0)).isEqualTo(data.report().stress().summary());
        assertThat(lines.get(0).replaceAll("[\\u00A0\\u202F]", " ")).startsWith("L'application tient jusqu'à environ 182 req/s (± 5 req/s)");
        assertThat(lines.get(1)).contains("montée jusqu’à 64 utilisateur(s) virtuel(s)");
    }
}
