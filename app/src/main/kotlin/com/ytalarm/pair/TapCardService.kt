package com.ytalarm.pair

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Answers another phone's reader as a contactless card (res/xml/tap_card.xml lists the app's AID). Android starts it
 * whenever a reader selects that AID, with the app open or not, so it's always declared; [Taps] decides what to say,
 * and says "not armed" unless the phone is armed or just confirmed a tap. Its name is stored by Android for the AID:
 * don't rename it.
 */
@AndroidEntryPoint
class TapCardService : HostApduService() {
    @Inject lateinit var taps: Taps

    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray = taps.cardCommand(commandApdu)

    override fun onDeactivated(reason: Int) = taps.cardDeactivated()
}
