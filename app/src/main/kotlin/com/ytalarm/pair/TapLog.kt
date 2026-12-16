package com.ytalarm.pair

import com.ytalarm.AppWork
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

/**
 * One exchange with another phone, for the alarm log: how it ended, whether this phone was the [reader] (or the card),
 * how long it took in [ms] (the reader from SELECT to its last answer, the card from SELECT to its end), and [ring],
 * this phone's ring then (null when it wasn't ringing).
 */
data class TapEvent(val outcome: TapOutcome, val reader: Boolean, val ms: Long, val ring: String?)

/** Where Taps reports each exchange. An interface so TapsTest needs no log. */
fun interface TapLogger {
    fun log(event: TapEvent)
}

/** Each exchange as a TAP line in the alarm log, under this phone's ring, with the other phone's ring next to it. */
class AlarmTapLogger @Inject constructor(private val log: AlarmLog, private val appWork: AppWork) : TapLogger {
    override fun log(event: TapEvent) {
        val detail = detail(event)
        // From the binder thread NFC calls back on, for the reader: AppWork takes it from there.
        appWork.launch { log.add(LogKind.TAP, event.ring, *detail) }
    }

    internal companion object {
        /** The line's fields; LogText.tap says them in words. */
        fun detail(e: TapEvent): Array<Pair<String, Any>> {
            val d = mutableListOf<Pair<String, Any>>(
                "role" to if (e.reader) "reader" else "card",
                "ms" to e.ms,
            )
            d += "result" to when (val o = e.outcome) {
                is TapOutcome.Tapped -> {
                    d += "action" to o.action.name.lowercase()
                    o.theirRingId?.let { d += "theirRing" to it }
                    if (o.repeat) d += "repeat" to true
                    "tapped"
                }
                is TapOutcome.Paired -> {
                    d += "got" to (o.alarm != null)
                    if (o.repeat) d += "repeat" to true
                    "paired"
                }
                TapOutcome.OtherNotReady -> "not ready"
                TapOutcome.NotOurApp -> "not our app"
                is TapOutcome.Mismatch -> {
                    d += "ours" to o.ours.name.lowercase()
                    d += "theirs" to o.theirs.name.lowercase()
                    "mismatch"
                }
                is TapOutcome.OtherVersion -> {
                    d += "theirs" to o.theirs.toLong()
                    "other version"
                }
                TapOutcome.NotPaired -> "not paired"
                TapOutcome.BadProof -> "bad proof"
                is TapOutcome.LinkLost -> {
                    d += "step" to o.step
                    "link lost"
                }
                TapOutcome.Malformed -> "malformed"
            }
            return d.toTypedArray()
        }
    }
}

/** Where taps are logged. A module of its own so tests can replace it (@UninstallModules, @BindValue). */
@Module
@InstallIn(SingletonComponent::class)
abstract class TapLogModule {
    @Binds
    abstract fun logger(real: AlarmTapLogger): TapLogger
}
