package com.teatv.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.teatv.app.chat.points.PointsRepository
import okhttp3.Cache

/** Единый ImageLoader + инициализация репозитория баллов и сетевого наблюдателя. */
class TeaApp : Application(), ImageLoaderFactory {

    private var lastNetworkHandle: Long? = null
    private var lastHasVpn: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        PointsRepository.init(this)
        registerNetworkObserver()
    }

    private fun registerNetworkObserver() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val handle = network.networkHandle
                    val changed = lastNetworkHandle != null && lastNetworkHandle != handle
                    lastNetworkHandle = handle
                    if (changed) {
                        PointsRepository.onNetworkChanged()
                    }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) {
                    val hasVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    val changed = lastHasVpn != null && lastHasVpn != hasVpn
                    lastHasVpn = hasVpn
                    if (changed) {
                        PointsRepository.onNetworkChanged()
                    }
                }

                override fun onLost(network: Network) {
                    if (lastNetworkHandle == network.networkHandle) {
                        PointsRepository.onNetworkChanged()
                    }
                }
            })
        }
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .okHttpClient {
                PointsRepository.httpClient().newBuilder()
                    .cache(Cache(cacheDir.resolve("coil_http"), 50L * 1024 * 1024))
                    .build()
            }
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_emotes"))
                    .maxSizeBytes(128L * 1024 * 1024)
                    .build()
            }
            .crossfade(false)
            .build()
}
