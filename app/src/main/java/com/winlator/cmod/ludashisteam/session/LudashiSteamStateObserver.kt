package com.winlator.cmod.ludashisteam.session


interface LudashiSteamStateObserver {
    fun onStateChanged(state: Int)
    fun onClientMessage(emsg: Int, eresult: Int, body: ByteArray)
}
