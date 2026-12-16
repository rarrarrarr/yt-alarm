package com.ytalarm.alarm

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * One way a ring may be stopped: walking the steps (WalkToStop), or tapping the paired phone (pair.TapStop). STOP
 * works once the ring is ready and any of them is met (Ringing.stopAllowed). Each is set up afresh for each ring.
 * Main thread only.
 */
interface StopCondition {
    /** Whether this way lets the ring stop now. */
    val met: Boolean
}

/** Walking the steps is a way to stop; walk to stop off, it's met from the start. */
@Module
@InstallIn(SingletonComponent::class)
abstract class StopConditionModule {
    @Binds @IntoSet
    abstract fun walk(walk: WalkToStop): StopCondition
}
