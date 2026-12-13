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

class SettingsActivity : Activity() {

    companion object {
        private const val REQ_BACKUP_SAVE = 4101
        private const val REQ_BACKUP_RESTORE = 4102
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

        findViewById<View>(R.id.rowBackupSave).setOnClickListener { startBackupSave() }
        findViewById<View>(R.id.rowBackupRestore).setOnClickListener { startBackupRestore() }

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
        }
    }

    private fun saveBackupTo(uri: Uri) {
        try {
            val json = NotesStore.exportJson(this)
            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("no output stream")
            Toast.makeText(this, R.string.backup_saved, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.backup_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun restoreBackupFrom(uri: Uri) {
        val imported = try {
            val text = contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            } ?: throw IllegalStateException("no input stream")
            NotesStore.parseBackup(text)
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
                Toast.makeText(
                    this,
                    getString(R.string.backup_restored, imported.size),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onNegative = {
                NotesStore.save(this, imported)
                Toast.makeText(
                    this,
                    getString(R.string.backup_restored, imported.size),
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
        }
    }
}
