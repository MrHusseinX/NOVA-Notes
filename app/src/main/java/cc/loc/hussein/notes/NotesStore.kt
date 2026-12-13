package cc.loc.hussein.notes

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.regex.Pattern

/**
 * One section of a note. [type] is "text" (rich text, [content] is HTML),
 * "code" ([content] is raw code with its own copy button) or "image"
 * ([content] is the file name inside the app-private images folder).
 */
data class NoteBlock(
    val type: String,
    var content: String
)

data class Note(
    val id: String,
    var title: String,
    /** Plain text of all blocks joined; used for search, preview, copy-all. */
    var body: String,
    /** Rich-text HTML of all blocks joined (code as <pre>); compat field. */
    var bodyHtml: String = "",
    /** Structured blocks; derived from [body]/[bodyHtml] for old notes. */
    var blocks: MutableList<NoteBlock> = mutableListOf(),
    var pinned: Boolean,
    val createdAt: Long,
    var updatedAt: Long,
    /** Category label (preset key or custom text); empty = none. */
    var category: String = "",
    /** Reminder time in epoch millis; 0 = no reminder. */
    var reminderAt: Long = 0L,
    /** When the note was moved to trash (epoch millis); 0 = not in trash. */
    var deletedAt: Long = 0L,
    /** Per-note lock: base64 salt + salted SHA-256 hash of its own PIN. */
    var lockSalt: String = "",
    var lockHash: String = "",
    /** Whether fingerprint can unlock this note (in addition to its PIN). */
    var lockFingerprint: Boolean = false
) {
    /** True when this note has its own PIN lock. */
    val isLocked: Boolean get() = lockHash.isNotEmpty()

    /** True when this note sits in the trash. */
    val isTrashed: Boolean get() = deletedAt > 0L
}

/** Local-only notes storage: one JSON file in app-private storage. No cloud. */
object NotesStore {

    private const val FILE_NAME = "notes.json"

    private val URL_PATTERN: Pattern = Pattern.compile(
        "(https?://[^\\s]+|www\\.[^\\s]+)",
        Pattern.CASE_INSENSITIVE
    )

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    /** App-private folder holding note images. */
    fun imagesDir(context: Context): File =
        File(context.filesDir, "images").apply { mkdirs() }

    fun imageFile(context: Context, name: String): File =
        File(imagesDir(context), File(name).name)

    /** Deletes the image files belonging to [note] (best effort). */
    fun deleteNoteImages(context: Context, note: Note) {
        for (b in note.blocks) {
            if (b.type == "image") {
                try { imageFile(context, b.content).delete() } catch (e: Exception) { }
            }
        }
    }

    /** Per-image cap for embedding into a JSON backup (base64 inflates ~33%). */
    const val MAX_EMBED_IMAGE_BYTES = 2L * 1024 * 1024

    @Synchronized
    fun load(context: Context): MutableList<Note> = readNotes(context)

    private fun readNotes(context: Context): MutableList<Note> {
        val f = file(context)
        if (!f.exists()) return mutableListOf()
        return try {
            val array = JSONArray(f.readText(Charsets.UTF_8))
            val notes = mutableListOf<Note>()
            for (i in 0 until array.length()) {
                notes.add(noteFromJson(array.getJSONObject(i)))
            }
            notes
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    @Synchronized
    fun save(context: Context, notes: List<Note>) {
        try {
            val array = JSONArray()
            for (n in notes) array.put(noteToJson(n))
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(array.toString(), Charsets.UTF_8)
            tmp.renameTo(file(context))
        } catch (e: Exception) {
            // Storage full or IO error: keep the app alive, note stays in memory.
        }
    }

    private fun blocksToJson(
        blocks: List<NoteBlock>,
        context: Context? = null,
        embedImages: Boolean = false
    ): JSONArray {
        val array = JSONArray()
        for (b in blocks) {
            val o = JSONObject().put("type", b.type).put("content", b.content)
            if (embedImages && context != null && b.type == "image") {
                try {
                    val f = imageFile(context, b.content)
                    if (f.exists() && f.length() in 1..MAX_EMBED_IMAGE_BYTES) {
                        o.put(
                            "imageData",
                            Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                        )
                    }
                } catch (e: Exception) {
                    // Too big / unreadable: block stays, image not embedded.
                }
            }
            array.put(o)
        }
        return array
    }

    private fun blocksFromJson(o: JSONObject, body: String, bodyHtml: String):
        MutableList<NoteBlock> {
        val array = o.optJSONArray("blocks")
        if (array != null && array.length() > 0) {
            val blocks = mutableListOf<NoteBlock>()
            for (i in 0 until array.length()) {
                val b = array.optJSONObject(i) ?: continue
                val rawType = b.optString("type")
                val type = if (rawType == "code" || rawType == "image") rawType else "text"
                blocks.add(NoteBlock(type, b.optString("content", "")))
            }
            if (blocks.isNotEmpty()) return blocks
        }
        // Old note (plain or rich HTML): becomes a single text block.
        val html = bodyHtml.ifBlank { RichText.plainToHtml(body) }
        return mutableListOf(NoteBlock("text", html))
    }

    private fun noteToJson(
        n: Note,
        context: Context? = null,
        embedImages: Boolean = false
    ): JSONObject =
        JSONObject()
            .put("id", n.id)
            .put("title", n.title)
            .put("body", n.body)
            .put("bodyHtml", n.bodyHtml)
            .put("blocks", blocksToJson(n.blocks, context, embedImages))
            .put("pinned", n.pinned)
            .put("createdAt", n.createdAt)
            .put("updatedAt", n.updatedAt)
            .put("category", n.category)
            .put("reminderAt", n.reminderAt)
            .put("deletedAt", n.deletedAt)
            .put("lockSalt", n.lockSalt)
            .put("lockHash", n.lockHash)
            .put("lockFingerprint", n.lockFingerprint)

    private fun noteFromJson(o: JSONObject): Note {
        val body = o.optString("body", "")
        val bodyHtml = o.optString("bodyHtml", "")
        return Note(
            id = o.optString("id", UUID.randomUUID().toString()),
            title = o.optString("title", ""),
            body = body,
            bodyHtml = bodyHtml,
            blocks = blocksFromJson(o, body, bodyHtml),
            pinned = o.optBoolean("pinned", false),
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
            category = o.optString("category", ""),
            reminderAt = o.optLong("reminderAt", 0L),
            deletedAt = o.optLong("deletedAt", 0L),
            lockSalt = o.optString("lockSalt", ""),
            lockHash = o.optString("lockHash", ""),
            lockFingerprint = o.optBoolean("lockFingerprint", false)
        )
    }

    /**
     * Backup file content: wrapper object with all notes. Images up to
     * [MAX_EMBED_IMAGE_BYTES] each are embedded as base64; larger images
     * keep their block but the picture itself is not in the backup.
     */
    fun exportJson(context: Context): String {
        val array = JSONArray()
        for (n in load(context)) array.put(noteToJson(n, context, embedImages = true))
        return JSONObject()
            .put("app", "NOVA Notes")
            .put("version", 5)
            .put("exportedAt", System.currentTimeMillis())
            .put("notes", array)
            .toString(2)
    }

    /**
     * Parses a backup file (wrapper object or bare notes array). Null if
     * invalid. Embedded base64 images are written back into the app-private
     * images folder when [context] is given.
     */
    fun parseBackup(text: String, context: Context? = null): List<Note>? {
        return try {
            val trimmed = text.trim()
            val array = if (trimmed.startsWith("{")) {
                JSONObject(trimmed).optJSONArray("notes") ?: return null
            } else {
                JSONArray(trimmed)
            }
            val notes = mutableListOf<Note>()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                if (context != null) restoreEmbeddedImages(context, o)
                notes.add(noteFromJson(o))
            }
            notes
        } catch (e: Exception) {
            null
        }
    }

    /** Writes any base64-embedded images of one backup note to disk. */
    private fun restoreEmbeddedImages(context: Context, noteJson: JSONObject) {
        val blocks = noteJson.optJSONArray("blocks") ?: return
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            if (b.optString("type") != "image") continue
            val data = b.optString("imageData", "")
            if (data.isEmpty()) continue
            try {
                val bytes = Base64.decode(data, Base64.DEFAULT)
                if (bytes.isNotEmpty() && bytes.size <= MAX_EMBED_IMAGE_BYTES) {
                    imageFile(context, b.optString("content", "image.jpg"))
                        .writeBytes(bytes)
                }
            } catch (e: Exception) {
                // Corrupt image data: skip it, the note still restores.
            }
        }
    }

    /** How long a deleted note stays in the trash before auto-purge. */
    const val TRASH_KEEP_MS = 30L * 24 * 60 * 60 * 1000

    /** Notes that are not in the trash. */
    fun active(notes: List<Note>): List<Note> = notes.filter { !it.isTrashed }

    /** Notes currently in the trash, most recently deleted first. */
    fun trashed(notes: List<Note>): List<Note> =
        notes.filter { it.isTrashed }.sortedByDescending { it.deletedAt }

    /**
     * Permanently deletes trash notes older than [TRASH_KEEP_MS]
     * (including their image files). Returns how many were purged.
     * Saves only when something actually changed.
     */
    @Synchronized
    fun purgeExpiredTrash(context: Context): Int {
        val notes = readNotes(context)
        val cutoff = System.currentTimeMillis() - TRASH_KEEP_MS
        val expired = notes.filter { it.isTrashed && it.deletedAt < cutoff }
        if (expired.isEmpty()) return 0
        for (note in expired) deleteNoteImages(context, note)
        save(context, notes.filter { it !in expired })
        return expired.size
    }

    fun sorted(notes: List<Note>): List<Note> =
        notes.sortedWith(
            compareByDescending<Note> { it.pinned }
                .thenByDescending { it.updatedAt }
        )

    /** All links found in the text, normalized to openable URLs. */
    fun extractLinks(text: String): List<String> {
        val matcher = URL_PATTERN.matcher(text)
        val links = mutableListOf<String>()
        while (matcher.find()) {
            var url = matcher.group().trimEnd('.', ',', ';', ')', ']', '}', '"', '\'')
            if (url.startsWith("www.", ignoreCase = true)) url = "https://$url"
            if (url.isNotEmpty() && url !in links) links.add(url)
        }
        return links
    }

    /** Short domain label for a link chip, e.g. "🔗 youtube.com". */
    fun linkLabel(url: String): String {
        val domain = url
            .substringAfter("://", url)
            .substringBefore("/")
            .substringBefore("?")
            .removePrefix("www.")
        return "🔗 $domain"
    }

}
