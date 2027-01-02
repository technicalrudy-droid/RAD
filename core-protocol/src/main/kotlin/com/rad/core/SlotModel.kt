package com.rad.core

enum class SlotKind {
    CHANNEL,
    SENDER,
}

/**
 * Generic 1-byte wire slot (`0..255`) with an optional **local-only** alias.
 * Aliases are never transmitted over the wire; peers render the numeric byte via
 * their own saved alias or default `CH<id>` / `ID<id>` (`0` -> `ALL` for channels).
 */
data class SlotEntry(
    val id: Int,
    val alias: String? = null,
) {
    fun displayLabel(kind: SlotKind): String {
        if (kind == SlotKind.CHANNEL && id == SlotPresets.ALL_CHANNEL_ID) return "ALL"
        val clean = SlotPresets.sanitizeAlias(alias)
        return clean ?: SlotPresets.defaultLabel(kind, id)
    }
}

object SlotPresets {
    const val ALL_CHANNEL_ID = 0
    const val MIN_USER_SLOT_ID = 1
    const val MAX_USER_SLOT_ID = 99
    const val MAX_WIRE_SLOT_ID = 255
    const val MAX_ALIAS_LENGTH = 6

    private val ALLOWED_ALIAS_CHARS = Regex("[^A-Z0-9-]")

    /**
     * Sanitizes a local alias: trim, uppercase, keep only `[A-Z0-9-]`, max 6 chars.
     * Returns `null` if blank after sanitization so callers fall back to `CH<id>` / `ID<id>`.
     */
    fun sanitizeAlias(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .uppercase()
            .replace(ALLOWED_ALIAS_CHARS, "")
            .take(MAX_ALIAS_LENGTH)
        return cleaned.ifEmpty { null }
    }

    /** Formats a wire byte using default generic naming (safe for any `0..255`). */
    fun defaultLabel(kind: SlotKind, id: Int): String {
        val safeId = id and 0xFF
        return when (kind) {
            SlotKind.CHANNEL -> if (safeId == ALL_CHANNEL_ID) "ALL" else "CH$safeId"
            SlotKind.SENDER -> "ID$safeId"
        }
    }

    fun defaultChannels(): List<SlotEntry> = listOf(
        SlotEntry(0),
        SlotEntry(1),
        SlotEntry(2),
        SlotEntry(3),
    )

    fun defaultSenders(): List<SlotEntry> = listOf(
        SlotEntry(1),
        SlotEntry(2),
        SlotEntry(3),
        SlotEntry(4),
    )

    /** Resolves a received wire byte (`0..255`) using local aliases or safe generic fallback. */
    fun resolveLabel(entries: List<SlotEntry>, kind: SlotKind, wireId: Int): String {
        val safeId = wireId and 0xFF
        if (kind == SlotKind.CHANNEL && safeId == ALL_CHANNEL_ID) return "ALL"
        val match = entries.firstOrNull { it.id == safeId }
        return match?.displayLabel(kind) ?: defaultLabel(kind, safeId)
    }

    /** Picks the lowest unused integer in `1..99`, or `null` when full. */
    fun nextUnusedId(entries: List<SlotEntry>): Int? {
        val used = entries.mapTo(HashSet()) { it.id }
        for (candidate in MIN_USER_SLOT_ID..MAX_USER_SLOT_ID) {
            if (candidate !in used) return candidate
        }
        return null
    }

    fun addNext(
        entries: List<SlotEntry>,
        kind: SlotKind,
        rawAlias: String? = null,
    ): Pair<List<SlotEntry>, SlotEntry?> {
        val nextId = nextUnusedId(entries) ?: return entries to null
        val alias = if (kind == SlotKind.CHANNEL && nextId == ALL_CHANNEL_ID) null else sanitizeAlias(rawAlias)
        val entry = SlotEntry(id = nextId, alias = alias)
        return (entries + entry) to entry
    }

    fun canDelete(entries: List<SlotEntry>, kind: SlotKind, id: Int): Boolean {
        if (entries.none { it.id == id }) return false
        return when (kind) {
            SlotKind.CHANNEL -> id != ALL_CHANNEL_ID
            SlotKind.SENDER -> entries.size > 1
        }
    }

    /**
     * Deletes [id] if permitted by [canDelete]. If [activeId] is removed, falls back
     * safely to `ALL` (`0`) for channels or the first remaining ID for senders.
     */
    fun delete(
        entries: List<SlotEntry>,
        kind: SlotKind,
        id: Int,
        activeId: Int,
    ): Pair<List<SlotEntry>, Int> {
        if (!canDelete(entries, kind, id)) return entries to activeId
        val updated = entries.filterNot { it.id == id }
        val nextActive = if (activeId == id) {
            when (kind) {
                SlotKind.CHANNEL -> ALL_CHANNEL_ID
                SlotKind.SENDER -> updated.first().id
            }
        } else {
            activeId
        }
        return updated to nextActive
    }

    /** Cycles cleanly through saved local presets. */
    fun nextInCycle(entries: List<SlotEntry>, activeId: Int): Int {
        if (entries.isEmpty()) return activeId
        val idx = entries.indexOfFirst { it.id == activeId }
        if (idx < 0) return entries.first().id
        return entries[(idx + 1) % entries.size].id
    }

    /** Deterministic comma-separated serialization (`0,1=CREW,2,3`). */
    fun serialize(entries: List<SlotEntry>, kind: SlotKind): String {
        val normalized = normalize(entries, kind)
        return normalized.joinToString(",") { entry ->
            val alias = if (kind == SlotKind.CHANNEL && entry.id == ALL_CHANNEL_ID) {
                null
            } else {
                sanitizeAlias(entry.alias)
            }
            if (alias != null) "${entry.id}=$alias" else "${entry.id}"
        }
    }

    /**
     * Defensively parses persisted preset data, falling back cleanly to defaults
     * if missing, blank, or corrupted.
     */
    fun deserialize(raw: String?, kind: SlotKind): List<SlotEntry> {
        if (raw.isNullOrBlank()) {
            return if (kind == SlotKind.CHANNEL) defaultChannels() else defaultSenders()
        }
        val parsed = ArrayList<SlotEntry>()
        val seenIds = HashSet<Int>()
        for (token in raw.split(',')) {
            val trimmed = token.trim()
            if (trimmed.isEmpty()) continue
            val eqIdx = trimmed.indexOf('=')
            val idStr = if (eqIdx >= 0) trimmed.substring(0, eqIdx).trim() else trimmed
            val aliasStr = if (eqIdx >= 0) trimmed.substring(eqIdx + 1) else null
            val id = idStr.toIntOrNull() ?: continue
            val minAllowed = if (kind == SlotKind.CHANNEL) ALL_CHANNEL_ID else MIN_USER_SLOT_ID
            if (id !in minAllowed..MAX_WIRE_SLOT_ID) continue
            if (!seenIds.add(id)) continue
            val cleanAlias = if (kind == SlotKind.CHANNEL && id == ALL_CHANNEL_ID) {
                null
            } else {
                sanitizeAlias(aliasStr)
            }
            parsed.add(SlotEntry(id = id, alias = cleanAlias))
        }
        if (parsed.isEmpty()) {
            return if (kind == SlotKind.CHANNEL) defaultChannels() else defaultSenders()
        }
        return normalize(parsed, kind)
    }

    private fun normalize(entries: List<SlotEntry>, kind: SlotKind): List<SlotEntry> {
        val deduped = LinkedHashMap<Int, SlotEntry>()
        if (kind == SlotKind.CHANNEL) {
            deduped[ALL_CHANNEL_ID] = SlotEntry(ALL_CHANNEL_ID, null)
        }
        for (entry in entries) {
            val minAllowed = if (kind == SlotKind.CHANNEL) ALL_CHANNEL_ID else MIN_USER_SLOT_ID
            if (entry.id !in minAllowed..MAX_WIRE_SLOT_ID) continue
            if (kind == SlotKind.CHANNEL && entry.id == ALL_CHANNEL_ID) continue
            deduped.putIfAbsent(entry.id, SlotEntry(entry.id, sanitizeAlias(entry.alias)))
        }
        if (deduped.isEmpty()) {
            return if (kind == SlotKind.CHANNEL) defaultChannels() else defaultSenders()
        }
        return deduped.values.toList()
    }
}
