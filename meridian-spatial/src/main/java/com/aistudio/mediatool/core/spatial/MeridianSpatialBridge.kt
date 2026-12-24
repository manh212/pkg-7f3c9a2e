package com.aistudio.mediatool.core.spatial

import android.content.Context
import java.io.IOException
import java.io.InputStream
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Direct callback bridge registered by the host app so meridian-spatial can access
 * ServerAssetVault and VpsTlsPinning in R8-obfuscated release builds without reflection.
 */
object MeridianSpatialBridge {

    fun interface AssetOpener {
        @Throws(IOException::class)
        fun open(context: Context, category: String, fileName: String, feature: String): InputStream
    }

    fun interface BlobResolver {
        @Throws(IOException::class)
        fun resolve(context: Context, url: String): Array<String>
    }

    fun interface SocketFactoryProvider {
        fun get(): SSLSocketFactory?
    }

    fun interface TrustManagerProvider {
        fun get(): X509TrustManager?
    }

    @Volatile
    var assetOpener: AssetOpener? = null

    @Volatile
    var blobResolver: BlobResolver? = null

    @Volatile
    var socketFactoryProvider: SocketFactoryProvider? = null

    @Volatile
    var trustManagerProvider: TrustManagerProvider? = null

    @JvmStatic
    fun register(
        assetOpener: AssetOpener,
        blobResolver: BlobResolver,
        socketFactoryProvider: SocketFactoryProvider,
        trustManagerProvider: TrustManagerProvider,
    ) {
        this.assetOpener = assetOpener
        this.blobResolver = blobResolver
        this.socketFactoryProvider = socketFactoryProvider
        this.trustManagerProvider = trustManagerProvider
    }
}
