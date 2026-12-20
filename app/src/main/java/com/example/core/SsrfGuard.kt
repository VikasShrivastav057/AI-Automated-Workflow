package com.example.core

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

sealed class SsrfCheckResult {
    data class Allowed(val normalizedUrl: String) : SsrfCheckResult()
    data class Blocked(val reason: String) : SsrfCheckResult()
}

/**
 * Outbound URL & address guard protecting the Universal API connector from
 * SSRF against loopback, private RFC1918 networks, link-local metadata endpoints,
 * and unsupported URI schemes.
 */
object SsrfGuard {
    private val blockedHosts = setOf(
        "localhost",
        "localhost.localdomain",
        "metadata.google.internal",
        "metadata",
        "169.254.169.254",
        "0.0.0.0",
        "::1"
    )

    fun validateUrlSyntax(rawUrl: String): SsrfCheckResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return SsrfCheckResult.Blocked("URL cannot be empty.")
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return SsrfCheckResult.Blocked("Invalid URL syntax: ${e.message}")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return SsrfCheckResult.Blocked("Only http and https schemes are permitted.")
        }
        val host = uri.host?.lowercase()
            ?: return SsrfCheckResult.Blocked("URL must include a valid host.")
        if (host in blockedHosts || host.endsWith(".local") || host.endsWith(".internal")) {
            return SsrfCheckResult.Blocked("Blocked host '$host' (loopback or internal endpoint).")
        }
        // Reject raw IPv6 bracketed literals (e.g. [::1], [::ffff:127.0.0.1], [fc00::1], [fe80::1])
        if (host.startsWith("[") && host.endsWith("]")) {
            val bare = host.removeSurrounding("[", "]")
            val addr = try {
                InetAddress.getByName(bare)
            } catch (_: Exception) {
                return SsrfCheckResult.Blocked("Invalid IPv6 host literal: $host.")
            }
            if (isBlockedAddress(addr)) {
                return SsrfCheckResult.Blocked("Blocked private, loopback, or metadata IPv6 address: $host.")
            }
        }
        // Reject raw IPv4, single-integer, octal, or hex IPv4 literals without DNS lookup
        if (host.matches(Regex("^[0-9a-fx.]+$")) && (host.matches(Regex("^\\d+(\\.\\d+){0,3}$")) || host.startsWith("0x"))) {
            val addr = try {
                InetAddress.getByName(host)
            } catch (_: Exception) {
                return SsrfCheckResult.Blocked("Invalid or obfuscated IPv4 host literal: $host.")
            }
            if (isBlockedAddress(addr)) {
                return SsrfCheckResult.Blocked("Blocked private, loopback, or metadata IP address: $host.")
            }
        }
        return SsrfCheckResult.Allowed(uri.toString())
    }

    /** Full check including DNS resolution (must be called on a background IO dispatcher). */
    fun validateWithDns(rawUrl: String): SsrfCheckResult {
        val syntax = validateUrlSyntax(rawUrl)
        if (syntax is SsrfCheckResult.Blocked) return syntax
        val uri = URI((syntax as SsrfCheckResult.Allowed).normalizedUrl)
        val host = uri.host ?: return SsrfCheckResult.Blocked("Missing host.")
        val resolved = try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            return SsrfCheckResult.Blocked("Unable to resolve host '$host': ${e.message}")
        }
        for (addr in resolved) {
            if (isBlockedAddress(addr)) {
                return SsrfCheckResult.Blocked(
                    "Host '$host' resolves to blocked internal address ${addr.hostAddress}."
                )
            }
        }
        return syntax
    }

    internal fun isBlockedAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        if (addr is Inet4Address) {
            val b = addr.address.map { it.toInt() and 0xFF }
            if (b[0] == 100 && b[1] in 64..127) return true // CGNAT 100.64.0.0/10
            if (b[0] == 169 && b[1] == 254) return true     // Link-local / cloud metadata
            if (b[0] == 192 && b[1] == 168) return true
            if (b[0] == 172 && b[1] in 16..31) return true
            if (b[0] == 10 || b[0] == 127 || b[0] == 0) return true
        }
        if (addr is Inet6Address) {
            val firstByte = addr.address[0].toInt() and 0xFF
            if ((firstByte and 0xFE) == 0xFC) return true // Unique local fc00::/7
        }
        return false
    }
}
