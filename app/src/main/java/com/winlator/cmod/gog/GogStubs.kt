package com.winlator.cmod.gog

import com.winlator.cmod.modules.runtime.StoresStubActivity
import com.winlator.cmod.modules.runtime.StoresStubService
import com.winlator.cmod.stores.api.StoresContract

class GogActivity : StoresStubActivity(StoresContract.KIND_GOG)
class GogSettingsActivity : StoresStubActivity(StoresContract.KIND_GOG_SETTINGS)
class GogLoginActivity : StoresStubActivity(StoresContract.KIND_GOG_LOGIN)

class GogDownloadService : StoresStubService(StoresContract.SERVICE_GOG, 311)
