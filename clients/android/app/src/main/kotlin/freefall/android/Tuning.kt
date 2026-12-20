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

    /** Least time between two screenshots of one display or one window (the platform's ~333 ms, measured). */
    const val SCREENSHOT_SPACING_MS = 350L

    /** A capture runs at least this often while the trigger runs. */
    const val HEARTBEAT_MS = 1000L

    /** The service config's notificationTimeout: events of one type reach the trigger at most this often. */
    const val EVENT_DEBOUNCE_MS = 100L

    /** A screenshot that has not arrived by then counts as refused, and the frame is not sent. */
    const val SCREENSHOT_TIMEOUT_MS = 2000L

    /** A window tree with more nodes than this counts as unreadable (fail closed: no frame). */
    const val TREE_NODE_LIMIT = 5000

    /** Texts read from nodes are cut here (the brain cuts at 200 too). */
    const val TEXT_LIMIT = 200
}
