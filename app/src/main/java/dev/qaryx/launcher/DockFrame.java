package dev.qaryx.launcher;

/** One geometry submission. UI cancellation and render-thread completion may race. */
final class DockFrame {
    enum Outcome { PRESENTED, SKIPPED, CANCELLED }
    private Outcome outcome;

    synchronized boolean finish(Outcome result) {
        if (outcome != null) return false;
        outcome = result;
        return true;
    }
}
