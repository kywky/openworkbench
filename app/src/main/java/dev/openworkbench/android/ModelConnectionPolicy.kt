package dev.openworkbench.android

import java.net.URI

object ModelConnectionPolicy {
    fun needsKeyReuseConfirmation(oldBase: String, newBase: String, existingKey: String, newKey: String?): Boolean {
        if (existingKey.isBlank() || !newKey.isNullOrBlank()) return false
        fun origin(value: String): String {
            val uri = URI(value)
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null)
            return uri.scheme.lowercase() + "://" + uri.host.lowercase() + ":" + (if (uri.port == -1) 443 else uri.port)
        }
        return origin(oldBase) != origin(newBase)
    }
}
