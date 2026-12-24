package com.kotestrategyz.android

import android.net.ConnectivityManager
import android.net.VpnService
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.io.FileDescriptor
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import android.system.Os

/**
 * Narrow Android-side endpoint for the future AWG/JNI DIRECT socket bridge.
 *
 * The native caller retains ownership of its descriptor. bindSocketFd() duplicates
 * it for Android binding; the duplicate is always closed here. The native caller
 * must close its original exactly once after the result, success or failure, and
 * must never retry it on the process-default network.
 * This class does not enable DIRECT packet forwarding by itself.
 */
object KszPhysicalNetworkSocketBinder {
    const val OK = 0
    const val NETWORK_UNAVAILABLE = -1
    const val NETWORK_MISMATCH = -2
    const val STALE_GENERATION = -3
    const val NETWORK_NOT_VALIDATED = -4
    const val BIND_FAILED = -5
    const val SOURCE_NOT_ON_NETWORK = -6
    const val FD_DUPLICATION_FAILED = -7
    const val PROTECT_FAILED = -8

    private val lock = Any()
    @Volatile private var selectedNetwork: Network? = null
    @Volatile private var selectedNetworkId: Int = -1
    @Volatile private var selectedGeneration: Long = 0L
    @Volatile private var selectedConnectivity: ConnectivityManager? = null

    /**
     * Publish only an explicitly selected physical network. The caller must
     * advance generation for every selection, loss, or material network change.
     */
    @JvmStatic
    fun publishSelectedNetwork(
        connectivity: ConnectivityManager,
        network: Network?,
        generation: Long,
    ): Int = synchronized(lock) {
        if (generation <= selectedGeneration) return@synchronized STALE_GENERATION
        // Invalidate the previous selection before inspecting the replacement.
        // A failed publish must never leave an old underlay eligible for binding.
        selectedNetwork = null
        selectedNetworkId = -1
        selectedConnectivity = null
        selectedGeneration = generation
        if (network == null) return@synchronized NETWORK_UNAVAILABLE
        val capabilities = connectivity.getNetworkCapabilities(network)
            ?: return@synchronized NETWORK_UNAVAILABLE
        val links = connectivity.getLinkProperties(network)
            ?: return@synchronized NETWORK_UNAVAILABLE
        if (!isValidatedPhysical(capabilities) || links.linkAddresses.isEmpty()) {
            return@synchronized NETWORK_NOT_VALIDATED
        }
        selectedNetwork = network
        selectedNetworkId = network.hashCode() and Int.MAX_VALUE
        selectedConnectivity = connectivity
        OK
    }

    /** Invalidate the selected Network; stale callbacks cannot clear a newer generation. */
    @JvmStatic
    fun clearSelectedNetwork(generation: Long): Int = synchronized(lock) {
        if (generation <= selectedGeneration) return@synchronized STALE_GENERATION
        selectedNetwork = null
        selectedNetworkId = -1
        selectedConnectivity = null
        selectedGeneration = generation
        NETWORK_UNAVAILABLE
    }

    /**
     * Bind an unconnected descriptor to the exact published Network.
     * On any non-OK result, the native owner must close the descriptor.
     */
    @JvmStatic
    fun bindSocket(
        connectivity: ConnectivityManager,
        descriptor: FileDescriptor,
        expectedNetworkId: Int,
        expectedGeneration: Long,
    ): Int = synchronized(lock) {
        val network = selectedNetwork ?: return@synchronized NETWORK_UNAVAILABLE
        if (expectedGeneration != selectedGeneration) return@synchronized STALE_GENERATION
        if (expectedNetworkId != selectedNetworkId || network.hashCode() != expectedNetworkId) {
            return@synchronized NETWORK_MISMATCH
        }
        if (!descriptor.valid()) return@synchronized BIND_FAILED
        if (!stillValidated(connectivity, network)) return@synchronized NETWORK_NOT_VALIDATED
        try {
            network.bindSocket(descriptor)
        } catch (_: IOException) {
            return@synchronized BIND_FAILED
        } catch (_: RuntimeException) {
            return@synchronized BIND_FAILED
        }
        // Re-check after the platform call. A stale descriptor is never accepted.
        if (expectedGeneration != selectedGeneration || selectedNetwork !== network) {
            return@synchronized STALE_GENERATION
        }
        if (!stillValidated(connectivity, network)) return@synchronized NETWORK_NOT_VALIDATED
        OK
    }

    /**
     * Protect a Core-owned outbound socket from this VpnService, then bind it to
     * the currently published physical Network. The duplicate refers to the
     * same kernel socket; only the duplicate descriptor is closed here.
     *
     * Call only inside the Prizrak VpnService process, where both this service
     * and the selected-network publication are local (ADR-0001 / ADR-0012). Any failure is terminal:
     * the native caller must close its original FD and must not retry on default.
     */
    @JvmStatic
    fun protectAndBindSocketFd(
        vpnService: VpnService,
        fd: Int,
        expectedNetworkId: Int,
        expectedGeneration: Long,
    ): Int {
        if (fd < 0) return BIND_FAILED
        val connectivity = selectedConnectivity ?: return NETWORK_UNAVAILABLE
        val duplicate = try {
            ParcelFileDescriptor.fromFd(fd)
        } catch (_: IOException) {
            return FD_DUPLICATION_FAILED
        } catch (_: RuntimeException) {
            return FD_DUPLICATION_FAILED
        }
        return try {
            duplicate.use { pfd ->
                val protected = try {
                    vpnService.protect(pfd.fd)
                } catch (_: RuntimeException) {
                    false
                }
                if (!protected) return@use PROTECT_FAILED
                val bindResult = bindSocket(
                    connectivity,
                    pfd.fileDescriptor,
                    expectedNetworkId,
                    expectedGeneration,
                )
                if (bindResult != OK) return@use bindResult

                // Binding success alone is not proof that the kernel selected
                // an address belonging to this underlay. Verify getsockname()
                // before accepting the socket; a mismatch is terminal.
                val socketAddress = try {
                    Os.getsockname(pfd.fileDescriptor) as? InetSocketAddress
                } catch (_: android.system.ErrnoException) {
                    null
                } catch (_: RuntimeException) {
                    null
                } ?: return@use SOURCE_NOT_ON_NETWORK
                verifySourceAddress(
                    connectivity,
                    socketAddress.address,
                    expectedNetworkId,
                    expectedGeneration,
                )
            }
        } catch (_: IOException) {
            BIND_FAILED
        } catch (_: RuntimeException) {
            BIND_FAILED
        }
    }

    /**
     * JNI-friendly entry point. ParcelFileDescriptor.fromFd duplicates the
     * caller's descriptor: Android binds and closes only the duplicate, while
     * Go remains the sole owner of the original and closes it exactly once.
     */
    @JvmStatic
    fun bindSocketFd(
        fd: Int,
        expectedNetworkId: Int,
        expectedGeneration: Long,
    ): Int {
        if (fd < 0) return BIND_FAILED
        val connectivity = selectedConnectivity ?: return NETWORK_UNAVAILABLE
        val duplicate = try {
            ParcelFileDescriptor.fromFd(fd)
        } catch (_: IOException) {
            return FD_DUPLICATION_FAILED
        } catch (_: RuntimeException) {
            return FD_DUPLICATION_FAILED
        }
        return try {
            duplicate.use { pfd ->
                bindSocket(connectivity, pfd.fileDescriptor, expectedNetworkId, expectedGeneration)
            }
        } catch (_: IOException) {
            BIND_FAILED
        } catch (_: RuntimeException) {
            BIND_FAILED
        }
    }

    /**
     * JNI entry point: duplicate the Go-owned socket descriptor, inspect its
     * kernel-selected local address, and validate it against the same Network
     * identity/generation that was used for bindSocketFd().
     */
    @JvmStatic
    fun verifySocketSourceFd(
        fd: Int,
        expectedNetworkId: Int,
        expectedGeneration: Long,
    ): Int {
        if (fd < 0) return BIND_FAILED
        val connectivity = selectedConnectivity ?: return NETWORK_UNAVAILABLE
        val duplicate = try {
            ParcelFileDescriptor.fromFd(fd)
        } catch (_: IOException) {
            return FD_DUPLICATION_FAILED
        } catch (_: RuntimeException) {
            return FD_DUPLICATION_FAILED
        }
        return try {
            duplicate.use { pfd ->
                val socketAddress = Os.getsockname(pfd.fileDescriptor) as? InetSocketAddress
                    ?: return@use SOURCE_NOT_ON_NETWORK
                verifySourceAddress(connectivity, socketAddress.address, expectedNetworkId, expectedGeneration)
            }
        } catch (_: android.system.ErrnoException) {
            SOURCE_NOT_ON_NETWORK
        } catch (_: IOException) {
            SOURCE_NOT_ON_NETWORK
        } catch (_: RuntimeException) {
            SOURCE_NOT_ON_NETWORK
        }
    }

    /** Verify getsockname() output against the selected Network's current links. */
    @JvmStatic
    fun verifySourceAddress(
        connectivity: ConnectivityManager,
        source: InetAddress?,
        expectedNetworkId: Int,
        expectedGeneration: Long,
    ): Int = synchronized(lock) {
        val network = selectedNetwork ?: return@synchronized NETWORK_UNAVAILABLE
        if (expectedGeneration != selectedGeneration) return@synchronized STALE_GENERATION
        if (expectedNetworkId != selectedNetworkId) return@synchronized NETWORK_MISMATCH
        if (!stillValidated(connectivity, network)) return@synchronized NETWORK_NOT_VALIDATED
        val address = source ?: return@synchronized SOURCE_NOT_ON_NETWORK
        val links: LinkProperties = connectivity.getLinkProperties(network)
            ?: return@synchronized NETWORK_UNAVAILABLE
        if (links.linkAddresses.any { it.address == address && !address.isAnyLocalAddress && !address.isLoopbackAddress }) {
            OK
        } else {
            SOURCE_NOT_ON_NETWORK
        }
    }

    private fun stillValidated(connectivity: ConnectivityManager, network: Network): Boolean {
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        val links = connectivity.getLinkProperties(network) ?: return false
        return isValidatedPhysical(capabilities) && links.linkAddresses.isNotEmpty()
    }

    private fun isValidatedPhysical(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
}
