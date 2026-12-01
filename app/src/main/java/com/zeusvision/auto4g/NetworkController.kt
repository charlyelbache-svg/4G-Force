package com.zeusvision.auto4g

import android.content.Context

/** Network type mask for LTE and LTE carrier aggregation, excluding 2G, 3G and 5G. */
private const val LTE_ONLY_MASK = "01000001000000000000"
private const val MAX_PHONE_SLOTS_TO_PROBE = 4

object NetworkController {
    data class SavedSlot(val slot: Int, val mask: String)

    class NetworkException(message: String) : Exception(message)

    /** Reads each available SIM slot and returns its current user network mask. */
    fun readOriginalSlots(shell: INetworkShell): List<SavedSlot> {
        val originals = mutableListOf<SavedSlot>()
        for (slot in 0 until MAX_PHONE_SLOTS_TO_PROBE) {
            val output = shell.execute("cmd phone get-allowed-network-types-for-users -s $slot")
            val mask = parseMask(output)
            if (mask != null && mask.any { it == '1' }) {
                originals += SavedSlot(slot, mask)
            }
        }
        if (originals.isEmpty()) {
            throw NetworkException(
                "Este Android no devolvió una máscara de red compatible. No se cambió ninguna SIM. " +
                    "La función cmd phone suele estar disponible en Android 12 o superior."
            )
        }
        return originals
    }

    /** Applies LTE only after the original masks have been durably saved by the caller. */
    fun applyLte(shell: INetworkShell, originals: List<SavedSlot>) {
        val changed = mutableListOf<SavedSlot>()
        for (saved in originals) {
            val result = shell.execute(
                "cmd phone set-allowed-network-types-for-users -s ${saved.slot} $LTE_ONLY_MASK"
            )
            if (!commandSucceeded(result)) {
                // Roll back any SIM already changed. The caller also performs a full restore.
                changed.asReversed().forEach { previous ->
                    shell.execute(
                        "cmd phone set-allowed-network-types-for-users -s ${previous.slot} ${previous.mask}"
                    )
                }
                throw NetworkException(
                    "Android rechazó el cambio en la SIM ${saved.slot + 1}. " +
                        "Se intentó devolver las SIM anteriores a su modo original. Detalle: ${result.take(180)}"
                )
            }
            changed += saved
        }
    }

    /** Restores every SIM to the exact mask captured before LTE was enabled. */
    fun restore(shell: INetworkShell, slots: List<SavedSlot>): Boolean {
        if (slots.isEmpty()) return false
        var allOk = true
        slots.forEach { saved ->
            val result = shell.execute(
                "cmd phone set-allowed-network-types-for-users -s ${saved.slot} ${saved.mask}"
            )
            if (!commandSucceeded(result)) allOk = false
        }
        return allOk
    }

    private fun commandSucceeded(result: String): Boolean {
        if (!result.startsWith("EXIT=0\n")) return false
        val body = result.substringAfter('\n').trim()
        // AOSP prints "... completed". Accept a blank body for OEM variants that stay quiet,
        // but do not treat arbitrary error text as a successful network change.
        return body.isEmpty() || body.contains("completed", ignoreCase = true) || body.equals("true", ignoreCase = true)
    }

    /**
     * AOSP's get-allowed-network-types-for-users prints symbolic names separated by "|"
     * (for example LTE|NR), not the numeric mask. Convert those names back to the bitmask
     * expected by set-allowed-network-types-for-users. Numeric/hex fallbacks are retained
     * for OEM builds that return a different representation.
     */
    private fun parseMask(result: String): String? {
        if (!result.startsWith("EXIT=0\n")) return null
        val body = result.substringAfter('\n').trim()
        if (body.isEmpty() || body.equals("UNKNOWN", ignoreCase = true)) return null

        val names = body.split('|').map { it.trim().uppercase() }
        val nameBits = mapOf(
            "GPRS" to 0,
            "EDGE" to 1,
            "UMTS" to 2,
            "CDMA" to 3,
            "EVDO_0" to 4,
            "CDMA - EVDO REV. 0" to 4,
            "EVDO_A" to 5,
            "CDMA - EVDO REV. A" to 5,
            "1XRTT" to 6,
            "CDMA - 1XRTT" to 6,
            "HSDPA" to 7,
            "HSUPA" to 8,
            "HSPA" to 9,
            "IDEN" to 10,
            "EVDO_B" to 11,
            "CDMA - EVDO REV. B" to 11,
            "LTE" to 12,
            "EHRPD" to 13,
            "CDMA - EHRPD" to 13,
            "HSPAP" to 14,
            "HSPA+" to 14,
            "GSM" to 15,
            "TD_SCDMA" to 16,
            "IWLAN" to 17,
            // LTE_CA had its own bit in older Android versions; newer releases fold it into LTE.
            "LTE_CA" to 18,
            "NR" to 19,
            "NB_IOT_NTN" to 20
        )
        if (names.isNotEmpty() && names.all { it in nameBits }) {
            val mask = names.fold(0L) { acc, name -> acc or (1L shl nameBits.getValue(name)) }
            if (mask != 0L) return java.lang.Long.toBinaryString(mask)
        }

        val binary = Regex("(?<![01])[01]{20,64}(?![01])").findAll(body).lastOrNull()?.value
        if (binary != null) return binary

        val hex = Regex("(?i)0x([0-9a-f]{1,16})").findAll(body).lastOrNull()?.groupValues?.getOrNull(1)
        if (hex != null) {
            val value = hex.toLongOrNull(16) ?: return null
            return if (value > 0L) java.lang.Long.toBinaryString(value) else null
        }

        val number = Regex("(?<!\\d)\\d{1,19}(?!\\d)").findAll(body)
            .mapNotNull { it.value.toLongOrNull() }
            .lastOrNull() ?: return null
        if (number <= 0L) return null
        return java.lang.Long.toBinaryString(number)
    }
}

object SessionStore {
    private const val PREFS = "lte_auto_off_session"
    private const val KEY_ACTIVE = "active"
    private const val KEY_END_AT = "end_at"
    private const val KEY_COUNT = "slot_count"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(context: Context, slots: List<NetworkController.SavedSlot>, endAt: Long) {
        val editor = prefs(context).edit()
            .putBoolean(KEY_ACTIVE, true)
            .putLong(KEY_END_AT, endAt)
            .putInt(KEY_COUNT, slots.size)
        slots.forEachIndexed { index, saved ->
            editor.putInt("slot_$index", saved.slot)
            editor.putString("mask_$index", saved.mask)
        }
        if (!editor.commit()) {
            throw IllegalStateException("No se pudo guardar la copia de seguridad de la red original.")
        }
    }

    fun isActive(context: Context): Boolean = prefs(context).getBoolean(KEY_ACTIVE, false)
    fun endAt(context: Context): Long = prefs(context).getLong(KEY_END_AT, 0L)

    fun slots(context: Context): List<NetworkController.SavedSlot> {
        val p = prefs(context)
        return (0 until p.getInt(KEY_COUNT, 0)).mapNotNull { index ->
            val slot = p.getInt("slot_$index", -1)
            val mask = p.getString("mask_$index", null)
            if (slot in 0..3 && !mask.isNullOrBlank() && mask.matches(Regex("[01]{1,64}"))) {
                NetworkController.SavedSlot(slot, mask)
            } else null
        }
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
