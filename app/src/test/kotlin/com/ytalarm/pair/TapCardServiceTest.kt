package com.ytalarm.pair

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import android.nfc.cardemulation.HostApduService
import com.ytalarm.R
import com.ytalarm.hiltFor
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import javax.inject.Inject

/** The card service as Android sees it: declared, bound only by NFC, listing the AID the protocol selects. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class TapCardServiceTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var taps: Taps
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test fun answersAsTapsSays() {
        val service = Robolectric.buildService(TapCardService::class.java).create().get()
        taps.arm(Armed.Receive("Me", PairingKeys.generate()))
        val answer = service.processCommandApdu(Apdu.SELECT, null)
        assertEquals(Apdu.SW_OK, Apdu.sw(answer))
        assertArrayEquals(byteArrayOf(TapProtocol.VERSION.toByte(), Mode.RECEIVE.code.toByte()), Apdu.body(answer))
        service.onDeactivated(HostApduService.DEACTIVATION_LINK_LOSS)
    }

    @Test fun isDeclaredForNfcOnlyAndBeforeTheFirstUnlock() {
        val info = app.packageManager.getServiceInfo(
            ComponentName(app, TapCardService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertEquals("android.permission.BIND_NFC_SERVICE", info.permission)
        assertTrue(info.exported)
        assertTrue(info.directBootAware)
        assertEquals(R.xml.tap_card, info.metaData.getInt(HostApduService.SERVICE_META_DATA))
    }

    @Test fun listsTheAidTheProtocolSelects() {
        val aids = mutableListOf<String>()
        app.resources.getXml(R.xml.tap_card).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "aid-filter") {
                    aids += xml.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
                }
            }
        }
        assertEquals(listOf(Apdu.AID.joinToString("") { "%02X".format(it) }), aids)
    }
}
