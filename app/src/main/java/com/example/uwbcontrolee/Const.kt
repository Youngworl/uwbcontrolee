package com.example.uwbcontrolee

import java.util.UUID

object Const {
    private const val PREFIX = "UWB_ADDR:"
    private const val UWB_SERVICE_UUID_STRING = "7b83c104-6907-4567-89ab-123456789abc"

    val SERVICE_UUID: UUID = UUID.fromString(UWB_SERVICE_UUID_STRING)
    const val UWB_SESSION_ID = 1234

    fun makeUwbMsg(address: String): String {
        return "$PREFIX$address"
    }

    fun parseUwbMsg(msg: String): String? {
        return if (msg.startsWith(PREFIX)) {
            msg.substring(PREFIX.length)
        } else {
            null
        }
    }
}
