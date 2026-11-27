package com.winlator.cmod.stores

import com.winlator.cmod.modules.runtime.StoresStubActivity
import com.winlator.cmod.modules.runtime.StoresStubFragment
import com.winlator.cmod.modules.runtime.StoresStubService
import com.winlator.cmod.stores.api.StoresContract

class StoreActivity : StoresStubActivity(StoresContract.KIND_STORE)
class StoreSettingsScreen : StoresStubActivity(StoresContract.KIND_STORE_SETTINGS)
class StoreLoginActivity : StoresStubActivity(StoresContract.KIND_STORE_LOGIN)
class StoreDetailActivity : StoresStubActivity(StoresContract.KIND_STORE_DETAIL)

class StoreDownloadService : StoresStubService(StoresContract.SERVICE_STORE, 311)

class StoreDetailFragment : StoresStubFragment(StoresContract.FRAGMENT_STORE_DETAIL)
