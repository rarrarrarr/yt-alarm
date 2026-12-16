package com.ytalarm.ui.pair

import com.ytalarm.pair.SyncStatus

/**
 * What a screen says when the paired phones' alarms no longer match (PairSync), or null when they do. Updating is
 * pairing again on the Two phones screen: [here] is that screen, which says what to choose; elsewhere it says where.
 */
fun syncText(status: SyncStatus?, partner: String, here: Boolean): String? = when (status) {
    null, SyncStatus.SYNCED -> null
    SyncStatus.MINE_CHANGED ->
        if (here) {
            "Not synced: you changed this alarm since pairing. To update $partner, choose Send my alarm here and Get " +
                "an alarm on $partner, then touch the phones."
        } else {
            "Not synced: you changed this alarm. Update $partner from Settings › Two phones."
        }
    SyncStatus.THEIRS_CHANGED ->
        if (here) {
            "Not synced: $partner's alarm changed. To get it, choose Get an alarm here and Send my alarm on " +
                "$partner, then touch the phones."
        } else {
            "Not synced: $partner's alarm changed. Get it from Settings › Two phones."
        }
    SyncStatus.BOTH_CHANGED ->
        if (here) {
            "Not synced: both alarms changed. Choose Send my alarm on the phone whose alarm to keep, Get an alarm " +
                "on the other, then touch the phones."
        } else {
            "Not synced: both alarms changed. Choose which to keep in Settings › Two phones."
        }
}
