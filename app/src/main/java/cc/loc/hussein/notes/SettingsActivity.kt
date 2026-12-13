package cc.loc.hussein.notes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

class SettingsActivity : Activity() {

    companion object {
        private const val REQ_BACKUP_SAVE = 4101
        private const val REQ_BACKUP_RESTORE = 4102
        private const val REQ_AUTO_BACKUP_PICK = 4103
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        setupLanguage()

        findViewById<View>(R.id.rowChangePin).setOnClickListener {
            val intent = Intent(this, LockActivity::class.java)
            intent.putExtra(LockActivity.EXTRA_MODE, LockActivity.MODE_CHANGE)
            startActivity(intent)
        }

        val fingerprintRow = findViewById<View>(R.id.rowFingerprint)
        val fingerprintSwitch = findViewById<Switch>(R.id.switchFingerprint)
        if (LockActivity.biometricAvailable(this)) {
            fingerprintSwitch.isChecked = LockStore.fingerprintEnabled(this)
            fingerprintSwitch.setOnCheckedChangeListener { _, checked ->
                LockStore.setFingerprintEnabled(this, checked)
            }
            fingerprintRow.setOnClickListener {
                fingerprintSwitch.isChecked = !fingerprintSwitch.isChecked
            }
        } else {
            fingerprintRow.visibility = View.GONE
        }

        findViewById<View>(R.id.rowTrash).setOnClickListener {
            Haptics.tap(it)
            startActivity(Intent(this, TrashActivity::class.java))
        }
        findViewById<View>(R.id.rowBackupSave).setOnClickListener { startBackupSave() }
        findViewById<View>(R.id.rowBackupRestore).setOnClickListener { startBackupRestore() }
        setupAutoBackup()

        findViewById<View>(R.id.rowWebsite).setOnClickListener {
            openLink("https://hussein.loc.cc")
        }
        findViewById<View>(R.id.rowGithub).setOnClickListener {
            openLink("https://github.com/MrHusseinX")
        }

        val versionName = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (e: Exception) {
            "1.0.0"
        }
        findViewById<TextView>(R.id.versionText).text =
            getString(R.string.version_format, versionName)
    }

    private fun setupLanguage() {
        val rows = listOf(
            LocaleHelper.LANG_SYSTEM to (R.id.langSystem to R.id.checkSystem),
            LocaleHelper.LANG_EN to (R.id.langEn to R.id.checkEn),
            LocaleHelper.LANG_FA to (R.id.langFa to R.id.checkFa),
            LocaleHelper.LANG_AR to (R.id.langAr to R.id.checkAr)
        )
        val current = LocaleHelper.language(this)
        for ((lang, ids) in rows) {
            findViewById<TextView>(ids.second).visibility =
                if (lang == current) View.VISIBLE else View.GONE
            findViewById<View>(ids.first).setOnClickListener {
                if (LocaleHelper.language(this) != lang) {
                    LocaleHelper.setLanguage(this, lang)
                    recreate()
                }
            }
        }
    }

    // ---------- Backup via system picker (Google Drive / any storage) ----------

    private fun startBackupSave() {
        if (NotesStore.load(this).isEmpty()) {
            Toast.makeText(this, R.string.backup_no_notes, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "nova-notes-backup.json")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_BACKUP_SAVE)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.backup_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startBackupRestore() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/json", "text/plain", "application/octet-stream")
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_BACKUP_RESTORE)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.backup_failed, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_BACKUP_SAVE -> saveBackupTo(uri)
            REQ_BACKUP_RESTORE -> restoreBackupFrom(uri)
            REQ_AUTO_BACKUP_PICK -> {
                if (AutoBackup.enable(this, uri)) {
                    Toast.makeText(this, R.string.auto_backup_on, Toast.LENGTH_SHORT).show()
                    // First backup right away so the file is never empty.
                    Thread {
                        if (AutoBackup.writeBackup(this)) {
                            getSharedPreferences("auto_backup", Context.MODE_PRIVATE)
                                .edit()
                                .putLong("last_backup_at", System.currentTimeMillis())
                                .apply()
                        }
                        runOnUiThread { refreshAutoBackupUi() }
                    }.start()
                } else {
                    Toast.makeText(
                        this, R.string.auto_backup_pick_failed, Toast.LENGTH_LONG
                    ).show()
                }
                refreshAutoBackupUi()
            }
        }
    }

    private fun saveBackupTo(uri: Uri) {
        val bytes = NotesStore.exportJson(this).toByteArray(Charsets.UTF_8)
        var lastError: Exception? = null
        // Google Drive's DocumentsProvider rejects the "wt" (truncate)
        // mode on many versions and the write silently fails / leaves a
        // 0-byte file. Plain "w" is the mode Drive accepts; fall back
        // through the others for local providers.
        for (mode in listOf("w", "wt", "wa")) {
            try {
                val out = contentResolver.openOutputStream(uri, mode)
                    ?: throw IllegalStateException("no output stream ($mode)")
                out.use {
                    it.write(bytes)
                    it.flush()
                }
                // Verify something actually landed before claiming success.
                val written = try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        var total = 0L
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                        }
                        total
                    } ?: -1L
                } catch (e: Exception) {
                    -1L // Drive size/readback can lag; write itself succeeded
                }
                if (written == 0L) {
                    lastError = IllegalStateException("file is empty after write ($mode)")
                    continue
                }
                Toast.makeText(
                    this,
                    getString(R.string.backup_saved) + " — " +
                        getString(R.string.backup_images_note),
                    Toast.LENGTH_LONG
                ).show()
                return
            } catch (e: Exception) {
                lastError = e
            }
        }
        Toast.makeText(
            this,
            getString(
                R.string.backup_failed_reason,
                lastError?.message ?: lastError?.javaClass?.simpleName ?: "unknown"
            ),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun restoreBackupFrom(uri: Uri) {
        val imported = try {
            val text = contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            } ?: throw IllegalStateException("no input stream")
            NotesStore.parseBackup(text, this)
        } catch (e: Exception) {
            null
        }
        if (imported == null) {
            Toast.makeText(this, R.string.backup_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.backup_restore),
            message = getString(R.string.backup_restore_confirm, imported.size),
            positiveText = getString(R.string.backup_merge),
            negativeText = getString(R.string.backup_replace),
            onPositive = {
                val current = NotesStore.load(this)
                val byId = current.associateBy { it.id }.toMutableMap()
                for (note in imported) {
                    val existing = byId[note.id]
                    if (existing == null || note.updatedAt > existing.updatedAt) {
                        byId[note.id] = note
                    }
                }
                NotesStore.save(this, byId.values.toList())
                NotesWidget.updateAll(this)
                ReminderScheduler.rescheduleAll(this)
                Toast.makeText(
                    this,
                    getString(R.string.backup_restored, imported.size),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onNegative = {
                NotesStore.save(this, imported)
                NotesWidget.updateAll(this)
                ReminderScheduler.rescheduleAll(this)
                Toast.makeText(
                    this,
                    getString(R.string.backup_restored, imported.size),
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    // ---------- Weekly auto backup ----------

    private fun setupAutoBackup() {
        val switch = findViewById<Switch>(R.id.switchAutoBackup)
        refreshAutoBackupUi()
        switch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (AutoBackup.backupUri(this) == null) {
                    // Need the user to pick the Drive file once.
                    pickAutoBackupFile()
                } else {
                    AutoBackup.setEnabled(this, true)
                    Toast.makeText(this, R.string.auto_backup_on, Toast.LENGTH_SHORT).show()
                }
            } else {
                AutoBackup.setEnabled(this, false)
                Toast.makeText(this, R.string.auto_backup_off, Toast.LENGTH_SHORT).show()
            }
            refreshAutoBackupUi()
        }
        findViewById<View>(R.id.rowAutoBackup).setOnClickListener {
            // Tapping the row (re)picks the backup file.
            pickAutoBackupFile()
        }
    }

    private fun refreshAutoBackupUi() {
        val switch = findViewById<Switch>(R.id.switchAutoBackup)
        val enabled = AutoBackup.isEnabled(this) && AutoBackup.backupUri(this) != null
        if (switch.isChecked != enabled) {
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = enabled
            setupAutoBackupListenerOnly(switch)
        }
        val last = AutoBackup.lastBackupAt(this)
        findViewById<TextView>(R.id.autoBackupStatus).text = when {
            AutoBackup.backupUri(this) == null -> getString(R.string.auto_backup_sub)
            last == 0L -> getString(R.string.auto_backup_never)
            else -> getString(
                R.string.auto_backup_last,
                DateFormat.getDateTimeInstance(
                    DateFormat.MEDIUM, DateFormat.SHORT
                ).format(Date(last))
            )
        }
    }

    private fun setupAutoBackupListenerOnly(switch: Switch) {
        switch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (AutoBackup.backupUri(this) == null) {
                    pickAutoBackupFile()
                } else {
                    AutoBackup.setEnabled(this, true)
                    Toast.makeText(this, R.string.auto_backup_on, Toast.LENGTH_SHORT).show()
                }
            } else {
                AutoBackup.setEnabled(this, false)
                Toast.makeText(this, R.string.auto_backup_off, Toast.LENGTH_SHORT).show()
            }
            refreshAutoBackupUi()
        }
    }

    private fun pickAutoBackupFile() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "nova-notes-backup.json")
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_AUTO_BACKUP_PICK)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.auto_backup_pick_failed, Toast.LENGTH_LONG).show()
            refreshAutoBackupUi()
        }
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
        }
    }
}
