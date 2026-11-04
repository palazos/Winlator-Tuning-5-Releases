package com.winlator.cmod.steam.core

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

// Android already registers a provider named BC. That copy does not implement
// AES/CBC/PKCS7Padding, and JavaSteam decrypts depot chunks with that name.
object SteamCrypto {
    fun install() {
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())
    }
}
