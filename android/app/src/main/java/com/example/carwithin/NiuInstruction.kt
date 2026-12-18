package com.example.carwithin

/**
 * NIU business instruction identifiers.
 *
 * Only the identifiers are defined here. The wire payload also carries a
 * random value and two timestamps; sending is deliberately not implemented
 * until that layout is confirmed.
 */
internal enum class NiuInstruction(
    val id: Long,
    val title: String,
    val category: NiuInstructionCategory,
) {
    LEASE_ON(0x00000001, "租赁开机", NiuInstructionCategory.LEASE),
    LEASE_OFF(0x00000002, "租赁关机", NiuInstructionCategory.LEASE),
    LEASE_SEAT(0x00000003, "租赁开坐垫", NiuInstructionCategory.LEASE),

    V35S_START(0x00000004, "V35S 一键启动", NiuInstructionCategory.V35S),
    V35S_OFF(0x00000005, "V35S 关机", NiuInstructionCategory.V35S),
    V35S_ARM(0x00000006, "V35S 设防", NiuInstructionCategory.V35S),
    V35S_DISARM(0x00000007, "V35S 解除", NiuInstructionCategory.V35S),
    V35S_ALARM(0x00000008, "V35S 报警", NiuInstructionCategory.V35S),
    V35S_FIND(0x00000009, "V35S 寻车", NiuInstructionCategory.V35S),

    V35LTE_UNLOCK(0x0000000A, "V35LTE 感应开锁", NiuInstructionCategory.V35LTE),
    V35LTE_LOCK(0x0000000B, "V35LTE 关锁", NiuInstructionCategory.V35LTE),

    POWER_TOGGLE(0x0000000C, "开关电门、遥控器单击启动键", NiuInstructionCategory.CONTROL),
    REMOTE_DOUBLE_CLICK(0x0000000D, "遥控器双击", NiuInstructionCategory.CONTROL),
    HID_PAIR(0x0000000E, "开启 HID 配对 / 遥控器长按 2S", NiuInstructionCategory.HID),
    HID_BIND_TRIGGER(0x00000E01, "触发 HID 绑定", NiuInstructionCategory.HID),
    HID_STATUS(0x0000000F, "获取当前 HID 状态", NiuInstructionCategory.HID),
    HID_UNBIND(0x00000010, "取消 HID 绑定", NiuInstructionCategory.HID),
    HID_BIND_RESULT(0x00000011, "HID 绑定结果通知", NiuInstructionCategory.HID),
    HID_MULTI_BIND_RESULT(0x00000012, "多设备 HID 绑定结果通知", NiuInstructionCategory.HID),
    HID_BIND_LIST(0x00000017, "查询所有 HID 绑定信息", NiuInstructionCategory.HID),
    HID_CALIBRATION_START(0x0000001C, "开始 HID 距离校准", NiuInstructionCategory.HID),
    HID_CALIBRATION_RESULT(0x0000001D, "HID 距离校准结果查询", NiuInstructionCategory.HID),

    MULTIMEDIA_PAIR(0x00000013, "多媒体配对", NiuInstructionCategory.MULTIMEDIA),
    MULTIMEDIA_BIND_RESULT(0x00000014, "多媒体绑定结果通知", NiuInstructionCategory.MULTIMEDIA),
    MULTIMEDIA_UNBIND(0x00000015, "取消指定设备多媒体绑定", NiuInstructionCategory.MULTIMEDIA),
    MULTIMEDIA_STATUS(0x00000016, "获取当前多媒体状态", NiuInstructionCategory.MULTIMEDIA),
    MULTIMEDIA_BIND_LIST(0x00000018, "查询所有多媒体绑定信息", NiuInstructionCategory.MULTIMEDIA),

    ANCS_APPID_DOWNLOAD(0x0000001F, "下发 ANCS AppID 列表（多帧）", NiuInstructionCategory.ANCS),
    ANCS_APPID_LIST(0x00000022, "获取 ANCS AppID 列表", NiuInstructionCategory.ANCS),

    PAIR_KEY_1(0x00000D01, "配对钥匙 1", NiuInstructionCategory.KEY),
    PAIR_KEY_2(0x00000D02, "配对钥匙 2", NiuInstructionCategory.KEY),
    ;

    val hexId: String get() = "0x%08X".format(id)

    companion object {
        fun fromId(id: Long): NiuInstruction? = entries.firstOrNull { it.id == id }
    }
}

internal enum class NiuInstructionCategory(val title: String) {
    LEASE("租赁"),
    V35S("V35S"),
    V35LTE("V35LTE"),
    CONTROL("中控"),
    HID("HID"),
    MULTIMEDIA("多媒体"),
    ANCS("ANCS"),
    KEY("钥匙"),
}

internal sealed interface NiuInstructionResult {
    /** Vehicle acknowledged with 01A2 / 0182. */
    data object Acknowledged : NiuInstructionResult

    /** Vehicle rejected with 01E2 / 01C2. */
    data object Rejected : NiuInstructionResult

    data class Failed(val reason: String) : NiuInstructionResult
}
