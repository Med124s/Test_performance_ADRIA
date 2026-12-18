package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.service.http.NetworkErrors;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Nature d'un echec (mesures V2) : chaque statut HTTP de 100 a 599, chaque erreur reseau, reussites, echecs avant l'envoi ;
 * et ce que LoadPilot sait de la reception de la requete.
 */
class FailureKindTest {

    private static StepOutcome response(int status, boolean success) {
        return new StepOutcome(null, status, 10, success, success ? null : "echec", Instant.now());
    }

    private static StepOutcome noResponse(String networkError) {
        return new StepOutcome(null, null, 10, false, "echec", Instant.now(), null, null, null, null, networkError);
    }

    /** Attendu, ecrit independamment de l'implementation. */
    private static FailureKind expectedFor(int status) {
        if (status == 429) return FailureKind.RATE_LIMITED;
        if (status == 502 || status == 503 || status == 504) return FailureKind.UNAVAILABLE;
        if (status >= 500) return FailureKind.HTTP_5XX;
        if (status >= 400) return FailureKind.HTTP_4XX;
        return FailureKind.ASSERTION;
    }

    @Test
    void everyFailedStatus_from100To599_hasItsKind() {
        for (int status = 100; status <= 599; status++) {
            assertThat(FailureKind.of(response(status, false))).as("HTTP %d", status).isEqualTo(expectedFor(status));
        }
    }

    @Test
    void aSuccess_isNeverAFailure_whateverTheStatus_soAnExpected404Or503IsASuccess() {
        for (int status = 100; status <= 599; status++) {
            assertThat(FailureKind.of(response(status, true))).as("HTTP %d attendu", status).isNull();
        }
    }

    @Test
    void namedCases() {
        assertThat(FailureKind.of(response(429, false))).isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(FailureKind.of(response(503, false))).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(FailureKind.of(response(500, false))).isEqualTo(FailureKind.HTTP_5XX);
        assertThat(FailureKind.of(response(401, false))).isEqualTo(FailureKind.HTTP_4XX);
        assertThat(FailureKind.of(response(409, false))).isEqualTo(FailureKind.HTTP_4XX);
        // 200 en echec : verification du corps, du JSON, temps maximal, ou statut different de l'attendu.
        assertThat(FailureKind.of(response(200, false))).isEqualTo(FailureKind.ASSERTION);
        // 302 vers la page de connexion (session expiree).
        assertThat(FailureKind.of(response(302, false))).isEqualTo(FailureKind.ASSERTION);
    }

    @Test
    void withoutResponse_networkErrorKind_orNotSent() {
        assertThat(FailureKind.of(noResponse(NetworkErrors.TIMEOUT))).isEqualTo(FailureKind.TIMEOUT);
        assertThat(FailureKind.of(noResponse(NetworkErrors.CONNECTION_REFUSED))).isEqualTo(FailureKind.CONNECTION_REFUSED);
        assertThat(FailureKind.of(noResponse(NetworkErrors.DNS))).isEqualTo(FailureKind.DNS);
        assertThat(FailureKind.of(noResponse(NetworkErrors.TLS))).isEqualTo(FailureKind.TLS);
        assertThat(FailureKind.of(noResponse("NETWORK"))).as("connexion coupee...").isEqualTo(FailureKind.NETWORK_OTHER);
        assertThat(FailureKind.of(noResponse(NetworkErrors.INTERRUPTED))).isEqualTo(FailureKind.INTERRUPTED);
        // Variable introuvable, jeton CSRF ou connexion du VU non obtenus : rien n'a ete envoye.
        assertThat(FailureKind.of(noResponse(null))).isEqualTo(FailureKind.NOT_SENT);
    }

    @Test
    void technicalErrors_areThoseOfASaturatedOrUnreachableTarget() {
        assertThat(Arrays.stream(FailureKind.values()).filter(FailureKind::technical)).containsExactlyInAnyOrder(
                FailureKind.HTTP_5XX, FailureKind.RATE_LIMITED, FailureKind.UNAVAILABLE, FailureKind.TIMEOUT,
                FailureKind.CONNECTION_REFUSED, FailureKind.DNS, FailureKind.TLS, FailureKind.NETWORK_OTHER);
        assertThat(FailureKind.HTTP_4XX.technical()).isFalse();
        assertThat(FailureKind.ASSERTION.technical()).isFalse();
        assertThat(FailureKind.INTERRUPTED.technical()).as("interne a LoadPilot").isFalse();
        assertThat(FailureKind.NOT_SENT.technical()).isFalse();
    }

    @Test
    void receptionEvidence_onlyWhatTheClientCanTell() {
        for (int status = 100; status <= 599; status++) {
            assertThat(FailureKind.receptionEvidenceOf(response(status, true))).isEqualTo(FailureKind.ReceptionEvidence.HTTP_RESPONSE);
            assertThat(FailureKind.receptionEvidenceOf(response(status, false))).isEqualTo(FailureKind.ReceptionEvidence.HTTP_RESPONSE);
        }
        // Certain : le nom n'a pas ete resolu, ou la connexion TCP n'a pas ete etablie.
        assertThat(FailureKind.receptionEvidenceOf(noResponse(NetworkErrors.DNS))).isEqualTo(FailureKind.ReceptionEvidence.NOT_RECEIVED);
        assertThat(FailureKind.receptionEvidenceOf(noResponse(NetworkErrors.CONNECTION_REFUSED))).isEqualTo(FailureKind.ReceptionEvidence.NOT_RECEIVED);
        // Indetermine : delai de connexion et de reponse confondus, TLS avant ou apres l'envoi, connexion coupee, interruption.
        assertThat(FailureKind.receptionEvidenceOf(noResponse(NetworkErrors.TIMEOUT))).isEqualTo(FailureKind.ReceptionEvidence.INDETERMINATE);
        assertThat(FailureKind.receptionEvidenceOf(noResponse(NetworkErrors.TLS))).isEqualTo(FailureKind.ReceptionEvidence.INDETERMINATE);
        assertThat(FailureKind.receptionEvidenceOf(noResponse("NETWORK"))).isEqualTo(FailureKind.ReceptionEvidence.INDETERMINATE);
        assertThat(FailureKind.receptionEvidenceOf(noResponse(NetworkErrors.INTERRUPTED))).isEqualTo(FailureKind.ReceptionEvidence.INDETERMINATE);
        assertThat(FailureKind.receptionEvidenceOf(noResponse(null))).isEqualTo(FailureKind.ReceptionEvidence.NOT_SENT);
        for (FailureKind kind : FailureKind.values()) assertThat(kind.receptionEvidence()).as(kind.name()).isNotNull();
    }
}
