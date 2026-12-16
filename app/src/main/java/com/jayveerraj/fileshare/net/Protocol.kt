package com.jayveerraj.fileshare.net

import org.json.JSONObject

/** LocalSend protocol v2 (https://github.com/localsend/protocol), which this app implements. */
object LocalSend {
    const val VERSION = "2.1"
    const val PORT = 53317
    const val MULTICAST_GROUP = "224.0.0.167"
    const val API = "/api/localsend/v2"
}

enum class DeviceType(val wire: String) {
    MOBILE("mobile"), DESKTOP("desktop"), WEB("web"), HEADLESS("headless"), SERVER("server");

    companion object {
        // Unknown values fall back to desktop, like the official app.
        fun parse(value: String?) = entries.firstOrNull { it.wire == value } ?: DESKTOP
    }
}

/** What a device says about itself in announcements, `register` and `prepare-upload`. */
data class DeviceInfo(
    val alias: String,
    val fingerprint: String,
    val deviceModel: String? = null,
    val deviceType: DeviceType = DeviceType.MOBILE,
    val port: Int = LocalSend.PORT,
    val https: Boolean = true,
    val download: Boolean = false,
    val version: String = LocalSend.VERSION,
) {
    fun toJson(announce: Boolean? = null): JSONObject = JSONObject().apply {
        put("alias", alias)
        put("version", version)
        put("deviceModel", deviceModel ?: JSONObject.NULL)
        put("deviceType", deviceType.wire)
        put("fingerprint", fingerprint)
        put("port", port)
        put("protocol", if (https) "https" else "http")
        put("download", download)
        if (announce != null) put("announce", announce)
    }

    companion object {
        /** [defaults] fills in what a `register` response leaves out (port and protocol). */
        fun fromJson(json: JSONObject, defaults: DeviceInfo? = null) = DeviceInfo(
            alias = json.string("alias")?.take(MAX_ALIAS) ?: defaults?.alias ?: "Unknown",
            fingerprint = json.string("fingerprint") ?: defaults?.fingerprint ?: "",
            deviceModel = json.string("deviceModel")?.take(MAX_ALIAS) ?: defaults?.deviceModel,
            deviceType = if (json.isNull("deviceType")) defaults?.deviceType ?: DeviceType.DESKTOP else DeviceType.parse(json.string("deviceType")),
            port = json.optInt("port", defaults?.port ?: LocalSend.PORT).takeIf { it in 1..65535 } ?: LocalSend.PORT,
            https = json.string("protocol")?.let { it == "https" } ?: defaults?.https ?: true,
            download = json.optBoolean("download", false),
            version = json.string("version") ?: defaults?.version ?: LocalSend.VERSION,
        )

        private const val MAX_ALIAS = 100
    }
}

/** A device found on the network. Devices are told apart by their certificate fingerprint. */
data class Device(val ip: String, val info: DeviceInfo) {
    val key: String get() = info.fingerprint.uppercase().ifEmpty { "$ip:${info.port}" }
}

data class FileInfo(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String,
    val sha256: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("fileName", fileName)
        put("size", size)
        put("fileType", fileType)
        put("sha256", sha256 ?: JSONObject.NULL)
        put("preview", JSONObject.NULL)
    }

    companion object {
        fun fromJson(json: JSONObject) = FileInfo(
            id = json.string("id") ?: throw IllegalArgumentException("missing id"),
            fileName = json.string("fileName") ?: throw IllegalArgumentException("missing fileName"),
            size = json.optLong("size", -1).also { require(it >= 0) { "invalid size" } },
            fileType = json.string("fileType") ?: "application/octet-stream",
            sha256 = json.string("sha256"),
        )
    }
}

internal fun prepareUploadJson(sender: DeviceInfo, files: List<FileInfo>): JSONObject = JSONObject().apply {
    put("info", sender.toJson())
    put("files", JSONObject().apply { files.forEach { put(it.id, it.toJson()) } })
}

/** org.json returns "null" from optString for JSON nulls, so nulls and missing keys are handled here. */
internal fun JSONObject.string(key: String): String? = if (isNull(key)) null else optString(key)
