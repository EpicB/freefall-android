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

    /**
     * After a look that gave no frame the next one starts after [CAPTURE_GAP_MS] and not only with the next event or
     * heartbeat, at most this many times in a row. A window that opens or closes gives no frame and may send no event
     * when it is done; the model then planned on the screen before it.
     */
    const val MISSED_LOOKS = 5

    /**
     * How long looks give no frame because a window cannot be laid down, before it is left black: most often it is
     * opening or closing (Screen.opening). Longer than Android's window animations, which take up to about half a second.
     */
    const val OPENING_MS = 1000L

    /** The service config's notificationTimeout: events of one type reach the trigger at most this often. */
    const val EVENT_DEBOUNCE_MS = 100L

    /**
     * The longest one look at the screen may take while a password field is on screen, from before its
     * first read of the trees to after its second (Screen.grab); the settling wait below is part of it.
     * Two reads that agree say where a password field was at each of them, not in between: a field that
     * leaves its place and is back within this time can still be in a picture under no mask, so keep it
     * short. A look takes 110 to 250 ms on the emulator. One that runs out of this time gives no frame
     * and is made once more: most often the platform lost a screenshot's answer (README, "Device facts").
     * A phone whose looks take longer sends no frame of a screen with a password field, and the user is
     * told so with the look's times. Raise it then, knowingly.
     */
    const val LOOK_MAX_MS = 400L

    /**
     * The same limit while no password field is on screen at either read. Longer, because a real phone
     * reads the screen more slowly than the emulator: the first one tried sent no frame at all, and
     * LOOK_MAX_MS is the first suspect (not confirmed). What it gives up: a password field that comes
     * and goes again between the two reads of one look can be in a picture under no mask, and here that
     * takes a field shown for less than this.
     * ponytail: not measured on a phone. Every look's times are in the log (tag Freefall, "look ..."): set
     * this to what the phone needs. To close the gap whatever the time, give no frame when a window sent
     * a change event between the two reads.
     */
    const val LOOK_MAX_PLAIN_MS = 2500L

    /**
     * How long one window's picture may take to come. Then the look is given up and made once more: an
     * answer the platform lost never comes (README, "Device facts").
     */
    const val PICTURE_WAIT_MS = 1000L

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
    /**
     * Every gesture is at most this long, all its parts together (Stop waits for one at most this long, plus
     * the lift, each part with [GESTURE_CALLBACK_MARGIN_MS] at most). A scroll in strokes is one gesture per stroke.
     */
    const val GESTURE_MAX_MS = 1000L
    const val TAP_MS = 60L
    /** Added to the platform's long-press timeout so the app surely sees a long press. */
    const val LONG_PRESS_MARGIN_MS = 200L
    /** Between the two taps of a double tap, well under the platform's 300 ms double-tap timeout. */
    const val DOUBLE_TAP_GAP_MS = 100L
    const val DRAG_MS = 600L
    /** A scroll stroke's move, at a steady speed (Phase 10: the first part of two), takes at most this long. */
    const val SWIPE_MS = 700L
    /**
     * The move's time follows its length: this many ms per pixel, at least [SWIPE_FAST_MS], at most
     * [SWIPE_MS]. A short stroke at the full [SWIPE_MS] crosses the touch slop only after 360 to 410 ms,
     * the long-press time: a stock NumberPicker then opens its keyboard or steps a value every 300 ms,
     * a list row with a long-click action gets a long press. Phase 10's scrolls were exact from about
     * 0.25 to 1.2 px/ms; 2 ms per pixel is 0.5 px/ms.
     */
    const val SWIPE_MS_PER_PX = 2.0
    const val SWIPE_FAST_MS = 100L
    /**
     * Then the finger stays still this long before it lifts, so the view sees no speed and nothing flings
     * (a pointer still for more than 40 ms has no velocity). Also the still lift after a cancelled gesture.
     * 200, not the 40 that would do on the emulator: margin for a phone whose touch events arrive late.
     */
    const val SWIPE_STILL_MS = 200L
    /** Finger travel per pixel of scroll asked for, beyond the touch slop (measured on the fixture: README, "Device facts"). */
    const val SWIPE_PER_PX = 1.0
    /** Least travel beyond the touch slop for a swipe to scroll at all; a smaller scroll is raised to it. */
    const val SWIPE_MIN_PX = 20
    /**
     * A scroll longer than the room in front of the model's point is done in strokes, one after another,
     * each from that point: at most this many. More than that moves less than asked (README, "Known limits").
     */
    const val SWIPE_STROKES_MAX = 5
    /**
     * When lifting a finger, a part of a gesture is waited for only this long after its own time, so Stop
     * never waits for a callback that does not come (rule 7); the lift is sent all the same, and its own
     * answer is waited for as long at most. Only the lift is bounded: the answer comes on the main thread,
     * seen busy 4.4 s once on the emulator while an app started, and a bound on every part turned that late
     * answer into a failed scroll.
     */
    const val GESTURE_CALLBACK_MARGIN_MS = 500L
    /**
     * Phase 11: a finger held down (`hold mouse`) with no line for this long is let go: it moves back to
     * where it went down and lifts there. A model's answer can take a while. Each held part is one line's
     * move ([DRAG_MS]) or still lift ([SWIPE_STILL_MS]), far under Android's 60 s for one part; the finger
     * stays down between parts for as long as lines keep coming (65 s measured, README "Device facts").
     */
    const val HELD_MAX_MS = 60_000L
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
    /**
     * How long a task waits for its first frame. With none by then it is refused, and the user is told
     * why no picture could be made. Room for two looks of LOOK_MAX_PLAIN_MS.
     */
    const val FIRST_FRAME_WAIT_MS = 6000L

    // ---- the overlay (Phase 6) ----
    /** Least size of anything the user touches (Android's accessibility guideline). */
    const val TOUCH_DP = 48
    const val PAD_DP = 12
    /** The ink layer's label boxes. */
    const val CORNER_DP = 16
    const val TEXT_SP = 16f
    const val SMALL_SP = 14f
    /** The bubble's text is cut to this width. */
    const val BUBBLE_MAX_DP = 220
    /** The task box's text field and the pill's summary. */
    const val BOX_DP = 280
    const val STOP_SP = 18f
    /** No Allow counts this soon after the pill or the consent question shows: a touch already on its way cannot press it (the Mac's `approveSettle`). */
    const val CONFIRM_SETTLE_MS = 500L
    const val COUNTDOWN_TICK_MS = 250L
    /** Volume Down twice within this is Stop. */
    const val DOUBLE_PRESS_MS = 1000L
    /** How long a task from the box waits for the keyboard to go before it starts. */
    const val KEYBOARD_GONE_MS = 1000L
    /** The box asks for the keyboard again after this long while it is not up, at most [KEYBOARD_TRIES] times in all. */
    const val KEYBOARD_RETRY_MS = 500L
    const val KEYBOARD_TRIES = 4
    /** After the display turns, the windows' real places are measured again this long after. */
    const val REFIT_SETTLE_MS = 500L
    /** A window that is not where its params put it is laid out again at most this many times in a row. */
    const val REMEASURE_TRIES = 3
    /** While marks are up, password fields are looked for again this often (rule 4). */
    const val INK_RECHECK_MS = 250L
    const val INK_DOT_DP = 10
    const val INK_STROKE_DP = 4
    /** Show lines (point, circle, arrow, highlight) stay up this long, as on the Mac (`guideInkSeconds`). */
    const val GUIDE_MARK_MS = 6000L
    /** `ink.draw` without `ttl_ms`, and the Dry-run marker (the Mac's default `ttl_ms`). */
    const val INK_TTL_MS = 1200L

    // ---- the app shell (Phase 7) ----
    /**
     * The consent question waits this long for an answer, then it is no (rule 3). The Mac's
     * disclosure window waits without end; here the question holds up the service's task() call
     * (Stop answers it no at once), so it has an end.
     */
    const val CONSENT_WAIT_MS = 60_000L

    // ---- voice (Phase 8) ----
    /**
     * A touch on the bubble held still this long opens the recogniser; a shorter one is a click.
     * Longer when the user's "touch and hold delay" in Android's settings is longer.
     */
    const val HOLD_MS = 400L
    /** Listening ends after this long whatever happens: a hold that is never let go, or the long-click action. */
    const val LISTEN_MAX_MS = 15_000L
    /** After the user lets go, or after [LISTEN_MAX_MS], the recogniser has this long to give its text; then nothing was heard. */
    const val RESULT_WAIT_MS = 3_000L

    // ---- keep listening (Phase 12) ----
    /** A sentence not said to Freefall is kept this long, in memory only, as "the sentence before" a lone work word. */
    const val BEFORE_WORD_MS = 20_000L
    /** While Freefall speaks, and this long after, only a stop counts: it must not obey its own voice. */
    const val SPEAK_GUARD_MS = 700L
    /** This many failed sessions in a row switch Keep listening off. */
    const val LISTEN_ERRORS_MAX = 5
    /** The wait after a busy recogniser, and after a session that ended at once, before the next session. */
    const val LISTEN_RETRY_MS = 1_000L
    /** A session shorter than this counts as ended at once (the loop then waits [LISTEN_RETRY_MS]). */
    const val LISTEN_MIN_SESSION_MS = 500L
    /** While the microphone may not open, the loop looks again this often, and at once on a wake (screen, call, switch). */
    const val LOOP_CHECK_MS = 2_000L
    /** A steer waits this long for the running task to stop; then the steer is dropped and the bubble says so. */
    const val STEER_WAIT_MS = 10_000L

    // ---- the look (Phase 13; upstream's Theme.swift: radius, spacing, durations) ----
    /** The bubble's label and the pill: upstream's `bubble` and `popover` radius. */
    const val LABEL_RADIUS_DP = 14
    /** The task box and the consent question: a window's radius. */
    const val PANEL_RADIUS_DP = 16
    /** The app screen's cards. */
    const val CARD_RADIUS_DP = 12
    /** Text fields. */
    const val FIELD_RADIUS_DP = 8
    /** The drop beside the bubble's label, ring included: the bubble's touch height too. */
    const val DROP_DP = 52
    /** Stop: taller than the least touch size, as the button that matters most. */
    const val STOP_DP = 56
    /** Between Stop and the bubble under it. */
    const val STOP_GAP_DP = 8
    /** The pill's countdown ring. */
    const val RING_DP = 40
    /** The box, the pill and the question fade in this long (upstream's `fast`); they go at once. Stop never fades. */
    const val FADE_MS = 180L
    /** One turn of the ring around the drop while a task runs (upstream's shimmer, 1.1 s). Off when the system's animations are. */
    const val SPIN_MS = 1100L
}
