package dev.qaryx.launcher;

final class PosterRequest {
    static final long RETRY_MS = 850;
    enum State { IDLE, LOADING, FAILED, COMPLETE, CANCELLED }
    private State state = State.IDLE;
    private int attempts;
    private long retryAt;

    boolean canBegin(long now) {
        return (state == State.IDLE || state == State.FAILED) && attempts < 3 && now >= retryAt;
    }

    boolean begin(long now) {
        if (!canBegin(now)) return false;
        attempts++;
        state = State.LOADING;
        return true;
    }

    boolean finish(boolean success, long now) {
        if (state != State.LOADING) return false;
        state = success ? State.COMPLETE : State.FAILED;
        retryAt = now + RETRY_MS;
        return !success && attempts < 3;
    }

    void cancel() {
        state = State.CANCELLED;
    }
}
