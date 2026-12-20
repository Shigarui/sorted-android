package com.shigarui.sorted.games

import okhttp3.HttpUrl

internal object UpdatePolicy {
    data class Identity(val pkg: String, val code: Long, val version: String, val signer: String, val signerHistory: Set<String> = emptySet(),
        val verifiedRotation: Boolean = false) {
        fun rotates(old: String?) = verifiedRotation && !old.isNullOrBlank() && old != signer &&
            ',' !in old && ',' !in signer && old in signerHistory && signer in signerHistory
        fun accepts(old: String) = signer == old || rotates(old)
    }

    fun blocked(candidate: Identity, installed: Identity?, expected: String?, pinned: String?): String? = when {
        expected != null && candidate.pkg != expected -> "Different package than expected"
        candidate.signer.isBlank() -> "Missing signer"
        pinned != null && !candidate.accepts(pinned) -> "Signer changed since approval"
        installed == null -> null
        installed.pkg != candidate.pkg || !candidate.accepts(installed.signer) -> "Installed signature does not match"
        candidate.code == installed.code -> "Already installed"
        candidate.code < installed.code -> "Older than installed version"
        else -> null
    }

    fun allowed(url: HttpUrl, repo: String, first: Boolean): Boolean {
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        if (ReleaseSources.normalize(repo) != null) return ReleaseSources.allows(repo, url)
        if (url.host == "github.com") return url.encodedPath.startsWith("/$repo/releases/download/", true)
        return !first && url.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com",
            "github-releases.githubusercontent.com")
    }

    // Never choose between flavors with the same score. A filename is a hint only.
    fun preferred(files: List<String>, abis: List<String>): String? {
        val ranks = files.mapNotNull { file ->
            val name = file.lowercase().replace('_', '-')
            if ("debug" in name || "unsigned" in name) return@mapNotNull null
            val abi = when {
                "arm64" in name || "aarch64" in name -> "arm64-v8a"
                "armeabi" in name || "armv7" in name || "arm32" in name -> "armeabi-v7a"
                "x86-64" in name || "x64" in name -> "x86_64"
                "x86" in name -> "x86"
                else -> null
            }
            val rank = if (abi == null) abis.size + (if ("universal" in name) 0 else 1) else abis.indexOf(abi)
            if (rank < 0) null else file to rank
        }
        val best = ranks.minOfOrNull { it.second } ?: return null
        return ranks.singleOrNull { it.second == best }?.first
    }
}
