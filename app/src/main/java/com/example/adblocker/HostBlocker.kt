package com.example.adblocker

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader

object HostBlocker {
    private val blockedDomains = HashSet<String>()
    private var isLoaded = false

    fun init(context: Context) {
        if (isLoaded) return
        try {
            context.assets.open("hosts.txt").use { input ->
                BufferedReader(InputStreamReader(input)).forEachLine { rawLine ->
                    val line = rawLine.trim().lowercase()
                    if (line.isNotEmpty() && !line.startsWith("#")) {
                        val parts = line.split("\\s+".toRegex())
                        val domain = if (parts.size >= 2) parts[1] else parts[0]
                        if (domain != "localhost" && domain != "0.0.0.0" && domain != "127.0.0.1") {
                            blockedDomains.add(domain)
                        }
                    }
                }
            }
            isLoaded = true
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun isBlocked(domain: String): Boolean {
        var current = domain.lowercase().trimEnd('.')
        while (current.contains(".")) {
            if (blockedDomains.contains(current)) return true
            current = current.substringAfter(".")
        }
        return false
    }
}
