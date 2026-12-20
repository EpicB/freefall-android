package freefall.android

/** Timings and sizes that real devices may need changed. One place, named. */
object Tuning {
    /** Frames are scaled so their long edge is at most this many pixels. */
    const val FRAME_LONG_EDGE = 1280
    const val JPEG_QUALITY = 70

    /**
     * Least time between the starts of two captures. The platform refuses screenshots less than
     * about 333 ms apart (README, "Device facts").
     */
    const val CAPTURE_GAP_MS = 400L

    /** Least time between two screenshots of one window (the platform's ~333 ms, measured). */
    const val SCREENSHOT_SPACING_MS = 350L

    /** A capture runs at least this often while the trigger runs. */
    const val HEARTBEAT_MS = 1000L

    /** The service config's notificationTimeout: events of one type reach the trigger at most this often. */
    const val EVENT_DEBOUNCE_MS = 100L

    /**
     * The first wait for a screenshot. Usual answers take 15 to 100 ms; the platform loses one now
     * and then (README, "Device facts"), and past this wait the request is made once more.
     */
    const val SCREENSHOT_FIRST_TIMEOUT_MS = 500L

    /** The wait on the second request. Past it the frame is not sent. */
    const val SCREENSHOT_TIMEOUT_MS = 2000L

    /**
     * The wait between reading where the password fields are and taking the pictures. A window's
     * picture is what its app drew last, a few display frames behind what its tree already reports.
     * After this wait a picture no longer shows a field where it was before the read, or one that has
     * just gone; an app that is slower than this to draw still can (see Screen.grab). Do not shorten
     * it to make frames come faster.
     */
    const val SETTLE_MS = 100L

    /** A window tree with more nodes than this counts as unreadable (fail closed: no frame). */
    const val TREE_NODE_LIMIT = 5000

    /** Texts read from nodes are cut here (the brain cuts at 200 too). */
    const val TEXT_LIMIT = 200

    // ---- acting (Phase 5) ----
    /** Every gesture is at most this long (Stop waits for one at most this long). */
    const val GESTURE_MAX_MS = 1000L
    const val TAP_MS = 60L
    /** Added to the platform's long-press timeout so the app surely sees a long press. */
    const val LONG_PRESS_MARGIN_MS = 200L
    /** Between the two taps of a double tap, well under the platform's 300 ms double-tap timeout. */
    const val DOUBLE_TAP_GAP_MS = 100L
    const val DRAG_MS = 600L
    /** A scroll swipe: slow enough that no fling follows, so the content moves about as far as the finger. */
    const val SWIPE_MS = 800L
    /** Finger travel per pixel of scroll asked for (measured on the fixture: README, "Device facts"). */
    const val SWIPE_PER_PX = 1.0
    const val SWIPE_MAX_PX = 1500
    /** Least travel beyond the touch slop for a swipe to scroll at all. */
    const val SWIPE_MIN_PX = 20
    /** A stroke is checked against the scope every this many pixels. */
    const val PATH_STEP_PX = 8
    /** How long type, return and delete wait for a field to take the focus. */
    const val FOCUS_WAIT_MS = 1200L
    const val FOCUS_POLL_MS = 50L
    /** How long `open` waits for the app's window before answering. */
    const val OPEN_WAIT_MS = 3000L
    /** Frames stop this long after the brain went idle. */
    const val IDLE_GRACE_MS = 1500L
    /** Frames stop when the brain shows nothing busy this long after the text. */
    const val NO_REACTION_MS = 10_000L
    /** How long a task waits for its first frame before the text goes anyway. */
    const val FIRST_FRAME_WAIT_MS = 3000L
}
