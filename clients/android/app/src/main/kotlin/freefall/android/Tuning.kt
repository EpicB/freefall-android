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
}
