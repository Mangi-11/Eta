package io.github.mangi.eta.agent.memory.openviking

import org.json.JSONArray
import org.json.JSONObject

internal object OpenVikingUriPolicy {
    fun validate(raw: String): String {
        if (raw == "viking://") return raw
        require(raw.length in 10..2048 && raw.startsWith("viking://"))
        // No encoded traversal, authority confusion, query, or alternate scheme handling.
        require(raw.none { it.isISOControl() || it in "%\\?#@<>\"" })
        val path = raw.removePrefix("viking://").trimEnd('/')
        require(path.substringBefore('/') in setOf("~", "user", "agent", "resources", "system"))
        require(path.split('/').none { it.isBlank() || it == "." || it == ".." })
        return raw.trimEnd('/')
    }

    fun entries(value: Any?): JSONArray = when (value) {
        is JSONArray -> value
        is JSONObject -> value.optJSONArray("entries") ?: value.optJSONArray("items") ?: value.optJSONArray("files") ?: JSONArray()
        else -> JSONArray()
    }

    fun verifiedForgetTarget(raw: String, actorPeer: String, listing: Any?): String {
        val uri = validate(raw)
        require(uri.removePrefix("viking://").substringBefore('/') in setOf("~", "user", "agent") && uri.contains("/memories/") && !uri.endsWith("/memories"))
        val entries = entries(listing)
        val match = (0 until entries.length()).mapNotNull(entries::optJSONObject).singleOrNull { entry ->
            val listedUri = runCatching { validate(entry.optString("uri")) }.getOrNull() ?: return@singleOrNull false
            val explicitOwner = entry.optString("peer_id", entry.optString("actor_peer")) == actorPeer
            val canonicalOwner = isActorMemoryPath(listedUri, actorPeer)
            val sameEntry = listedUri == uri || canonicalPeerAliasMatch(uri, listedUri, actorPeer) ||
                explicitOwner && canonicalMemorySuffixMatch(uri, listedUri)
            val isDirectory = entry.opt("isDir") == true || entry.opt("is_dir") == true || entry.opt("is_directory") == true ||
                entry.optString("type") in setOf("directory", "dir")
            val isFile = entry.opt("isDir") == false || entry.opt("is_dir") == false || entry.optString("type") == "file"
            sameEntry && !isDirectory && isFile && (explicitOwner || canonicalOwner) && entry.optString("access") != "denied"
        }
        require(match != null) { "Actor ownership is not verifiable" }
        return validate(match.optString("uri"))
    }

    /** Descend only through an actual directory returned by the authenticated parent listing.
     * This permits nested files without trusting caller-supplied account/actor path segments. */
    fun forgetChildDirectory(raw: String, listing: Any?): String? {
        val target = validate(raw)
        val targetPrefix = target.substringBefore("/memories")
        val targetSuffix = target.substringAfter("/memories", "")
        val entries = entries(listing)
        return (0 until entries.length()).mapNotNull(entries::optJSONObject).mapNotNull { entry ->
            if (entry.opt("isDir") == false || entry.opt("is_dir") == false || entry.optString("type") == "file") return@mapNotNull null
            if (entry.opt("isDir") != true && entry.opt("is_dir") != true && entry.opt("is_directory") != true &&
                entry.optString("type") !in setOf("dir", "directory")) return@mapNotNull null
            val directory = runCatching { validate(entry.optString("uri")) }.getOrNull() ?: return@mapNotNull null
            directory.takeIf {
                val directorySuffix = it.substringAfter("/memories", "")
                val directoryPrefix = it.substringBefore("/memories", "")
                directorySuffix.isNotEmpty() && targetSuffix.startsWith("$directorySuffix/") &&
                    (directoryPrefix == targetPrefix || targetPrefix.startsWith("viking://~/") &&
                        directoryPrefix.replace(Regex("^viking://user/[^/]+"), "viking://~") == targetPrefix)
            }
        }.singleOrNull()
    }

    private fun isActorMemoryPath(uri: String, actorPeer: String): Boolean =
        uri.startsWith("viking://~/peers/$actorPeer/memories/") ||
            uri.startsWith("viking://agent/$actorPeer/memories/") ||
            Regex("^viking://user/[^/]+/peers/${Regex.escape(actorPeer)}/memories/.+").matches(uri)

    private fun canonicalPeerAliasMatch(requested: String, listed: String, actorPeer: String): Boolean {
        if (!isActorMemoryPath(listed, actorPeer)) return false
        val marker = "/peers/$actorPeer/memories/"
        val suffix = listed.substringAfter(marker, "")
        return suffix.isNotBlank() && (requested == "viking://~/peers/$actorPeer/memories/$suffix" ||
            requested == "viking://agent/$actorPeer/memories/$suffix")
    }

    private fun canonicalMemorySuffixMatch(requested: String, listed: String): Boolean {
        if (!requested.startsWith("viking://~/")) return false
        val listedSuffix = listed.substringAfter("/memories/", "")
        val requestedSuffix = requested.substringAfter("/memories/", "")
        return listedSuffix.isNotBlank() && requestedSuffix == listedSuffix
    }
}
