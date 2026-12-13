package cc.loc.hussein.notes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.regex.Pattern

/**
 * One section of a note. [type] is "text" (rich text, [content] is HTML)
 * or "code" ([content] is raw code with its own copy button) — so a full
 * tutorial can be saved and copied section by section.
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
    var updatedAt: Long
)

/** Local-only notes storage: one JSON file in app-private storage. No cloud. */
object NotesStore {

    private const val FILE_NAME = "notes.json"

    private val URL_PATTERN: Pattern = Pattern.compile(
        "(https?://[^\\s]+|www\\.[^\\s]+)",
        Pattern.CASE_INSENSITIVE
    )

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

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

    private fun blocksToJson(blocks: List<NoteBlock>): JSONArray {
        val array = JSONArray()
        for (b in blocks) {
            array.put(JSONObject().put("type", b.type).put("content", b.content))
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
                val type = if (b.optString("type") == "code") "code" else "text"
                blocks.add(NoteBlock(type, b.optString("content", "")))
            }
            if (blocks.isNotEmpty()) return blocks
        }
        // Old note (plain or rich HTML): becomes a single text block.
        val html = bodyHtml.ifBlank { RichText.plainToHtml(body) }
        return mutableListOf(NoteBlock("text", html))
    }

    private fun noteToJson(n: Note): JSONObject =
        JSONObject()
            .put("id", n.id)
            .put("title", n.title)
            .put("body", n.body)
            .put("bodyHtml", n.bodyHtml)
            .put("blocks", blocksToJson(n.blocks))
            .put("pinned", n.pinned)
            .put("createdAt", n.createdAt)
            .put("updatedAt", n.updatedAt)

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
            updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
        )
    }

    /** Backup file content: wrapper object with all notes. */
    fun exportJson(context: Context): String {
        val array = JSONArray()
        for (n in load(context)) array.put(noteToJson(n))
        return JSONObject()
            .put("app", "NOVA Notes")
            .put("version", 3)
            .put("exportedAt", System.currentTimeMillis())
            .put("notes", array)
            .toString(2)
    }

    /** Parses a backup file (wrapper object or bare notes array). Null if invalid. */
    fun parseBackup(text: String): List<Note>? {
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
                notes.add(noteFromJson(o))
            }
            notes
        } catch (e: Exception) {
            null
        }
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
