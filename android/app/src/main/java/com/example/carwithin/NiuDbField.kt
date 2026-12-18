package com.example.carwithin

/**
 * `dbcmd2` application-layer field codes.
 *
 * The same logical field uses a different wire code per BLE protocol version,
 * so callers pass the negotiated version instead of hard-coding a constant.
 * V2 maps projectionInfo/dbCommand/appCommand to 0x56/0x52/0x7F; V1 maps them
 * to 0x2F/0x70/0x38.
 *
 * This mapping is only the field selector. The `dbcmd2` request frame layout
 * itself is still unconfirmed; see [NiuInstructionFrame] for the frame family
 * currently used by the read-only probes.
 */
internal enum class NiuDbField(val title: String) {
    PROJECTION_INFO("投屏信息"),
    DB_COMMAND("仪表命令"),
    APP_COMMAND("车端 App 命令"),
    ;

    /**
     * Wire code for the negotiated protocol version.
     *
     * `protocolVersion >= 20` means V2/V21 and uses the V2 codes; V1 (10) and
     * older use the V1 codes.
     */
    fun code(protocolVersion: Int): Long {
        val isV2 = protocolVersion >= 20
        return when (this) {
            PROJECTION_INFO -> if (isV2) 0x56 else 0x2F
            DB_COMMAND -> if (isV2) 0x52 else 0x70
            APP_COMMAND -> if (isV2) 0x7F else 0x38
        }
    }

    fun describe(protocolVersion: Int): String {
        val table = if (protocolVersion >= 20) "V2" else "V1"
        return "%s · %s · 0x%02X".format(title, table, code(protocolVersion))
    }
}
