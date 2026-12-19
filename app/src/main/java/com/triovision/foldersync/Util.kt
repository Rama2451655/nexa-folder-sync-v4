package com.triovision.foldersync

import android.util.Base64

/** Replace characters OneDrive does not allow in file/folder names. */
fun sanitizeName(name: String): String {
    var s = name.replace(Regex("[\"*:<>?/\\\\|\\u0000-\\u001F]"), "_").trim().trimEnd('.', ' ')
    // SharePoint / OneDrive refuse these names, which would make the upload fail.
    if (s.startsWith("~$")) s = "_" + s.drop(1)
    if (s.startsWith("_vti_", ignoreCase = true)) s = "_" + s
    val stem = s.substringBefore('.').uppercase()
    if (stem in setOf("CON", "PRN", "AUX", "NUL") || Regex("^(COM|LPT)[0-9]$").matches(stem)) s = "_$s"
    if (s.equals(".lock", true) || s.equals("desktop.ini", true) || s.equals("forms", true)) s = "_$s"
    return if (s.isEmpty()) "_" else s
}

/** True when [raw] is a OneDrive or SharePoint sharing link (`https://...`). */
fun isSharingUrl(raw: String): Boolean {
    val t = raw.trim()
    return t.startsWith("https://", ignoreCase = true) || t.startsWith("http://", ignoreCase = true)
}

/** Encodes a sharing URL into Microsoft Graph's `u!<base64url>` shareId format. */
fun encodeSharingUrl(url: String): String {
    val b64 = Base64.encodeToString(url.trim().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    return "u!$b64"
}

/**
 * Normalizes a OneDrive destination path or preserves a sharing URL (`https://...`).
 * Strips leading drive letters (e.g. `D:/`, `D_`) and leading local OneDrive folder prefixes
 * (`OneDrive`, `OneDrive - ...`) so pasting a Windows OneDrive path like
 * `D:\OneDrive - TrioVisoin Compoiste Technologies Pvt LTd\Desktop\images`
 * resolves cleanly to `Desktop/images`.
 */
fun normalizeRemotePath(raw: String): String {
    val trimmed = raw.trim()
    if (isSharingUrl(trimmed)) return trimmed

    var parts = trimmed
        .replace('\\', '/')
        .split('/')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "." }

    while (parts.isNotEmpty() && parts.first().matches(Regex("^[A-Za-z][:_]?$"))) {
        parts = parts.drop(1)
    }
    while (parts.isNotEmpty() && parts.first().startsWith("OneDrive", ignoreCase = true)) {
        parts = parts.drop(1)
    }

    return parts.joinToString("/") { sanitizeName(it) }
}

/** Join two remote path parts ("" + "a" -> "a", "a" + "b" -> "a/b"). */
fun joinPath(a: String, b: String): String = if (a.isEmpty()) b else "$a/$b"

/** 75.0 -> "1:15", 3700.0 -> "1:01:40". */
fun formatTime(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}

/**
 * Turns a raw server reply into one readable line. Microsoft's front door sometimes answers with a whole
 * HTML error page; this strips it, explains the common "Invalid URL" case and keeps any text before it.
 */
fun cleanErrorText(raw: String): String {
    val start = raw.indexOf('<')
    val text = if (start < 0 || raw.indexOf('>', start) < 0) {
        raw
    } else {
        val prefix = raw.substring(0, start)
        val html = raw.substring(start)
        val body = if (html.contains("Invalid URL", ignoreCase = true)) {
            "the link was rejected as invalid. Use the link from Share, then Copy link, not the browser address bar."
        } else {
            html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("<[^>]*>"), " ")
        }
        prefix + body
    }
    val oneLine = text.replace("&nbsp;", " ").replace(Regex("\\s+"), " ").trim()
    val short = if (oneLine.length > 240) oneLine.take(240).trimEnd() + "..." else oneLine
    return short.ifEmpty { "no details from the server" }
}

/**
 * A SharePoint / OneDrive address pulled apart into the pieces the app needs.
 * Pure Kotlin (no Android classes) so it can be unit-tested on a plain JVM.
 */
data class SharePointAddress(
    val host: String,
    /** "sites", "teams" or "personal" - or "" when the address does not point into a site. */
    val siteCollection: String,
    val siteName: String,
    /** Path segments after the site, e.g. ["Documents", "ram"]. */
    val restSegments: List<String>,
    /** True for an address copied from the browser (".../my?id=...", "fromShare=true"): NOT a sharing link. */
    val isBrowserAddress: Boolean,
    /** The `share=` token of a browser address, if present. */
    val shareToken: String
) {
    val hasSite: Boolean get() = siteName.isNotEmpty()

    /** The real sharing link rebuilt from a browser address' share token, or null when that is not possible. */
    fun rebuiltSharingLink(): String? {
        if (!isBrowserAddress || shareToken.isEmpty() || siteName.isEmpty()) return null
        val kind = when (siteCollection.lowercase()) {
            "personal" -> "g/personal"
            "teams" -> "t"
            else -> "s"
        }
        return "https://$host/:f:/$kind/$siteName/$shareToken"
    }

    /** Folder path inside the site's document library (library name and any trailing .aspx removed). */
    fun folderSegments(): List<String> {
        var s = restSegments
        if (s.isNotEmpty() && (s[0].equals("Shared Documents", ignoreCase = true) || s[0].equals("Documents", ignoreCase = true))) {
            s = s.drop(1)
        }
        if (s.isNotEmpty() && s.last().endsWith(".aspx", ignoreCase = true)) s = s.dropLast(1)
        return s
    }
}

private fun urlDecode(text: String, plusIsSpace: Boolean): String = try {
    java.net.URLDecoder.decode(if (plusIsSpace) text else text.replace("+", "%2B"), "UTF-8")
} catch (_: Exception) {
    text
}

fun parseSharePointAddress(raw: String): SharePointAddress {
    val none = SharePointAddress("", "", "", emptyList(), false, "")
    val text = raw.trim()
    val afterScheme = text.substringAfter("://", "")
    if (afterScheme.isEmpty()) return none

    val hostEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) afterScheme.length else it }
    val host = afterScheme.substring(0, hostEnd).substringAfterLast('@').substringBefore(':')
    val remainder = afterScheme.substring(hostEnd).substringBefore('#')
    val pathSegments = remainder.substringBefore('?').split('/').filter { it.isNotEmpty() }.map { urlDecode(it, false) }
    val query = HashMap<String, String>()
    remainder.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.forEach { pair ->
        val k = urlDecode(pair.substringBefore('='), true)
        if (!query.containsKey(k)) query[k] = urlDecode(pair.substringAfter('=', ""), true)
    }

    if (!host.contains(".sharepoint.com", ignoreCase = true)) return none.copy(host = host)

    val kinds = setOf("sites", "teams", "personal")
    val idParam = query["id"].orEmpty()
    val idSegments = idParam.split('/').filter { it.isNotEmpty() }
    val idRest: List<String>? =
        if (idSegments.size >= 2 && idSegments[0].lowercase() in kinds) idSegments.drop(2) else null

    var collection = ""
    var name = ""
    var rest: List<String> = emptyList()
    if (pathSegments.size >= 2 && pathSegments[0].lowercase() in kinds) {
        collection = pathSegments[0]
        name = pathSegments[1]
        rest = idRest ?: pathSegments.drop(2)
    } else if (idRest != null) {
        collection = idSegments[0]
        name = idSegments[1]
        rest = idRest
    }

    val isBrowser = idParam.isNotEmpty() ||
        pathSegments.firstOrNull().equals("my", ignoreCase = true) ||
        text.contains("fromShare=true", ignoreCase = true)

    return SharePointAddress(host, collection, name, rest, isBrowser, query["share"].orEmpty())
}

/**
 * True when Microsoft's sign-in answer means "an administrator must approve this app first"
 * (AADSTS90094 / AADSTS65001 / consent_required ...), as opposed to a wrong password, a cancelled sign-in, etc.
 */
fun isAdminApprovalError(code: String?, text: String?): Boolean {
    val t = ((code ?: "") + " " + (text ?: "")).lowercase()
    return "aadsts90094" in t || "aadsts65001" in t || "consent_required" in t ||
        ("admin" in t && ("approv" in t || "consent" in t || "grant" in t || "permission" in t))
}

/**
 * Link an organisation's administrator can open once to approve exactly [scopes] for this app
 * (Microsoft identity platform v2 admin-consent endpoint).
 */
fun adminConsentUrl(clientId: String, redirectUri: String, scopes: List<String>, tenant: String = "organizations"): String {
    fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    val scope = scopes.joinToString(" ") { "https://graph.microsoft.com/$it" }
    return "https://login.microsoftonline.com/$tenant/v2.0/adminconsent?client_id=${enc(clientId)}" +
        "&scope=${enc(scope)}&redirect_uri=${enc(redirectUri)}"
}
