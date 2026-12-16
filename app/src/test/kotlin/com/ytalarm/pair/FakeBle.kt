package com.ytalarm.pair

/** A Bluetooth LE radio that only records what it's asked, and lets a test hand the scan what it "hears". */
class FakeBle : BleRadio {
    override var support = BleSupport.READY
    var advertised: ByteArray? = null
    private var onData: ((ByteArray) -> Unit)? = null
    val scanning get() = onData != null

    override fun advertise(data: ByteArray) {
        advertised = data
    }

    override fun stopAdvertise() {
        advertised = null
    }

    override fun scan(prefix: ByteArray, onData: (ByteArray) -> Unit) {
        this.onData = onData
    }

    override fun stopScan() {
        onData = null
    }

    /** The scan hears [data], as Android hands it over. */
    fun hear(data: ByteArray) {
        onData?.invoke(data)
    }
}
