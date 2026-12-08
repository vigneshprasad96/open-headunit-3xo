package com.andrerinas.openheadunit.main.horizon

/**
 * Where the headlights are read, once the console session has found it (2.5.4): set from the laptop
 * console (`hu headlight`), kept in the app's preferences, and preferred over the screen dimming guess.
 *
 * Sources:
 *  - `tw:<id>[:<ctor>]:<field>`: a TopWay MCU message; field arg1, arg2 or byteN (byte N of its array);
 *    ctor is TWUtil's constructor argument (-1 for none, the default);
 *  - `file:<path>`: the first whole number in a driver file;
 *  - `setting:<table>.<name>`: an Android setting (system, global or secure).
 * The headlights are on when `value and mask == on`.
 */
data class HeadlightRule(val source: Source, val mask: Int, val on: Int) {

    sealed class Source {
        data class Tw(val id: Int, val ctor: Int, val field: String) : Source()
        data class FileValue(val path: String) : Source()
        data class Setting(val table: String, val name: String) : Source()
    }

    fun headlightsOn(value: Int): Boolean = value and mask == on

    fun describe(): String = "${format(source)} mask=0x%X on=%d".format(mask, on)

    companion object {
        private val FIELD = Regex("arg1|arg2|byte\\d{1,3}")

        fun parseSource(text: String): Source? {
            val parts = text.trim().split(':')
            return when (parts.firstOrNull()) {
                "tw" -> {
                    val id = parts.getOrNull(1)?.let(::number) ?: return null
                    val (ctor, field) = when (parts.size) {
                        3 -> -1 to parts[2]
                        4 -> (number(parts[2]) ?: return null) to parts[3]
                        else -> return null
                    }
                    if (id !in 0..0xFFFF || !FIELD.matches(field)) null else Source.Tw(id, ctor, field)
                }
                "file" -> text.trim().removePrefix("file:").takeIf { it.startsWith("/") }?.let { Source.FileValue(it) }
                "setting" -> {
                    val rest = text.trim().removePrefix("setting:")
                    val table = rest.substringBefore('.')
                    val name = rest.substringAfter('.', "")
                    if (table in listOf("system", "global", "secure") && name.isNotEmpty()) Source.Setting(table, name) else null
                }
                else -> null
            }
        }

        fun format(source: Source): String = when (source) {
            is Source.Tw -> "tw:0x%X:%d:%s".format(source.id, source.ctor, source.field)
            is Source.FileValue -> "file:${source.path}"
            is Source.Setting -> "setting:${source.table}.${source.name}"
        }

        /** "0x1F", "31" or "-1". */
        fun number(text: String): Int? {
            val t = text.trim()
            return if (t.startsWith("0x", ignoreCase = true)) t.substring(2).toLongOrNull(16)?.toInt() else t.toIntOrNull()
        }

        /** The first whole number in a file's or setting's text. */
        fun firstNumber(text: String?): Int? = text?.let { Regex("-?\\d+").find(it)?.value?.toIntOrNull() }

        /** The value a TopWay message gives for [field]. */
        fun twValue(field: String, arg1: Int, arg2: Int, obj: Any?): Int? = when {
            field == "arg1" -> arg1
            field == "arg2" -> arg2
            field.startsWith("byte") -> (obj as? ByteArray)?.getOrNull(field.removePrefix("byte").toInt())?.toInt()?.and(0xFF)
            else -> null
        }
    }
}
