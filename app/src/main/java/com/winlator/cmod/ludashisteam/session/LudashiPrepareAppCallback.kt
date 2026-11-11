package com.winlator.cmod.ludashisteam.session


fun interface LudashiPrepareAppCallback {
    fun onPrepareResult(ok: Boolean, error: String)
}
