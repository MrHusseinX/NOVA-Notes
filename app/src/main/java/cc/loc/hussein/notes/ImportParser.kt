package cc.loc.hussein.notes

import java.util.UUID

/**
 * Turns an imported .txt/.md file into a structured note automatically:
 * explanation lines become text blocks, command/code lines become code
 * blocks (each with its own copy button). Nothing is preloaded — the
 * arrangement happens only from the file the user picks.
 */
object ImportParser {

    private val COMMANDS = setOf(
        "cd", "git", "gh", "unzip", "zip", "base64", "curl", "wget", "pkg",
        "apt", "apt-get", "python", "python3", "pip", "pip3", "npm", "npx",
        "node", "echo", "export", "chmod", "chown", "mkdir", "rm", "cp", "mv",
        "ls", "ssh", "scp", "tar", "sudo", "su", "cat", "nano", "vim", "vi",
        "touch", "grep", "sed", "awk", "find", "kill", "ps", "adb", "fastboot",
        "keytool", "openssl", "java", "javac", "gradle", "make", "docker",
        "systemctl", "service", "ping", "ifconfig", "ip", "df", "du", "top",
        "source", "alias", "ln", "head", "tail", "clear", "exit", "whoami",
        "termux-setup-storage", "am", "pm", "settings", "getprop", "setprop"
    )

    /** Builds a note from file [text]; title from first heading or [fileName]. */
    fun parse(fileName: String, text: String): Note {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n")

        var title = ""
        var startIndex = 0
        // Title: first markdown heading line, if the file starts with one.
        for ((i, raw) in lines.withIndex()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                title = line.trimStart('#').trim()
                startIndex = i + 1
            }
            break
        }
        if (title.isBlank()) {
            title = fileName.substringBeforeLast('.', fileName)
                .replace('_', ' ').replace('-', ' ').trim()
                .ifBlank { "Imported" }
        }

        val blocks = mutableListOf<NoteBlock>()
        var currentType: String? = null
        val current = mutableListOf<String>()
        var inFence = false

        fun flush() {
            if (currentType != null && current.isNotEmpty()) {
                val joined = current.joinToString("\n").trim('\n')
                if (joined.isNotBlank()) {
                    blocks.add(
                        if (currentType == "code") NoteBlock("code", joined)
                        else NoteBlock("text", textToHtml(joined))
                    )
                }
            }
            current.clear()
            currentType = null
        }

        fun addLine(type: String, line: String) {
            if (currentType != type) {
                flush()
                currentType = type
            }
            current.add(line)
        }

        for (i in startIndex until lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            if (line.startsWith("```")) {
                flush()
                inFence = !inFence
                continue
            }
            if (inFence) {
                addLine("code", raw.trimEnd())
                continue
            }
            if (line.isEmpty()) {
                flush()
                continue
            }
            if (isCodeLine(raw, line)) {
                addLine("code", stripPrompt(line))
            } else {
                addLine("text", line)
            }
        }
        flush()
        if (blocks.isEmpty()) blocks.add(NoteBlock("text", ""))

        val body = blocks.joinToString("\n\n") { block ->
            if (block.type == "code") block.content
            else RichText.fromHtml(block.content).toString()
        }
        val bodyHtml = blocks.joinToString("<br><br>") { block ->
            if (block.type == "code") {
                "<pre>" + RichText.escapeHtml(block.content) + "</pre>"
            } else block.content
        }
        val now = System.currentTimeMillis()
        return Note(
            id = UUID.randomUUID().toString(),
            title = title,
            body = body,
            bodyHtml = bodyHtml,
            blocks = blocks,
            pinned = false,
            createdAt = now,
            updatedAt = now
        )
    }

    private fun stripPrompt(line: String): String =
        if (line.startsWith("$ ")) line.substring(2).trim() else line

    private fun isCodeLine(raw: String, line: String): Boolean {
        // Markdown indented code block.
        if (raw.startsWith("    ") || raw.startsWith("\t")) return true
        val stripped = stripPrompt(line)
        if (line.startsWith("$ ")) return true
        if (stripped.startsWith("./") || stripped.startsWith("~/") ||
            stripped.startsWith("/storage/") || stripped.startsWith("/")
        ) return true
        val firstToken = stripped.split(Regex("\\s+")).firstOrNull()
            ?.trimEnd(':')?.lowercase().orEmpty()
        if (firstToken in COMMANDS) return true
        // Shell chaining / flags / redirects strongly suggest a command,
        // but only when the line is mostly Latin (not an explanation).
        val latin = stripped.count { it in 'a'..'z' || it in 'A'..'Z' }
        val nonLatin = stripped.count { it.code > 0x590 }
        if (latin > 0 && nonLatin == 0) {
            if (" && " in stripped || " || " in stripped) return true
            if (Regex("\\s--[a-zA-Z]").containsMatchIn(stripped)) return true
            if (Regex("^[A-Z_][A-Z0-9_]*=").containsMatchIn(stripped)) return true
        }
        return false
    }

    /** Plain text section to the rich-text HTML subset; headings/bold kept. */
    private fun textToHtml(text: String): String =
        text.split("\n").joinToString("<br>") { rawLine ->
            val line = rawLine.trim()
            when {
                line.startsWith("#") ->
                    "<b>" + RichText.escapeHtml(line.trimStart('#').trim()) + "</b>"
                else -> RichText.escapeHtml(line)
                    .replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>")
            }
        }
}
