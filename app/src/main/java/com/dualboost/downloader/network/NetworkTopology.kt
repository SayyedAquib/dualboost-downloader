package com.dualboost.downloader.network

/**
 * Explicit listener lifecycle state for [DualNetworkManager].
 * Prevents duplicate ConnectivityManager callback registrations and leaks.
 */
enum class NetworkListenerState {
    STOPPED,
    LISTENING;

    fun canTransitionTo(next: NetworkListenerState): Boolean = this != next
}

/**
 * Explicit on-demand cellular radio keep-alive state machine.
 */
enum class CellularKeepAliveState {
    IDLE,
    REQUESTING,
    ACTIVE,
    FAILED;

    val isActiveOrPending: Boolean
        get() = this == REQUESTING || this == ACTIVE

    fun canTransitionTo(next: CellularKeepAliveState): Boolean {
        if (this == next) return true
        return when (this) {
            IDLE -> next == REQUESTING
            REQUESTING -> next == ACTIVE || next == FAILED || next == IDLE
            ACTIVE -> next == IDLE || next == FAILED
            FAILED -> next == REQUESTING || next == IDLE
        }
    }
}

/**
 * Explicit composite state model representing the aggregated network topology.
 * Synthesizes multiple independent physical network states (Wi-Fi, Cellular, Roaming, VPN, Modem Sleep)
 * into a single unified source of truth for the UI, Foreground Service, Engine, and AI agents.
 */
enum class NetworkTopology(
    val id: String,
    val displayName: String,
    val isDualChannelAvailable: Boolean
) {
    /** No network interfaces with Internet connectivity are available. */
    DISCONNECTED(
        id = "disconnected",
        displayName = "No Internet Connection",
        isDualChannelAvailable = false
    ),

    /** Only Wi-Fi is connected and available for transfer. */
    WIFI_ONLY(
        id = "wifi_only",
        displayName = "Wi-Fi Only",
        isDualChannelAvailable = false
    ),

    /** Only Cellular is connected and available for transfer. */
    CELLULAR_ONLY(
        id = "cellular_only",
        displayName = "Cellular Only",
        isDualChannelAvailable = false
    ),

    /** Both Wi-Fi and Cellular are active, unlocked, and bonding simultaneously. */
    DUAL_CHANNEL(
        id = "dual_channel",
        displayName = "DualBoost Active (Wi-Fi + Cellular)",
        isDualChannelAvailable = true
    ),

    /** Wi-Fi is active, but Cellular is blocked by the international roaming safeguard. */
    ROAMING_SAFEGUARD(
        id = "roaming_safeguard",
        displayName = "Roaming Safeguard Active",
        isDualChannelAvailable = false
    ),

    /** System VPN is active over both radios; traffic securely multiplexes through the VPN tunnel. */
    VPN_TUNNEL(
        id = "vpn_tunnel",
        displayName = "VPN Encrypted Multiplexing",
        isDualChannelAvailable = true
    ),

    /** System VPN is active over only a single physical radio. */
    VPN_SINGLE_CHANNEL(
        id = "vpn_single_channel",
        displayName = "VPN Active (Single Interface)",
        isDualChannelAvailable = false
    ),

    /** Wi-Fi is active, but the carrier modem is in deep standby sleep. */
    MODEM_STANDBY(
        id = "modem_standby",
        displayName = "Carrier Modem Standby",
        isDualChannelAvailable = false
    );

    val showsVpnBanner: Boolean get() = this == VPN_TUNNEL || this == VPN_SINGLE_CHANNEL
    val showsRoamingBanner: Boolean get() = this == ROAMING_SAFEGUARD

    companion object {
        fun resolve(
            isWifiAvailable: Boolean,
            isCellularAvailable: Boolean,
            isRoamingActive: Boolean,
            isVpnActive: Boolean,
            isModemStandbyDetected: Boolean
        ): NetworkTopology {
            if (!isWifiAvailable && !isCellularAvailable) return DISCONNECTED
            if (isRoamingActive) return ROAMING_SAFEGUARD
            if (isVpnActive) {
                return if (isWifiAvailable && isCellularAvailable) VPN_TUNNEL else VPN_SINGLE_CHANNEL
            }
            if (isWifiAvailable && isCellularAvailable) return DUAL_CHANNEL
            if (isWifiAvailable) {
                return if (isModemStandbyDetected) MODEM_STANDBY else WIFI_ONLY
            }
            return CELLULAR_ONLY
        }
    }
}
