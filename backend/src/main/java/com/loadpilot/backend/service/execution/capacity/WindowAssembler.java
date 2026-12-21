package com.loadpilot.backend.service.execution.capacity;

import com.loadpilot.backend.service.execution.BreakpointWatcher;
import com.loadpilot.backend.service.execution.StressSettings;
import com.loadpilot.backend.service.execution.V1WindowSnapshot;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Assemblage des lignes de l'historique des fenetres : une ligne est prete quand ses mesures sont lues (WindowSampler)
 * et que sa partie V1 est definitive (photographie recue, ou fenetre que la V1 ne jugera pas). Aucun delai d'abandon :
 * une surveillance en retard retarde l'ecriture, sans perte.
 * <p>
 * Le recepteur V1 (observer()) ne fait que deposer dans une file sans verrou ; tout le reste tourne sur le fil
 * d'echantillonnage (ou, a la fermeture, sur le fil qui ferme l'historique), jamais sur celui de la surveillance.
 */
final class WindowAssembler {

    private static final Logger log = LoggerFactory.getLogger(WindowAssembler.class);

    /** Photographies en attente d'assemblage, au plus (au-dela : comptees perdues, historique incomplet). */
    static final int MAX_PENDING_SNAPSHOTS = 1000;

    /** Etat de la partie V1 d'une ligne. */
    enum V1Status {
        JUDGED, NOT_JUDGED
    }

    /** Pourquoi la V1 n'a pas juge cette fenetre. */
    enum V1NotJudged {
        /** Fenetre de la chauffe ou de la baseline : la V1 juge a partir de la fin de la baseline. */
        BEFORE_BASELINE_END,
        /** Baseline inexploitable : la V1 n'a juge aucune fenetre. */
        BASELINE_UNUSABLE,
        /** Surveillance terminee (decision, arret, erreur) avant cette fenetre. */
        WATCH_ENDED,
        /** Derniere fenetre, interrompue par la fin du test : la V1 ne juge que des fenetres completes. */
        PARTIAL_WINDOW
    }

    /** Ligne prete a ecrire : mesures P2 et partie V1 (photographie, ou raison de l'absence de jugement). */
    record Row(WindowMetrics metrics, V1Status v1Status, V1NotJudged v1NotJudged, V1WindowSnapshot v1, V1WindowSnapshot.Phase v1Phase) {
    }

    private final Consumer<Row> sink;
    private final ConcurrentLinkedQueue<V1WindowSnapshot> inbox = new ConcurrentLinkedQueue<>();
    private final AtomicInteger inboxSize = new AtomicInteger();
    private final AtomicInteger snapshotsDropped = new AtomicInteger();
    private volatile BreakpointWatcher.WatchEnd watchEnd;
    // Etat suivant : fil d'echantillonnage seulement (ou fil de fermeture, apres l'arret de l'echantillonnage).
    private final TreeMap<Integer, WindowMetrics> measured = new TreeMap<>();
    private final Map<Integer, V1WindowSnapshot> snapshots = new HashMap<>();
    private int lateSnapshots;
    private boolean finished;

    WindowAssembler(Consumer<Row> sink) {
        this.sink = sink;
    }

    /** Recepteur passif de BreakpointWatcher : depot sans attente, aucune exception sur le fil de la surveillance. */
    BreakpointWatcher.Observer observer() {
        return new BreakpointWatcher.Observer() {
            @Override
            public void onJudged(V1WindowSnapshot snapshot) {
                if (inboxSize.incrementAndGet() > MAX_PENDING_SNAPSHOTS) {
                    inboxSize.decrementAndGet();
                    snapshotsDropped.incrementAndGet();
                    return;
                }
                inbox.offer(snapshot);
            }

            @Override
            public void onEnded(BreakpointWatcher.WatchEnd end) {
                watchEnd = end;
            }
        };
    }

    /** Mesures d'une fenetre lues ; la ligne part des que sa partie V1 est definitive. */
    void measured(WindowMetrics metrics) {
        measured.put(metrics.windowIndex(), metrics);
        release(false);
    }

    /** Photographies recues et lignes pretes envoyees, dans l'ordre des fenetres. */
    void release() {
        release(false);
    }

    /**
     * Fermeture : toutes les lignes mesurees partent, avec la partie V1 recue ou la raison de son absence ; une
     * photographie arrivee ensuite est ignoree (le verdict historique n'est jamais remplace).
     */
    void finish() {
        release(true);
        finished = true;
    }

    /** Photographies perdues (file pleine) ou arrivees apres la fermeture. */
    int snapshotsLost() {
        return snapshotsDropped.get() + lateSnapshots;
    }

    private void release(boolean closing) {
        // Fin de la surveillance lue avant de vider la file : toute photographie deposee avant la fin y est deja.
        BreakpointWatcher.WatchEnd end = watchEnd;
        for (V1WindowSnapshot s; (s = inbox.poll()) != null; ) {
            inboxSize.decrementAndGet();
            int index = (int) (s.startSecond() / StressSettings.WINDOW_SECONDS);
            if (finished) {
                lateSnapshots++;
                log.warn("Historique des fenêtres : jugement V1 de la fenêtre {} reçu après la fermeture, ignoré.", index);
            } else {
                snapshots.putIfAbsent(index, s);
            }
        }
        while (!measured.isEmpty()) {
            WindowMetrics m = measured.firstEntry().getValue();
            Row row = row(m, end, closing);
            if (row == null) return;
            measured.pollFirstEntry();
            snapshots.remove(m.windowIndex());
            sink.accept(row);
        }
    }

    /** Ligne de "m" si sa partie V1 est definitive, null s'il faut encore attendre la surveillance. */
    private Row row(WindowMetrics m, BreakpointWatcher.WatchEnd end, boolean closing) {
        V1WindowSnapshot snapshot = snapshots.get(m.windowIndex());
        if (snapshot != null) return new Row(m, V1Status.JUDGED, null, snapshot, snapshot.phase());
        long baselineEnd = StressSettings.WARMUP_SECONDS + StressSettings.BASELINE_SECONDS;
        if (m.startSecond() < baselineEnd) {
            return new Row(m, V1Status.NOT_JUDGED, V1NotJudged.BEFORE_BASELINE_END, null, V1WindowSnapshot.Phase.beforeRamp(m.startSecond()));
        }
        if (m.partial()) return new Row(m, V1Status.NOT_JUDGED, V1NotJudged.PARTIAL_WINDOW, null, null);
        if (end == BreakpointWatcher.WatchEnd.BASELINE_UNUSABLE) {
            return new Row(m, V1Status.NOT_JUDGED, V1NotJudged.BASELINE_UNUSABLE, null, null);
        }
        if (end == null && closing) {
            log.warn("Historique des fenêtres : fenêtre {} fermée sans jugement V1 ni fin de surveillance confirmée.", m.windowIndex());
        }
        if (end != null || closing) return new Row(m, V1Status.NOT_JUDGED, V1NotJudged.WATCH_ENDED, null, null);
        return null;
    }
}
