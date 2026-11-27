package com.winlator.cmod.steam

import android.os.Bundle
import com.winlator.cmod.modules.runtime.StoresStubActivity
import com.winlator.cmod.modules.runtime.StoresStubFragment
import com.winlator.cmod.modules.runtime.StoresStubService
import com.winlator.cmod.stores.api.StoresContract

class StoresActivity : StoresStubActivity(StoresContract.KIND_STORES)
class SteamActivity : StoresStubActivity(StoresContract.KIND_STEAM)
class SteamFriendsActivity : StoresStubActivity(StoresContract.KIND_STEAM_FRIENDS)
class StoreSettingsActivity : StoresStubActivity(StoresContract.KIND_STEAM_SETTINGS)

class SteamService : StoresStubService(StoresContract.SERVICE_STEAM, 310)

class SteamGameDetailFragment : StoresStubFragment(StoresContract.FRAGMENT_STEAM_DETAIL) {
    companion object {
        fun newInstance(appId: Int) = SteamGameDetailFragment().apply { arguments = Bundle().apply { putInt("appId", appId) } }
    }
}
