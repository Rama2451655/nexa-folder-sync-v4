package com.triovision.foldersync

import android.content.Context
import android.os.Environment
import java.io.File
import java.security.MessageDigest

object SourceSyncConfig {
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun defaultSourcePath(): String =
        File(Environment.getExternalStorageDirectory(), "DCIM").absolutePath

    fun getSourcePath(c: Context): String =
        prefs(c).getString("source_path", defaultSourcePath()).orEmpty().trim()

    fun setSourcePath(c: Context, path: String) {
        prefs(c).edit().putString("source_path", path.trim()).apply()
    }

    fun isAutoSyncEnabled(c: Context): Boolean =
        prefs(c).getBoolean("auto_sync_enabled", false)

    fun setAutoSyncEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("auto_sync_enabled", enabled).apply()
    }

    fun getDestPath(c: Context): String =
        normalizeRemotePath(prefs(c).getString("dest", "").orEmpty())

    fun setDestPath(c: Context, path: String) {
        prefs(c).edit().putString("dest", normalizeRemotePath(path)).apply()
    }

    fun isSkipExisting(c: Context): Boolean =
        prefs(c).getBoolean("skip", true)

    fun setSkipExisting(c: Context, skip: Boolean) {
        prefs(c).edit().putBoolean("skip", skip).apply()
    }

    /** Tracks "remotePath|size|lastModified" so newly added/updated photos upload immediately without duplicates. */
    fun isFileAlreadySynced(c: Context, fingerprint: String): Boolean {
        val set = prefs(c).getStringSet("synced_fingerprints", emptySet()) ?: emptySet()
        return fingerprint in set
    }

    fun markFilesSynced(c: Context, fingerprints: Collection<String>) {
        if (fingerprints.isEmpty()) return
        val existing = prefs(c).getStringSet("synced_fingerprints", emptySet())?.toMutableSet() ?: mutableSetOf()
        existing.addAll(fingerprints)
        prefs(c).edit().putStringSet("synced_fingerprints", existing).apply()
    }

    /** Resolves user-entered path like "DCIM", "/storage/emulated/0/Pictures", or "Download/Work" to a local File directory. */
    fun resolveSourceDir(raw: String): File {
        val trimmed = raw.trim()
        val extRoot = Environment.getExternalStorageDirectory()
        if (trimmed.isEmpty()) return File(extRoot, "DCIM")
        val direct = File(trimmed)
        if (direct.isAbsolute) return direct
        val cleaned = trimmed.removePrefix("/").removePrefix("Internal storage/").removePrefix("Internal storage")
        return if (cleaned.isEmpty()) extRoot else File(extRoot, cleaned)
    }

    fun getLastUploadedFolder(c: Context): String =
        prefs(c).getString("last_uploaded_folder", "").orEmpty()

    fun getLastUploadedPath(c: Context): String =
        prefs(c).getString("last_uploaded_path", "").orEmpty()

    /**
     * Records the upload for [destPath] and returns `true` if this is the FIRST folder
     * uploaded into that OneDrive destination path.
     */
    fun recordFolderUploadAndCheckFirst(c: Context, folderName: String, destPath: String): Boolean {
        val cleanDest = normalizeRemotePath(destPath)
        val pathKey = if (cleanDest.isEmpty()) "__root__" else cleanDest.lowercase()
        val seenPaths = prefs(c).getStringSet("uploaded_dest_paths", emptySet())?.toMutableSet() ?: mutableSetOf()
        val isFirst = pathKey !in seenPaths
        seenPaths.add(pathKey)
        val prevFolder = prefs(c).getString("current_uploaded_folder", "").orEmpty()
        prefs(c).edit()
            .putStringSet("uploaded_dest_paths", seenPaths)
            .putString("previous_uploaded_folder", prevFolder)
            .putString("current_uploaded_folder", folderName)
            .putString("last_uploaded_folder", folderName)
            .putString("last_uploaded_path", cleanDest)
            .apply()
        return isFirst
    }

    fun getPreviousUploadedFolder(c: Context): String =
        prefs(c).getString("previous_uploaded_folder", "").orEmpty()
}

    private fun sha256(input: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun isProjectLocked(c: Context): Boolean =
        prefs(c).getBoolean("project_locked", false)

    fun getSupervisorPinHash(c: Context): String =
        prefs(c).getString("supervisor_pin_hash", "").orEmpty()

    fun setSupervisorPin(c: Context, pin: String) {
        val clean = pin.trim()
        val hash = if (clean.isEmpty()) "" else sha256(clean)
        prefs(c).edit().putString("supervisor_pin_hash", hash).apply()
    }

    fun verifySupervisorPin(c: Context, pin: String): Boolean {
        val stored = getSupervisorPinHash(c)
        if (stored.isEmpty()) return true
        return sha256(pin.trim()) == stored
    }

    fun lockProjectPath(c: Context, rootPath: String, pin: String = "") {
        val cleanRoot = normalizeRemotePath(rootPath)
        val editor = prefs(c).edit()
            .putString("dest", cleanRoot)
            .putString("project_root_path", cleanRoot)
            .putBoolean("project_locked", true)
        if (pin.trim().isNotEmpty()) {
            editor.putString("supervisor_pin_hash", sha256(pin.trim()))
        }
        editor.apply()
    }

    fun unlockProjectPath(c: Context) {
        prefs(c).edit().putBoolean("project_locked", false).apply()
    }

    fun getSubfolder(c: Context): String =
        normalizeRemotePath(prefs(c).getString("active_subfolder", "").orEmpty())

    fun setSubfolder(c: Context, subfolder: String) {
        val cleanSub = normalizeRemotePath(subfolder)
        prefs(c).edit().putString("active_subfolder", cleanSub).apply()
    }

    fun getEffectiveDestPath(c: Context): String {
        val base = getDestPath(c)
        val sub = getSubfolder(c)
        if (!isProjectLocked(c) || sub.isEmpty()) return base
        if (base.isEmpty()) return sub
        if (sub.equals(base, ignoreCase = true) || sub.startsWith("$base/", ignoreCase = true)) return sub
        return joinPath(base, sub)
    }

    fun isWithinLockedRoot(c: Context, candidatePath: String): Boolean {
        if (!isProjectLocked(c)) return true
        val root = getDestPath(c).trim('/')
        if (root.isEmpty()) return true
        val cand = normalizeRemotePath(candidatePath).trim('/')
        return cand.equals(root, ignoreCase = true) || cand.startsWith("$root/", ignoreCase = true)
    }

    fun hasSupervisorPin(c: Context): Boolean =
        getSupervisorPinHash(c).isNotEmpty()

    fun isMainPathLockedForUser(c: Context): Boolean =
        isProjectLocked(c) && getDestPath(c).isNotEmpty()
