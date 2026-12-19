package com.triovision.foldersync

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import android.view.HapticFeedbackConstants
import android.view.View
import android.text.InputType
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.triovision.foldersync.databinding.ActivityMainBinding
import com.triovision.foldersync.databinding.RowDuplicateGroupBinding
import com.triovision.foldersync.databinding.RowDuplicateItemBinding
import com.triovision.foldersync.databinding.RowFolderBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var store: TokenStore
    private lateinit var auth: AuthManager
    private lateinit var graph: GraphClient

    private var selections: List<Sel> = emptyList()
    private var busy = false
    private var dupBusy = false
    private var handledAlertSeq = UploadHub.alertSeq.get()
    private var lastScannedImages: List<RemoteImageItem> = emptyList()

    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    private fun color(id: Int): Int = ContextCompat.getColor(this, id)

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { launchService() }

    private val pickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { reloadSelections() }

    private val sourcePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            b.etSourcePath.setText(SourceSyncConfig.getSourcePath(this))
            updatePathPills()
            if (SourceSyncConfig.isAutoSyncEnabled(this)) {
                AutoSyncWorker.schedule(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        val core = Core.get(this)
        store = core.store
        auth = core.auth
        graph = core.graph

        val savedDest = prefs.getString("dest", "").orEmpty()
        b.etSourcePath.setText(SourceSyncConfig.getSourcePath(this))
        b.etPath.setText(savedDest)
        b.etDupPath.setText(savedDest)
        b.swAutoSync.isChecked = SourceSyncConfig.isAutoSyncEnabled(this)


        b.tabSyncBtn.setOnClickListener { switchTab(showDuplicates = false) }
        b.tabDuplicatesBtn.setOnClickListener {
            if (b.etDupPath.text.isNullOrBlank()) {
                b.etDupPath.setText(b.etPath.text?.toString().orEmpty())
            }
            switchTab(showDuplicates = true)
        }

        b.btnDupPaste.setOnClickListener { pasteDupPath() }
        b.btnScanDuplicates.setOnClickListener { scanForDuplicates() }

        b.btnEditPaths.setOnClickListener {
            if (SourceSyncConfig.isMainPathLockedForUser(this)) { promptSupervisorForMainPathChange { SourceSyncConfig.unlockProjectPath(this); applyMainPathLockState() } }
            val opening = b.llPathEditor.visibility != View.VISIBLE
            b.llPathEditor.visibility = if (opening) View.VISIBLE else View.GONE
            b.btnEditPaths.text = if (opening) "Done" else "Edit"
        }

        b.etSourcePath.doAfterTextChanged { text ->
            SourceSyncConfig.setSourcePath(this, text?.toString().orEmpty())
            updatePathPills()
        }

        b.etPath.doAfterTextChanged {
            SourceSyncConfig.setDestPath(this, it?.toString().orEmpty())
            updatePathPills()
            renderFolders()
        }
        updatePathPills()

        fun updateAutoSyncUI(enabled: Boolean) {
            b.tvAutoSyncTitle.text = if (enabled) "Active" else "Paused"
            b.tvAutoSyncInfo.text = if (enabled)
                "New folders and updated photos sync in the background."
            else
                "Turn on to sync new folders and updated photos in the background."
            b.tvLanesPill.text = if (enabled) "Watching for changes" else "Not watching"
            b.tvLanesPill.setTextColor(color(if (enabled) R.color.success else R.color.text_secondary))
        }
        updateAutoSyncUI(b.swAutoSync.isChecked)

        b.swAutoSync.setOnCheckedChangeListener { _, enabled ->
            SourceSyncConfig.setSourcePath(this, b.etSourcePath.text?.toString().orEmpty())
            SourceSyncConfig.setDestPath(this, b.etPath.text?.toString().orEmpty())
            SourceSyncConfig.setAutoSyncEnabled(this, enabled)
            updateAutoSyncUI(enabled)
            if (enabled) {
                ensureStorageAccessForAutoSync()
                AutoSyncWorker.schedule(this)
                showActivity()
                status("Auto-Sync ON: watching ${SourceSyncConfig.getSourcePath(this)} for new folders & updated photos.")
            } else {
                AutoSyncWorker.cancel(this)
                showActivity()
                status("Auto-Sync OFF: background sync stopped.")
            }
        }

        store.broadScopes = false
        store.broadScopes = false
        }
        b.btnSignIn.setOnClickListener { auth.signIn(this) }
        b.btnSignOut.setOnClickListener {
            auth.signOut()
            AutoSyncWorker.cancel(this)
            b.swAutoSync.isChecked = false
            updateControls()
            status("Signed out.")
        }
        b.btnBrowseSource.setOnClickListener {
            val intent = Intent(this, PickerActivity::class.java).putExtra("pick_source_mode", true)
            sourcePickerLauncher.launch(intent)
            overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
        }
        b.btnPaste.setOnClickListener { if (SourceSyncConfig.isMainPathLockedForUser(this)) { promptSupervisorForMainPathChange { applyMainPathLockState() }; return@setOnClickListener }
            pastePath() }
        b.btnCheck.setOnClickListener { checkPath() }
        b.btnSelectFolders.setOnClickListener {
            pickerLauncher.launch(Intent(this, PickerActivity::class.java))
            overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
        }
        b.btnUpload.setOnClickListener { startUpload() }
        b.cardHistory.setOnClickListener { openHistory() }
        b.btnCancel.setOnClickListener {
            startService(Intent(this, UploadService::class.java).setAction(UploadService.ACTION_CANCEL))
        }

        if (SourceSyncConfig.isAutoSyncEnabled(this) && auth.isSignedIn()) {
            AutoSyncWorker.schedule(this)
        }

        reloadSelections()
        handleIntent(intent)
        updateControls()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    render()
                    delay(400)
                }
            }
        }
    }

    private fun switchTab(showDuplicates: Boolean) {
        b.root.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        b.layoutSyncTab.visibility = if (showDuplicates) View.GONE else View.VISIBLE
        b.layoutDuplicatesTab.visibility = if (showDuplicates) View.VISIBLE else View.GONE

        b.tabSyncBtn.setBackgroundResource(if (!showDuplicates) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
        b.tabDuplicatesBtn.setBackgroundResource(if (showDuplicates) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)

        val selected = color(R.color.on_brand_container)
        val idle = color(R.color.text_secondary)
        b.tvTabSync.setTextColor(if (!showDuplicates) selected else idle)
        b.ivTabSync.setColorFilter(if (!showDuplicates) selected else idle)

        b.tvTabDup.setTextColor(if (showDuplicates) selected else idle)
        b.ivTabDup.setColorFilter(if (showDuplicates) selected else idle)

        val targetView = if (showDuplicates) b.layoutDuplicatesTab else b.layoutSyncTab
        targetView.alpha = 0f
        targetView.animate().alpha(1f).setDuration(180).start()
    }

    override fun onResume() {
        super.onResume()
        UploadHub.isAppOpen = true
        handledAlertSeq = UploadHub.alertSeq.get()
        reloadSelections()
        refreshHistorySummary()
    }

    override fun onPause() {
        UploadHub.isAppOpen = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun ensureStorageAccessForAutoSync() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            toast("Grant 'All files access' so Auto-Sync can detect new folders & photos")
            val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            try {
                startActivity(i)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }

    // ---------------- Duplicate Image Finder ----------------

    private fun pasteDupPath() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) toast("Clipboard is empty") else b.etDupPath.setText(normalizeRemotePath(text))
    }

    private fun scanForDuplicates() {
        if (!auth.isSignedIn()) {
            toast("Sign in to OneDrive first")
            return
        }
        if (dupBusy) return
        val remotePath = normalizeRemotePath(b.etDupPath.text?.toString().orEmpty())
        b.etDupPath.setText(remotePath)

        dupBusy = true
        b.btnScanDuplicates.isEnabled = false
        b.progressDup.visibility = View.VISIBLE
        b.llDuplicateGroups.removeAllViews()
        b.tvDupStatus.text = "Scanning OneDrive/${if (remotePath.isEmpty()) "(root)" else remotePath} and all subfolders…"

        lifecycleScope.launch {
            try {
                val images = graph.scanImagesRecursive(remotePath) { folders, imgs ->
                    runOnUiThread {
                        b.tvDupStatus.text = "Scanned $folders folder(s) • $imgs image(s) found…"
                    }
                }
                lastScannedImages = images
                val groups = withContext(Dispatchers.Default) {
                    DuplicateFinder.findDuplicates(images)
                }
                renderDuplicateGroups(images.size, groups)
            } catch (e: Exception) {
                b.tvDupStatus.text = "Scan failed: ${e.message}"
            } finally {
                dupBusy = false
                b.btnScanDuplicates.isEnabled = true
                b.progressDup.visibility = View.GONE
            }
        }
    }

    private fun renderDuplicateGroups(totalImages: Int, groups: List<DuplicateGroup>) {
        b.llDuplicateGroups.removeAllViews()
        if (groups.isEmpty()) {
            b.tvDupStatus.text = "Scanned $totalImages image(s) across all subfolders. No duplicates or copy names found."
            return
        }
        val totalDupFiles = groups.sumOf { it.items.size }
        b.tvDupStatus.text = "Found ${groups.size} duplicate group(s) ($totalDupFiles files) out of $totalImages image(s)."

        groups.forEachIndexed { idx, group ->
            val gView = RowDuplicateGroupBinding.inflate(layoutInflater, b.llDuplicateGroups, false)
            gView.tvGroupTitle.text = group.title
            gView.tvGroupBadge.text = "${group.items.size} copies"
            val sampleSize = Formatter.formatFileSize(this, group.items.first().size)
            gView.tvGroupMeta.text = "${group.reason}  •  $sampleSize each"

            for (item in group.items) {
                val itemRow = RowDuplicateItemBinding.inflate(layoutInflater, gView.llGroupItems, false)
                val sizeLabel = Formatter.formatFileSize(this, item.size)
                itemRow.tvDupFileName.text = item.name
                itemRow.tvDupFolderPath.text = "Folder: ${item.folderPath}"
                itemRow.tvDupFullPath.text = "${item.fullPath}  •  $sizeLabel"

                // Load actual OneDrive image preview thumbnail asynchronously
                lifecycleScope.launch {
                    val bmp = graph.fetchThumbnailBitmap(item.id)
                    if (bmp != null) {
                        itemRow.ivDupThumb.setPadding(0, 0, 0, 0)
                        itemRow.ivDupThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                        itemRow.ivDupThumb.setImageBitmap(bmp)
                    }
                }

                // Tapping the duplicate item shows full image preview + image name + full OneDrive path
                itemRow.root.setOnClickListener {
                    showDuplicatePreviewDialog(item, sizeLabel)
                }

                itemRow.btnDeleteDup.setOnClickListener {
                    confirmAndDeleteDuplicate(item)
                }
                gView.llGroupItems.addView(itemRow.root)
            }

            gView.root.alpha = 0f
            gView.root.translationY = 16f
            gView.root.animate().alpha(1f).translationY(0f).setStartDelay((idx * 35).toLong()).setDuration(200).start()
            b.llDuplicateGroups.addView(gView.root)
        }
    }

    private fun showDuplicatePreviewDialog(item: RemoteImageItem, sizeLabel: String) {
        val preview = ImageView(this).apply {
            adjustViewBounds = true
            maxHeight = (260 * resources.displayMetrics.density).toInt()
            setPadding(24, 24, 24, 8)
            setImageResource(R.drawable.ic_image_placeholder)
        }
        lifecycleScope.launch {
            val bmp = graph.fetchThumbnailBitmap(item.id)
            if (bmp != null) preview.setImageBitmap(bmp)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(item.name)
            .setMessage("Folder: ${item.folderPath}\nFull Path: ${item.fullPath}\nSize: $sizeLabel")
            .setView(preview)
            .setNegativeButton("Close", null)
            .setPositiveButton("Delete Copy") { _, _ -> confirmAndDeleteDuplicate(item) }
            .show()
    }

    private fun confirmAndDeleteDuplicate(item: RemoteImageItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Duplicate Image?")
            .setMessage("Delete “${item.name}” from ${item.folderPath} on OneDrive?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    try {
                        b.progressDup.visibility = View.VISIBLE
                        graph.deleteItem(item.id)
                        lastScannedImages = lastScannedImages.filterNot { it.id == item.id }
                        val updated = withContext(Dispatchers.Default) {
                            DuplicateFinder.findDuplicates(lastScannedImages)
                        }
                        renderDuplicateGroups(lastScannedImages.size, updated)
                        toast("Deleted ${item.name}")
                    } catch (e: Exception) {
                        toast("Delete failed: ${e.message}")
                    } finally {
                        b.progressDup.visibility = View.GONE
                    }
                }
            }
            .show()
    }

    // ---------------- animations ----------------

    private fun setUploadPulse(active: Boolean) {
        b.tvLanesPill.text = when {
            active -> "Syncing now..."
            b.swAutoSync.isChecked -> "Watching for changes"
            else -> "Not watching"
        }
    }

    // ---------------- sign-in ----------------

    private fun openHistory() = startActivity(Intent(this, HistoryActivity::class.java))

    private fun refreshHistorySummary() {
        val last = SyncHistory.all(this).firstOrNull()
        b.tvHistorySummary.text = if (last == null) "No syncs yet" else {
            val label = when (last.status) { "SUCCESS" -> "Success"; "PROBLEMS" -> "Problems"; "CANCELLED" -> "Cancelled"; else -> "Failed" }
            val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
                last.time, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS
            )
            "Last sync: $label · $ago"
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("open_history", false) == true) {
            intent.removeExtra("open_history")
            openHistory()
            return
        }
        val data = intent?.data ?: return
        if (data.scheme != "folderbridge" || data.host != "auth") return
        intent.data = null
        if (!auth.hasPendingSignIn()) return
        lifecycleScope.launch {
            showActivity()
            status("Finishing sign-in…")
            try {
                auth.handleRedirect(data)
                store.userName = try { graph.me() } catch (_: Exception) { null }
                status("Connected to OneDrive.")
                if (SourceSyncConfig.isAutoSyncEnabled(this@MainActivity)) {
                    AutoSyncWorker.schedule(this@MainActivity)
                }
            } catch (e: Exception) {
                status("Sign-in failed: ${cleanErrorText(e.message.orEmpty())}")
                if (isAdminApprovalError((e as? AuthException)?.code, e.message)) showAdminApprovalDialog()
            }
            updateControls()
        }
    }

    /** Microsoft said an administrator must approve the app: explain, and give the user something to act on. */
    private fun showAdminApprovalDialog() {
        val broad = store.broadScopes
        val message = if (broad) {
            "OneDrive mode asks for permissions that only an administrator can approve.\n\n" +
                "Switch to Standard mode (it only asks for ${auth.userScopes.replace(" offline_access", "")} and needs no admin in most organisations), " +
                "or send the approval link to your IT admin."
        } else {
            "Your organisation requires an administrator to approve this app before anyone can sign in, even in Standard mode.\n\n" +
                "Standard mode only asks for: ${auth.userScopes.replace(" offline_access", "")}.\n\n" +
                "Copy the approval link and send it to your IT admin. After they approve, sign in again."
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("Admin approval needed")
            .setMessage(message)
            .setNeutralButton("Copy admin link") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Admin approval link", auth.adminApprovalLink()))
                toast("Admin approval link copied")
            }
        if (broad) {
                .setNegativeButton("Close", null)
        } else {
            builder.setPositiveButton("OK", null)
        }
        builder.show()
    }

    // ---------------- destination & source paths ----------------

    private fun pastePath() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) toast("Clipboard is empty") else b.etPath.setText(normalizeRemotePath(text))
    }

    private fun checkPath() {
        val path = normalizeRemotePath(b.etPath.text.toString())
        b.etPath.setText(path)
        lifecycleScope.launch {
            showActivity()
            status("Checking OneDrive path…")
            try {
                status(
                    when (graph.checkFolder(path)) {
                        FolderState.EXISTS -> "Folder exists in OneDrive."
                        FolderState.MISSING -> "Folder will be created automatically on sync."
                        FolderState.IS_FILE -> "That path is a file, not a folder."
                    }
                )
            } catch (e: Exception) {
                status("Could not check path: ${e.message}")
            }
        }
    }

    private fun updatePathPills() {
        val srcDir = SourceSyncConfig.resolveSourceDir(b.etSourcePath.text?.toString().orEmpty())
        val p = normalizeRemotePath(b.etPath.text?.toString().orEmpty())
        b.tvSourcePill.text = "/${srcDir.name}"
        b.tvTargetPill.text = when {
            isSharingUrl(p) -> if (p.contains(".sharepoint.com", ignoreCase = true)) "OneDrive folder" else "Shared folder"
            p.isEmpty() -> "OneDrive"
            else -> "OneDrive/$p"
        }
    }

    // ---------------- monitored folders ----------------

    private fun reloadSelections() {
        selections = SelectionStore.load(this)
        renderFolders()
        if (!busy) releaseUnusedGrants()
    }

    private fun formatFolderSubLabel(dest: String, uploadName: String, fileCount: Int?): String {
        val cleanUpload = sanitizeName(uploadName)
        val cloudDest = when {
            isSharingUrl(dest) -> "OneDrive/Shared/$cleanUpload"
            dest.isEmpty() -> "Cloud/$cleanUpload"
            else -> "Cloud/${joinPath(dest, cleanUpload)}"
        }
        return if (fileCount != null) "$fileCount files  •  → $cloudDest" else "→ $cloudDest"
    }

    private fun renderFolders() {
        val dest = normalizeRemotePath(b.etPath.text?.toString().orEmpty())
        b.llFolders.removeAllViews()
        val shown = SelectionStore.prune(selections)
        b.tvMonitoredHeader.text = "Selected Folders (${shown.size})"
        b.tvFolderSummary.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        if (shown.isEmpty()) {
            b.tvFolderSummary.text = "No folders queued. Tap Add to select folders to upload."
        }
        shown.forEachIndexed { idx, s ->
            val row = RowFolderBinding.inflate(layoutInflater, b.llFolders, false)
            val mobileDisplayPath = if (s.tree == "file") {
                "Mobile: ${s.docId.removePrefix("/storage/emulated/0")}"
            } else {
                "Mobile: ${s.name}"
            }
            row.tvFolderName.text = mobileDisplayPath

            var cachedFileCount: Int? = null
            
            row.btnRenameFolder.setOnClickListener {
                val input = EditText(this).apply { setText(s.effectiveUploadName) }
                MaterialAlertDialogBuilder(this)
                    .setTitle("Edit upload folder name")
                    .setView(input)
                    .setPositiveButton("Save") { _, _ ->
                        val nextName = sanitizeName(input.text?.toString().orEmpty())
                        if (nextName.isNotEmpty()) {
                            s.customName = nextName
                            SelectionStore.save(this, selections)
                            renderFolders()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            row.tvFolderSub.text = formatFolderSubLabel(dest, s.effectiveUploadName, null)

            // Pre-fill input box with the exact mobile folder name (or previously edited custom name)
            row.etFolderUploadName.setText(s.customName)
            row.etFolderUploadName.isEnabled = !busy
            row.btnResetName.visibility = if (s.customName != s.name && !busy) View.VISIBLE else View.GONE

            row.etFolderUploadName.doAfterTextChanged { editable ->
                val typed = editable?.toString().orEmpty()
                val effective = typed.trim().ifEmpty { s.name }
                selections = selections.map { item ->
                    if (item.key == s.key) item.copy(customName = typed.ifEmpty { s.name }) else item
                }
                SelectionStore.save(this, selections)
                row.tvFolderSub.text = formatFolderSubLabel(
                    normalizeRemotePath(b.etPath.text?.toString().orEmpty()),
                    effective,
                    cachedFileCount
                )
                row.btnResetName.visibility = if (effective != s.name && !busy) View.VISIBLE else View.GONE
            }

            row.btnResetName.setOnClickListener {
                if (busy) return@setOnClickListener
                row.etFolderUploadName.setText(s.name)
                row.etFolderUploadName.setSelection(s.name.length)
            }

            if (s.tree == "file") {
                lifecycleScope.launch {
                    val count = withContext(Dispatchers.IO) {
                        File(s.docId).listFiles()?.count { it.isFile && !it.name.startsWith(".") } ?: 0
                    }
                    cachedFileCount = count
                    val currentItem = selections.find { it.key == s.key } ?: s
                    row.tvFolderSub.text = formatFolderSubLabel(
                        normalizeRemotePath(b.etPath.text?.toString().orEmpty()),
                        currentItem.effectiveUploadName,
                        count
                    )
                }
            }
            row.btnRemove.setOnClickListener {
                if (busy) return@setOnClickListener
                row.root.animate().alpha(0f).translationX(50f).setDuration(150).withEndAction {
                    selections = selections.filter { it.key != s.key }
                    SelectionStore.save(this, selections)
                    renderFolders()
                }.start()
            }
            row.root.alpha = 0f
            row.root.translationX = -16f
            row.root.animate().alpha(1f).translationX(0f).setStartDelay((idx * 30).toLong()).setDuration(180).start()
            b.llFolders.addView(row.root)
        }
        updateControls()
    }

    private fun releaseUnusedGrants() {
        val used = selections.map { it.tree }.toMutableSet()
        SelectionStore.lastRoot(this)?.let { used.add(it.toString()) }
        for (p in contentResolver.persistedUriPermissions) {
            if (p.uri.toString() !in used) {
                try {
                    contentResolver.releasePersistableUriPermission(p.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
            }
        }
    }

    // ---------------- sync / upload ----------------

    private fun startUpload() {
        if (!auth.isSignedIn()) { toast("Sign in to OneDrive first"); return }
        if (UploadHub.running) return

        val srcRaw = b.etSourcePath.text?.toString().orEmpty()
        SourceSyncConfig.setSourcePath(this, srcRaw)
        val rawInput = normalizeRemotePath(b.etPath.text.toString())
        val dest = if (SourceSyncConfig.isProjectLocked(this)) {
            val root = SourceSyncConfig.getDestPath(this)
            if (rawInput.isEmpty()) root else if (SourceSyncConfig.isWithinLockedRoot(this, rawInput)) rawInput else root
        } else rawInput
        b.etPath.setText(dest)
        SourceSyncConfig.setDestPath(this, dest)

        val activeSels = SelectionStore.prune(selections)
        if (activeSels.isEmpty()) {
            val srcDir = SourceSyncConfig.resolveSourceDir(srcRaw)
            if (!srcDir.exists() || !srcDir.isDirectory) {
                toast("Enter a valid Source Path or tap Add")
                return
            }
            val srcSel = listOf(Sel("file", srcDir.absolutePath, srcDir.name, srcDir.absolutePath, srcDir.name))
            SelectionStore.save(this, srcSel)
            selections = srcSel
            renderFolders()
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchService()
        }
    }

    private fun launchService() {
        UploadHub.prepare()
        try {
            ContextCompat.startForegroundService(this, Intent(this, UploadService::class.java))
        } catch (e: Exception) {
            UploadHub.running = false
            UploadHub.message = "Could not start the sync service: ${e.message}"
        }
        render()
    }

    private fun render() {
        val hub = UploadHub
        val running = hub.running
        if (running != busy) {
            setBusy(running)
            setUploadPulse(running)
            if (!running) refreshHistorySummary()
        }
        if (!running && hub.finishedClean) {
            hub.finishedClean = false
            reloadSelections()
        }
        val latestSeq = hub.alertSeq.get()
        if (latestSeq != handledAlertSeq) {
            handledAlertSeq = latestSeq
            if (hub.isAppOpen && !isFinishing && !isDestroyed) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(hub.alertTitle.ifEmpty { "Upload Complete" })
                    .setMessage(hub.alertBody)
                    .setPositiveButton("OK", null)
                    .setNeutralButton("View history") { _, _ -> openHistory() }
                    .show()
                refreshHistorySummary()
            }
        }
        val up = hub.uploader
        if (up == null) {
            if (running) {
                showActivity()
                status("Starting sync…")
                setIndeterminate(true)
            } else if (hub.message.isNotEmpty()) {
                showActivity()
                status(hub.message)
            }
            return
        }
        showActivity()
        val plan = hub.plan
        if (plan == null) {
            status(if (up.scanned.get() > 0) "${up.stage} ${up.scanned.get()} files found" else up.stage)
            setIndeterminate(true)
            return
        }
        setIndeterminate(false)
        val total = plan.totalBytes
        val done = up.doneBytes.get()
        val processed = up.doneFiles.get() + up.failed.get()
        val permille = if (total > 0) (done * 1000 / total).toInt() else (processed * 1000 / maxOf(1, plan.files.size))
        if (running) b.progress.setProgressCompat(permille.coerceIn(0, 1000), true)
        val speed = hub.speed
        val sp = Formatter.formatFileSize(this, speed.toLong()) + "/s"
        val remaining = total - done
        val eta = if (running && speed > 1.0 && remaining > 0) "  ·  ETA ${formatTime(remaining / speed)}" else ""
        b.tvStats.visibility = View.VISIBLE
        b.tvStats.text = "$processed / ${plan.files.size} files  ·  ${Formatter.formatFileSize(this, done)} / ${Formatter.formatFileSize(this, total)}  ·  $sp$eta"
        status(if (running) "${up.stage} (runs in background)" else hub.message)
    }

    private fun setIndeterminate(on: Boolean) {
        if (b.progress.isIndeterminate != on) b.progress.isIndeterminate = on
    }

    private fun setBusy(value: Boolean) {
        busy = value
        b.progress.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            b.tvStats.visibility = View.GONE
            b.progress.setProgressCompat(0, false)
        }
        updateControls()
    }

    private fun updateControls() {
        val serviceActive = auth.isServiceModeActive()
        val userSignedIn = store.refreshToken != null
        val signedIn = auth.isSignedIn()
        val count = SelectionStore.prune(selections).size
        val hasSource = b.etSourcePath.text?.toString()?.trim()?.isNotEmpty() == true
        b.tvAccount.text = when {
            serviceActive -> "Service mode ready"
            userSignedIn -> "Connected to OneDrive"
            else -> "Not signed in"
        }
        b.tvAccount.setTextColor(color(if (signedIn) R.color.success else R.color.text_secondary))
        b.btnSignIn.visibility = if (signedIn) View.GONE else View.VISIBLE
        b.btnSignOut.visibility = if (signedIn) View.VISIBLE else View.GONE
        b.btnSignOut.isEnabled = !busy
        b.btnUpload.text = "Sync Now"
        b.btnUpload.isEnabled = signedIn && !busy && (count > 0 || hasSource)
        b.btnUpload.alpha = 1f
        b.btnUpload.visibility = if (busy) View.GONE else View.VISIBLE
        b.btnCancel.visibility = if (busy) View.VISIBLE else View.GONE
        b.btnSelectFolders.isEnabled = !busy
        b.btnEditPaths.isEnabled = !busy
        b.btnBrowseSource.isEnabled = !busy
        b.btnCheck.isEnabled = signedIn && !busy
        b.etSourcePath.isEnabled = !busy
        b.etPath.isEnabled = !busy
        b.swAutoSync.isEnabled = signedIn && !busy
        b.btnScanDuplicates.isEnabled = signedIn && !dupBusy
    }

    private fun showActivity() {
        if (b.cardActivity.visibility != View.VISIBLE) {
            b.cardActivity.alpha = 0f
            b.cardActivity.translationY = 16f
            b.cardActivity.visibility = View.VISIBLE
            b.cardActivity.animate().alpha(1f).translationY(0f).setDuration(220).start()
        }
    }

    private fun status(s: String) {
        b.tvStatus.text = s
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()


    private fun applyMainPathLockState() {
        val locked = SourceSyncConfig.isMainPathLockedForUser(this)
        b.etPath.isEnabled = !locked
        b.etPath.isFocusable = !locked
        b.etPath.isFocusableInTouchMode = !locked
        b.btnPaste.isEnabled = !locked
        b.btnPaste.alpha = if (locked) 0.45f else 1f
        b.tvTargetPill.text = if (locked) "LOCKED MAIN PATH" else "ONE-DRIVE DEST"
    }

    private fun promptSupervisorForMainPathChange(onApproved: () -> Unit) {
        if (!SourceSyncConfig.isMainPathLockedForUser(this)) {
            onApproved()
            return
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Enter supervisor PIN"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Supervisor permission required")
            .setMessage("Changing the locked main destination path requires supervisor PIN approval.")
            .setView(input)
            .setPositiveButton("Approve") { _, _ ->
                val pin = input.text?.toString().orEmpty()
                if (SourceSyncConfig.hasSupervisorPin(this) && SourceSyncConfig.verifySupervisorPin(this, pin)) {
                    onApproved()
                } else if (!SourceSyncConfig.hasSupervisorPin(this) && pin.isNotBlank()) {
                    SourceSyncConfig.setSupervisorPin(this, pin)
                    onApproved()
                } else {
                    toast("Invalid supervisor PIN")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptSupervisorLockMainPath() {
        val currentDest = normalizeRemotePath(b.etPath.text?.toString().orEmpty())
        if (currentDest.isEmpty()) {
            toast("Enter a main destination path first")
            return
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = if (SourceSyncConfig.hasSupervisorPin(this@MainActivity)) "Enter supervisor PIN" else "Set new supervisor PIN (4+ digits)"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Lock main destination path")
            .setMessage("Main path: $currentDest\nUsers will still be able to create PO subfolders inside it, but changing the main path will require supervisor PIN.")
            .setView(input)
            .setPositiveButton("Lock") { _, _ ->
                val pin = input.text?.toString().orEmpty().trim()
                if (SourceSyncConfig.hasSupervisorPin(this)) {
                    if (!SourceSyncConfig.verifySupervisorPin(this, pin)) {
                        toast("Invalid supervisor PIN")
                        return@setPositiveButton
                    }
                    SourceSyncConfig.lockProjectPath(this, currentDest)
                } else {
                    if (pin.length < 4) {
                        toast("Set a PIN of at least 4 digits")
                        return@setPositiveButton
                    }
                    SourceSyncConfig.lockProjectPath(this, currentDest, pin)
                }
                applyMainPathLockState()
        updateSubfolderLabel()
        b.btnNewSubfolder.setOnClickListener { showCreateSubfolderDialog() }
                toast("Main path locked")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun createSubfolderInsideMain(subName: String) {
        val cleanSub = normalizeRemotePath(subName)
        if (cleanSub.isEmpty()) return
        SourceSyncConfig.setSubfolder(this, cleanSub)
        val root = SourceSyncConfig.getDestPath(this)
        val full = if (root.isEmpty()) cleanSub else joinPath(root, cleanSub)
        b.etPath.setText(full)
        b.etDupPath.setText(full)
        Toast.makeText(this, "Active subfolder: $cleanSub", Toast.LENGTH_SHORT).show()
    
    private fun updateSubfolderLabel() {
        val sub = SourceSyncConfig.getSubfolder(this)
        b.tvActiveSubfolder.text = if (sub.isEmpty()) "PO / Subfolder: (main folder)" else "PO / Subfolder: $sub"
    }

    private fun showCreateSubfolderDialog() {
        val input = EditText(this).apply {
            hint = "e.g. PO-101"
            setText(SourceSyncConfig.getSubfolder(this@MainActivity))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Create folder in main path")
            .setMessage("Creates/selects a PO subfolder inside the locked main folder.")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text?.toString().orEmpty().trim()
                if (name.isNotEmpty()) {
                    createSubfolderInsideMain(name)
                    updateSubfolderLabel()
                }
            }
            .setNeutralButton("Clear") { _, _ ->
                SourceSyncConfig.setSubfolder(this, "")
                val root = SourceSyncConfig.getDestPath(this)
                b.etPath.setText(root)
                b.etDupPath.setText(root)
                updateSubfolderLabel()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
