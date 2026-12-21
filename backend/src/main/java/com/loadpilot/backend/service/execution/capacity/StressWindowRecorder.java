package com.loadpilot.backend.service.execution.capacity;

import com.loadpilot.backend.service.execution.BreakpointWatcher;
import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.RunningExecutionHandle;
import com.loadpilot.backend.service.execution.StressSettings;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Historique des fenetres d'une execution en mode stress (P2) : WindowSampler lit les fenetres, WindowAssembler y joint
 * la photographie passive des verdicts V1, et un fil virtuel "stress-window-writer" les ecrit en base par lots (une
 * transaction par lot). Le moteur et la surveillance ne l'attendent jamais : file bornee, depot sans attente, toute
 * perte comptee avec sa cause. Aucune decision n'en depend.
 */
public final class StressWindowRecorder {

    private static final Logger log = LoggerFactory.getLogger(StressWindowRecorder.class);

    /** Cause d'une fenetre perdue (non ecrite). */
    public enum LossCause {
        /** Lue trop tard : l'anneau de LiveStats a pu l'ecraser. */
        RING_OVERWRITTEN,
        /** Lecture en echec a la fermeture. */
        READ_FAILED,
        /** File d'ecriture pleine. */
        QUEUE_FULL,
        /** Ecriture en echec apres les tentatives de la fermeture. */
        WRITE_FAILED
    }

    /** Statut de l'historique, sur l'execution. */
    public enum Status {
        RECORDING, COMPLETE, INCOMPLETE
    }

    /** Acces a la base. */
    interface Store {
        /** Historique en cours d'enregistrement. */
        void markRecording(UUID executionId);

        /** Ecrit les lignes absentes, en une transaction (lignes deja presentes sautees) ; leve une exception si rien n'est valide. */
        void insert(UUID executionId, List<WindowAssembler.Row> rows);

        /** Statut final et nombres de fenetres ecrites et perdues. */
        void markFinished(UUID executionId, Status status, long written, long lost);
    }

    /** Lignes en attente d'ecriture, au plus (au-dessus des 721 fenetres d'un test d'une heure). */
    static final int MAX_QUEUE = 1000;
    static final int BATCH_ROWS = 6;
    static final long FLUSH_INTERVAL_MS = 30_000;
    /** Base indisponible pendant le test : attente avant un nouvel essai, doublee jusqu'au maximum. */
    static final long RETRY_FIRST_MS = 500;
    static final long RETRY_MAX_MS = 5000;
    /** Fermeture : tentatives d'ecriture, a CLOSE_RETRY_MS d'intervalle (comme ResultStream). */
    static final int MAX_CLOSE_ATTEMPTS = 3;
    static final long CLOSE_RETRY_MS = 500;

    private final UUID executionId;
    private final RunningExecutionHandle handle;
    private final Store store;
    private final int batchRows;
    private final long flushIntervalMs;
    private final WindowAssembler assembler;
    private final WindowSampler sampler;
    private final ArrayBlockingQueue<WindowAssembler.Row> queue = new ArrayBlockingQueue<>(MAX_QUEUE);
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition ready = lock.newCondition();
    private final Map<LossCause, Long> lost = new EnumMap<>(LossCause.class);
    private boolean closed;
    private boolean closeStarted;
    private long written;
    private long writeAttempts;
    private long writeFailures;
    private Status status = Status.RECORDING;
    private final Thread writer;

    private StressWindowRecorder(UUID executionId, RunningExecutionHandle handle, Store store, int batchRows, long flushIntervalMs,
            LongSupplier nanoClock, LongSupplier wallClockMs, boolean sampling) {
        this.executionId = executionId;
        this.handle = handle;
        this.store = store;
        this.batchRows = Math.max(1, batchRows);
        this.flushIntervalMs = Math.max(1, flushIntervalMs);
        this.assembler = new WindowAssembler(this::offer);
        this.sampler = new WindowSampler(handle, assembler, (cause, index) -> lost(cause, 1), nanoClock, wallClockMs);
        try {
            store.markRecording(executionId);
        } catch (RuntimeException e) {
            // Statut final ecrit a la fermeture.
            log.warn("Execution {} : statut de l'historique des fenêtres non enregistré ({}).", executionId, e.getClass().getSimpleName());
        }
        this.writer = Thread.ofVirtual().name("stress-window-writer").start(this::run);
        if (sampling) sampler.start();
    }

    /** Historique de l'execution "executionId", lu sur "handle" (horloges du systeme). */
    public static StressWindowRecorder start(UUID executionId, RunningExecutionHandle handle, Store store) {
        return new StressWindowRecorder(executionId, handle, store, BATCH_ROWS, FLUSH_INTERVAL_MS, System::nanoTime,
                System::currentTimeMillis, true);
    }

    /** Tests : horloges simulees, lots et intervalle reglables ; "sampling" false : passages declenches par sample(). */
    static StressWindowRecorder start(UUID executionId, RunningExecutionHandle handle, Store store, int batchRows, long flushIntervalMs,
            LongSupplier nanoClock, LongSupplier wallClockMs, boolean sampling) {
        return new StressWindowRecorder(executionId, handle, store, batchRows, flushIntervalMs, nanoClock, wallClockMs, sampling);
    }

    /** Recepteur passif des fenetres jugees par la V1, a donner a BreakpointWatcher.start. */
    public BreakpointWatcher.Observer v1Observer() {
        return assembler.observer();
    }

    /** Tests : un passage d'echantillonnage. */
    void sample() {
        sampler.step();
    }

    /** Ligne prete : deposee sans attente ; file pleine, elle est comptee perdue. */
    private void offer(WindowAssembler.Row row) {
        if (!queue.offer(row)) {
            lost(LossCause.QUEUE_FULL, 1);
            return;
        }
        if (queue.size() >= batchRows) {
            lock.lock();
            try {
                ready.signal();
            } finally {
                lock.unlock();
            }
        }
    }

    private void lost(LossCause cause, long windows) {
        lock.lock();
        try {
            lost.merge(cause, windows, Long::sum);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Fin de l'execution, apres l'arret du moteur et de la surveillance ("engineEndNanos" : fin du moteur, System.nanoTime()) :
     * dernieres fenetres lues (la derniere partielle), lignes restantes ecrites, statut final enregistre. Bloquant
     * (tentatives d'ecriture bornees), idempotent ; ne leve jamais d'exception.
     */
    public void close(long engineEndNanos) {
        lock.lock();
        try {
            if (closeStarted) return;
            closeStarted = true;
        } finally {
            lock.unlock();
        }
        boolean readComplete = true;
        sampler.stop();
        try {
            sampler.finish(engineEndNanos);
        } catch (Throwable e) {
            readComplete = false;
            long unread = unreadWindows(engineEndNanos);
            if (unread > 0) lost(LossCause.READ_FAILED, unread);
            log.error("Execution {} : lecture des dernières fenêtres impossible ({}).", executionId, e.getClass().getSimpleName());
        }
        lock.lock();
        try {
            closed = true;
            ready.signal();
        } finally {
            lock.unlock();
        }
        boolean interrupted = false;
        while (true) {
            try {
                writer.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        long lostTotal;
        lock.lock();
        try {
            lostTotal = lost.values().stream().mapToLong(Long::longValue).sum();
            status = lostTotal == 0 && readComplete && assembler.snapshotsLost() == 0 ? Status.COMPLETE : Status.INCOMPLETE;
        } finally {
            lock.unlock();
        }
        if (lostTotal > 0 || assembler.snapshotsLost() > 0) {
            log.error("Execution {} : historique des fenêtres incomplet, {} fenêtre(s) perdue(s) {}, {} jugement(s) V1 perdu(s).",
                    executionId, lostTotal, lost(), assembler.snapshotsLost());
        }
        try {
            store.markFinished(executionId, status, written(), lostTotal);
        } catch (Throwable e) {
            log.error("Execution {} : statut final de l'historique des fenêtres non enregistré ({}).", executionId, e.getClass().getSimpleName());
        }
    }

    /** Fenetres de la grille jusqu'a la fin du moteur pas encore traitees (lecture en echec). */
    private long unreadWindows(long engineEndNanos) {
        LiveStats live = handle.liveStats();
        if (live == null) return 0;
        long elapsed = Math.max(0, engineEndNanos - live.startedNanos());
        long windowNanos = TimeUnit.SECONDS.toNanos(StressSettings.WINDOW_SECONDS);
        return Math.max(0, (elapsed + windowNanos - 1) / windowNanos - sampler.windowsDone());
    }

    public long written() {
        lock.lock();
        try {
            return written;
        } finally {
            lock.unlock();
        }
    }

    /** Fenetres perdues par cause. */
    public Map<LossCause, Long> lost() {
        lock.lock();
        try {
            return Map.copyOf(lost);
        } finally {
            lock.unlock();
        }
    }

    public Status status() {
        lock.lock();
        try {
            return status;
        } finally {
            lock.unlock();
        }
    }

    /** Ecritures tentees et echouees (tests et journal). */
    long writeAttempts() {
        lock.lock();
        try {
            return writeAttempts;
        } finally {
            lock.unlock();
        }
    }

    long writeFailures() {
        lock.lock();
        try {
            return writeFailures;
        } finally {
            lock.unlock();
        }
    }

    private void run() {
        List<WindowAssembler.Row> batch = new ArrayList<>();
        long retryDelayMs = 0;
        int closeAttempts = 0;
        long lastFlush = System.nanoTime();
        while (true) {
            boolean closing;
            lock.lock();
            try {
                if (retryDelayMs > 0) {
                    // Lot en echec : attente avant le nouvel essai, ramenee a CLOSE_RETRY_MS a la fermeture.
                    long since = System.nanoTime();
                    while (true) {
                        long left = since + TimeUnit.MILLISECONDS.toNanos(closed ? Math.min(retryDelayMs, CLOSE_RETRY_MS) : retryDelayMs)
                                - System.nanoTime();
                        if (left <= 0) break;
                        awaitNanos(left);
                    }
                } else {
                    long waitUntil = lastFlush + TimeUnit.MILLISECONDS.toNanos(flushIntervalMs);
                    while (!closed && queue.size() + batch.size() < batchRows) {
                        long left = waitUntil - System.nanoTime();
                        if (left <= 0) break;
                        awaitNanos(left);
                    }
                }
                closing = closed;
            } finally {
                lock.unlock();
            }
            queue.drainTo(batch);
            lastFlush = System.nanoTime();
            if (batch.isEmpty()) {
                if (closing) return;
                continue;
            }
            boolean ok = false;
            try {
                store.insert(executionId, batch);
                ok = true;
            } catch (Throwable e) {
                if (retryDelayMs == 0) {
                    log.warn("Execution {} : écriture de {} fenêtre(s) échouée ({}), nouvel essai.", executionId, batch.size(),
                            e.getClass().getSimpleName());
                }
            }
            lock.lock();
            try {
                writeAttempts++;
                if (ok) {
                    written += batch.size();
                    batch.clear();
                    retryDelayMs = 0;
                    closeAttempts = 0;
                } else {
                    writeFailures++;
                    if (closing && ++closeAttempts >= MAX_CLOSE_ATTEMPTS) {
                        // Lot abandonne ; la file a deja ete videe dans le lot.
                        lost.merge(LossCause.WRITE_FAILED, (long) batch.size(), Long::sum);
                        batch.clear();
                        return;
                    }
                    retryDelayMs = retryDelayMs == 0 ? RETRY_FIRST_MS : Math.min(RETRY_MAX_MS, retryDelayMs * 2);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /** Attente sur "ready" (verrou tenu) ; le fil ne s'arrete qu'a la fermeture. */
    private void awaitNanos(long nanos) {
        try {
            ready.awaitNanos(nanos);
        } catch (InterruptedException e) {
            // Le fil s'arrete seulement a la fermeture.
        }
    }
}
