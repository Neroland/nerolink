package za.co.neroland.nerolink;

/** How long the direct-mode listener waits between attempts while its port is busy. */
final class BindRetry {

    private static final int[] DELAY_SECONDS = {2, 5, 10};

    private BindRetry() {
    }

    /** Seconds to wait before the next retry, or 0 when {@code retriesDone} retries were already the last. */
    static int delaySeconds(int retriesDone) {
        return retriesDone < DELAY_SECONDS.length ? DELAY_SECONDS[retriesDone] : 0;
    }
}
