package dev.qaryx.launcher;

// Called on the main thread.
final class RefreshGate {
    private boolean reading;
    private boolean dirty;

    boolean request() {
        if (reading) {
            dirty = true;
            return false;
        }
        reading = true;
        return true;
    }

    boolean finish() {
        reading = false;
        boolean repeat = dirty;
        dirty = false;
        return repeat;
    }
}
