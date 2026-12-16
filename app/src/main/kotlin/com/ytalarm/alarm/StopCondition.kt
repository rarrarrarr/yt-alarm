package com.ytalarm.alarm

/**
 * One way a ring may be stopped: the normal way (pair.NormalStop: the steps walked, if any, unless the paired phone
 * rings too), or tapping the paired phone (pair.TapStop). STOP works once the ring is ready and any of them is met
 * (Ringing.stopAllowed). Each is set up afresh for each ring. Main thread only. Bound into a set (pair.TapStopModule).
 */
interface StopCondition {
    /** Whether this way lets the ring stop now. */
    val met: Boolean
}
