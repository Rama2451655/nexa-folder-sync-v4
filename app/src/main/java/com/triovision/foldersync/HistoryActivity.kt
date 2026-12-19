package com.triovision.foldersync

import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.triovision.foldersync.databinding.ActivityHistoryBinding
import com.triovision.foldersync.databinding.ItemHistoryBinding
import java.util.Date

/** Shows the saved log of every sync run (newest first). */
class HistoryActivity : AppCompatActivity() {

    private lateinit var b: ActivityHistoryBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.toolbar.setNavigationOnClickListener { finish() }
        b.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_clear) {
                confirmClear()
                true
            } else {
                false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun confirmClear() {
        if (SyncHistory.all(this).isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear history?")
            .setMessage("All saved sync logs will be deleted.")
            .setPositiveButton("Clear") { _, _ ->
                SyncHistory.clear(this)
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun render() {
        b.list.removeAllViews()
        val items = SyncHistory.all(this)
        b.tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        for (e in items) b.list.addView(card(e))
    }

    private fun card(e: HistoryEntry): View {
        val row = ItemHistoryBinding.inflate(layoutInflater, b.list, false)

        val (label, colorRes, iconRes) = when (e.status) {
            "SUCCESS" -> Triple("Success", R.color.success, R.drawable.ic_check_circle)
            "PROBLEMS" -> Triple("Completed with problems", R.color.warning, R.drawable.ic_warning)
            "CANCELLED" -> Triple("Cancelled", R.color.text_secondary, R.drawable.ic_stop_circle)
            else -> Triple("Failed", R.color.danger, R.drawable.ic_error)
        }
        val tint = ContextCompat.getColor(this, colorRes)
        row.ivStatus.setImageResource(iconRes)
        row.ivStatus.setColorFilter(tint)
        row.tvStatus.text = label
        row.tvStatus.setTextColor(tint)

        val whenText = DateFormat.format("d MMM yyyy, h:mm a", Date(e.time)).toString()
        row.tvWhen.text = "${e.source} · $whenText"

        // Older entries may still hold a raw HTML error page; show it as one readable line.
        row.tvMessage.text = cleanErrorText(e.message)

        row.tvMeta.text = buildString {
            append("${e.files} file(s)")
            if (e.failed > 0) append(" · ${e.failed} failed")
            if (e.bytes > 0) append(" · ${Formatter.formatFileSize(this@HistoryActivity, e.bytes)}")
            if (e.durationSec > 0) append(" · ${formatTime(e.durationSec.toDouble())}")
        }

        if (e.destination.isEmpty()) {
            row.tvDest.visibility = View.GONE
        } else {
            row.tvDest.text = e.destination
        }

        if (e.details.isEmpty()) {
            row.tvToggle.visibility = View.GONE
        } else {
            row.tvDetails.text = e.details.joinToString("\n") { cleanErrorText(it) }
            row.tvToggle.text = "Show details (${e.details.size})"
            row.tvToggle.setOnClickListener {
                val show = row.tvDetails.visibility != View.VISIBLE
                row.tvDetails.visibility = if (show) View.VISIBLE else View.GONE
                row.tvToggle.text = if (show) "Hide details" else "Show details (${e.details.size})"
            }
        }
        return row.root
    }
}
