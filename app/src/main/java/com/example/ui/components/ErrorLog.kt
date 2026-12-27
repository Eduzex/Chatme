package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-device error/crash log (last [MAX_ENTRIES] entries) so a crash on
 * the user's phone can be shared from Settings instead of being lost.
 *
 * Storage: one SharedPreferences string, entries separated by
 * [ENTRY_SEPARATOR], newest first. Writes use commit() so a crash entry
 * survives the process dying right after.
 *
 * Wiring: call [install] once at app start (MainActivity/Application)
 * to capture uncaught exceptions. Settings also calls it when opened,
 * which covers the rest of that process if startup wiring is missing.
 * Entries may contain stack traces only — never log message text,
 * tokens or PINs through here.
 */
object ErrorLog {
    const val MAX_ENTRIES = 50
    private const val PREFS = "chatme_error_log"
    private const val KEY_ENTRIES = "entries"
    internal const val ENTRY_SEPARATOR = "\n---\n"
    private const val MAX_ENTRY_CHARS = 4_000

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var installed = false

    /** Install the crash handler (idempotent) and remember the context. */
    fun install(context: Context) {
        appContext = context.applicationContext
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Record first (commit, synchronous), then hand over to the
            // previous handler so the system crash behaviour is unchanged.
            runCatching {
                log("CRASH", "Uncaught on thread ${thread.name}", throwable)
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                // No previous handler: mimic the default kill so the
                // process does not linger in a broken state.
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    /** Append one entry. No-op until [install] has supplied a context. */
    fun log(tag: String, message: String, throwable: Throwable? = null) {
        val ctx = appContext ?: return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(Date())
        val stack = throwable?.let {
            val sw = StringWriter()
            it.printStackTrace(PrintWriter(sw))
            "\n" + sw.toString()
        }.orEmpty()
        val entry = ("$stamp [$tag] $message$stack")
            .take(MAX_ENTRY_CHARS)
            // Keep the separator unambiguous inside stored entries.
            .replace(ENTRY_SEPARATOR, "\n- - -\n")
        synchronized(this) {
            val updated = capEntries(listOf(entry) + entriesLocked(ctx))
            prefs(ctx).edit()
                .putString(KEY_ENTRIES, updated.joinToString(ENTRY_SEPARATOR))
                .commit()
        }
    }

    /** Newest-first entries. Empty until [install] supplies a context. */
    fun entries(): List<String> {
        val ctx = appContext ?: return emptyList()
        return synchronized(this) { entriesLocked(ctx) }
    }

    fun clear() {
        val ctx = appContext ?: return
        synchronized(this) {
            prefs(ctx).edit().remove(KEY_ENTRIES).commit()
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun entriesLocked(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ENTRIES, null)
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(ENTRY_SEPARATOR).filter { it.isNotBlank() }
    }

    /** Pure cap helper (unit-tested): keep the newest [MAX_ENTRIES]. */
    internal fun capEntries(entries: List<String>): List<String> =
        entries.filter { it.isNotBlank() }.take(MAX_ENTRIES)
}

/**
 * Settings section: shows the stored error count and the latest entry,
 * with Share / Copy / Clear. Self-contained; installing here means the
 * log also captures crashes for the rest of this process.
 */
@Composable
fun ErrorLogSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var entries by remember { mutableStateOf<List<String>>(emptyList()) }
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        ErrorLog.install(context)
        entries = ErrorLog.entries()
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                "Error log",
                style = MaterialTheme.typography.titleMedium
                    .copy(fontWeight = FontWeight.SemiBold)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                if (entries.isEmpty()) {
                    "Koi error record nahi hai. App crash ho to yahan " +
                        "record ho jayega — share karke bhej sakte ho."
                } else {
                    "${entries.size} error record hai (latest pehle). " +
                        "Share karke developer ko bhej sakte ho."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (entries.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    entries.first().take(if (expanded) 2_000 else 300),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Kam dikhao" else "Poora dikhao")
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            val text = entries.joinToString("\n\n---\n\n")
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    Intent.EXTRA_SUBJECT,
                                    "ChatMe error log"
                                )
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(
                                        send, "Error log share karo"
                                    )
                                )
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    "Share nahi khula — Copy use karo",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    ) { Text("Share") }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(
                                Context.CLIPBOARD_SERVICE
                            ) as? ClipboardManager
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText(
                                    "ChatMe error log",
                                    entries.joinToString("\n\n---\n\n")
                                )
                            )
                            Toast.makeText(
                                context, "Error log copy ho gaya",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    ) { Text("Copy") }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            ErrorLog.clear()
                            entries = emptyList()
                            expanded = false
                            Toast.makeText(
                                context, "Error log clear ho gaya",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    ) { Text("Clear") }
                }
            }
        }
    }
}
