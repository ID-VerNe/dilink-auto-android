package com.dilinkauto.server.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Reads the current WiFi gateway IP.
 *
 * Uses [ConnectivityManager.getLinkProperties] on the active `TRANSPORT_WIFI`
 * network to find the default IPv4 route's gateway address, surviving devices
 * where WiFi is unavailable, `CONNECTIVITY_SERVICE` returns null, or the
 * framework is stubbed under test.
 *
 * That lookup was duplicated verbatim at two sites
 * (docs/audit-srp-dry.md DRY-7): the car service's gateway-based phone-IP
 * fallback, and the car UI's ManualConnectBox default. Both wrapped it in the
 * same try/catch.
 *
 * Lives in app-server rather than protocol-core because it is Android-framework
 * code; it is `internal` so it cannot be mistaken for part of the protocol
 * surface. The phone's `CarIpLocator` intentionally does *not* use this — it
 * receives an injected `ConnectivityManager` to avoid a static Service reference.
 */
internal object WifiGatewayProbe {

    /**
     * @return the gateway IP, or null when WiFi is unavailable, the service
     *   cannot be obtained, or the gateway is unset.
     */
    fun gatewayIp(context: Context): String? {
        return try {
            val cm = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val network = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
            val linkProps = cm.getLinkProperties(network) ?: return null
            linkProps.routes
                .firstOrNull { route -> isDefaultIpv4Gateway(route.isDefaultRoute, route.gateway) }
                ?.gateway
                ?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Checks whether a route represents a default IPv4 gateway without using
     * `RouteInfo.hasGateway` (API 29+), keeping `minSdk = 26` compatibility.
     */
    internal fun isDefaultIpv4Gateway(isDefaultRoute: Boolean, gateway: InetAddress?): Boolean =
        isDefaultRoute && gateway is Inet4Address && !gateway.isAnyLocalAddress

    /**
     * @return the gateway IP, or [fallback] when unavailable. Convenience for
     *   UI call sites that need a non-null default.
     */
    fun gatewayIpOr(context: Context, fallback: String = ""): String =
        gatewayIp(context) ?: fallback
}
