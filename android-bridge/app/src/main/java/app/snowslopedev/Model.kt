package app.snowslopedev

/** Everything the watch shows. null = unknown. */
data class Resort(
    val osmType: String,          // "way" or "relation"
    val osmId: Long,
    val name: String,
    val lat: Double,
    val lon: Double,
)

data class ResortInfo(
    val resort: Resort,
    val liftsTotal: Int,
    val runsTotal: Int,
    val topLat: Double, val topLon: Double, val topEle: Double?,
    val baseLat: Double, val baseLon: Double, val baseEle: Double?,
)

data class Weather(
    val tempC: Double?,
    val windKmh: Double?,
    val weatherCode: Int?,
    val snowDepthCm: Int?,
    val newSnow24hCm: Int?,
)

data class LiveStatus(val liftsOpen: Int?, val liftsTotal: Int?, val runsOpen: Int?, val runsTotal: Int?,
                      val kmOpen: Int? = null, val kmTotal: Int? = null,
                      val snowTopCm: Int? = null, val snowBaseCm: Int? = null, val source: String = "",
                      /** Per lift by name: "open", "closed", "hold", "scheduled" (only where a source publishes it). */
                      val perLift: Map<String, String>? = null,
                      val perRun: Map<String, String>? = null)

data class Conditions(
    val info: ResortInfo,
    val top: Weather?,
    val base: Weather?,
    val status: LiveStatus?,
    val distanceM: Double,
    val fetchedAtMs: Long,
)

/** Builds the BLE packets described in watch-app/main.js. Each is at most 20 bytes. */
object Packets {
    private fun u8(v: Int?): Int = if (v == null) 255 else v.coerceIn(0, 254)
    private fun u16(v: Int?): Int = if (v == null) 65535 else v.coerceIn(0, 65534)
    private fun temp(v: Double?): Int = if (v == null) 255 else (Math.round(v) + 100).toInt().coerceIn(0, 254)

    fun status(c: Conditions, nowMs: Long): ByteArray {
        val s = c.status
        val liftsTotal = s?.liftsTotal ?: c.info.liftsTotal
        val runsTotal = s?.runsTotal ?: c.info.runsTotal
        val snowTop = c.top?.snowDepthCm
        val snowBase = c.base?.snowDepthCm
        val dist = (c.distanceM / 100.0).toInt()
        val age = ((nowMs - c.fetchedAtMs) / 60000L).toInt()
        val flags = if (s != null && (s.liftsOpen != null || s.runsOpen != null)) 1 else 0
        val b = IntArray(18)
        b[0] = 1; b[1] = flags
        b[2] = u8(s?.liftsOpen); b[3] = u8(liftsTotal.takeIf { it > 0 })
        b[4] = u8(s?.runsOpen); b[5] = u8(runsTotal.takeIf { it > 0 })
        u16(snowTop).let { b[6] = it and 255; b[7] = it shr 8 }
        u16(snowBase).let { b[8] = it and 255; b[9] = it shr 8 }
        b[10] = u8(c.top?.newSnow24hCm ?: c.base?.newSnow24hCm)
        b[11] = temp(c.top?.tempC); b[12] = temp(c.base?.tempC)
        b[13] = u8(c.top?.windKmh?.let { Math.round(it).toInt() })
        b[14] = u8(c.top?.weatherCode)
        u16(dist).let { b[15] = it and 255; b[16] = it shr 8 }
        b[17] = u8(age)
        return ByteArray(b.size) { b[it].toByte() }
    }

    /** Type 5 NAV: [5, state 0 none/1 going/2 arrived, dist m lo, hi, bearing/2, steps left, kind 0 run/1 lift, ascii next step name (13)] */
    fun nav(state: Int, distM: Int, bearingDeg: Int, steps: Int, lift: Boolean, next: String): ByteArray {
        val ascii = Translit.toAscii(next).uppercase().take(13)
        val d = distM.coerceIn(0, 65534)
        val b = ByteArray(7 + ascii.length)
        b[0] = 5; b[1] = state.toByte(); b[2] = (d and 255).toByte(); b[3] = (d shr 8).toByte()
        b[4] = (((bearingDeg % 360 + 360) % 360) / 2).toByte(); b[5] = steps.coerceIn(0, 254).toByte(); b[6] = (if (lift) 1 else 0).toByte()
        for (i in ascii.indices) b[7 + i] = ascii[i].code.toByte()
        return b
    }

    /** NAV with the kind byte: 0 run, 1 lift, 2 road/path turn (the watch shows the text as it is). */
    fun navKind(state: Int, distM: Int, bearingDeg: Int, steps: Int, kind: Int, next: String): ByteArray =
        nav(state, distM, bearingDeg, steps, false, next).also { it[6] = kind.toByte() }

    /** Type 8 FRIEND: [8, idx, count, dist lo, hi, bearing/2, age min, ascii name (13)]; count 0 = no friends. */
    fun friend(idx: Int, count: Int, distM: Int, bearingDeg: Double, ageMin: Int, name: String): ByteArray {
        val n = Translit.toAscii(name).uppercase().take(13)
        val d = u16(distM)
        val b = (((bearingDeg % 360 + 360) % 360) / 2).toInt().coerceIn(0, 179)
        val head = byteArrayOf(8, idx.toByte(), count.toByte(), (d and 0xFF).toByte(), (d shr 8).toByte(), b.toByte(), ageMin.coerceIn(0, 254).toByte())
        return head + n.toByteArray(Charsets.US_ASCII)
    }

    /** Type 9 POSITION: [9, lat*1e7 int32 LE, lon*1e7 int32 LE]; the watch uses it while it has no GPS fix of its own. */
    fun position(lat: Double, lon: Double): ByteArray {
        val a = Math.round(lat * 1e7).toInt(); val o = Math.round(lon * 1e7).toInt()
        return byteArrayOf(9, a.toByte(), (a shr 8).toByte(), (a shr 16).toByte(), (a shr 24).toByte(),
            o.toByte(), (o shr 8).toByte(), (o shr 16).toByte(), (o shr 24).toByte())
    }

    /** Type 7 MESSAGE: [7, ascii "NAME: text" (19)] */
    fun message(name: String, text: String): ByteArray {
        val ascii = Translit.toAscii(name.take(8) + ": " + text).uppercase().take(19)
        return ByteArray(1 + ascii.length) { if (it == 0) 7 else ascii[it - 1].code.toByte() }
    }

    /** Type 6 TARGET: [6, ascii target name (19)] */
    fun target(name: String): ByteArray {
        val ascii = Translit.toAscii(name).uppercase().take(19)
        return ByteArray(1 + ascii.length) { if (it == 0) 6 else ascii[it - 1].code.toByte() }
    }

    /** Type 11 WHERE: [11, ascii "NAME|KIND" (19)] where you are now (the phone works it out; the watch only shows it). */
    fun where(name: String, kind: String): ByteArray {
        val k = Translit.toAscii(kind).uppercase().take(8)
        val ascii = (Translit.toAscii(name).uppercase().take(18 - k.length) + "|" + k).take(19)
        return byteArrayOf(11) + ascii.toByteArray(Charsets.US_ASCII)
    }

    /** Type 12 MEET: [12, dist lo, hi, bearing/2, ascii group name (13)]; dist 65535 = no meeting point. */
    fun meet(distM: Int, bearingDeg: Double, group: String): ByteArray {
        if (distM < 0) return byteArrayOf(12, 255.toByte(), 255.toByte(), 0)
        val d = u16(distM); val b = (((bearingDeg % 360 + 360) % 360) / 2).toInt().coerceIn(0, 179)
        return byteArrayOf(12, (d and 0xFF).toByte(), (d shr 8).toByte(), b.toByte()) + Translit.toAscii(group).uppercase().take(13).toByteArray(Charsets.US_ASCII)
    }

    fun name(name: String): ByteArray {
        val ascii = Translit.toAscii(name).uppercase().take(19)
        return byteArrayOf(2) + ascii.toByteArray(Charsets.US_ASCII)
    }
}

/** The watch font is Latin only: turn Cyrillic and accents into plain ASCII. */
object Translit {
    private val cyr = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch",
        'ш' to "sh", 'щ' to "sht", 'ъ' to "a", 'ь' to "y", 'ю' to "yu", 'я' to "ya", 'ё' to "yo",
        'ы' to "y", 'э' to "e", 'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g"
    )

    fun toAscii(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            val lower = ch.lowercaseChar()
            val m = cyr[lower]
            if (m != null) sb.append(if (ch.isUpperCase()) m.uppercase() else m) else sb.append(ch)
        }
        val n = java.text.Normalizer.normalize(sb, java.text.Normalizer.Form.NFD)
        return n.replace(Regex("\\p{M}+"), "").replace(Regex("[^\\x20-\\x7E]"), "")
    }
}
