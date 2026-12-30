package org.mobilerf

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

private const val BASE = "https://www.tuneecu.vip/mobilerf/ota/"

// HttpsURLConnection negotiates gzip and decompresses transparently.
// Bound the decoded bytes even when the server omits Content-Length.
private fun <T> fetch(file: String, read: (InputStream) -> T): T {
    val connection = URL(BASE + file).openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 8000
        connection.readTimeout = 15000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
        return connection.inputStream.use(read)
    } finally {
        connection.disconnect()
    }
}

internal class FirmwareRelease private constructor(
    val version: String, val size: Int, val gzipSize: Int, private val sha256: String
) {
    fun newerThan(running: String) = runCatching {
        versionCodeOf(version) > versionCodeOf(running)
    }.getOrDefault(false)

    fun verify(image: Firmware): Firmware {
        check(image.version == version && image.bytes.size == size &&
            image.digest.hex().equals(sha256, ignoreCase = true)) { "固件版本、大小或 SHA-256 不匹配" }
        return image
    }

    fun download() = verify(fetch("MobileRF-$version.bin", Firmware::read))

    companion object {
        fun latest() = fetch("latest.json", ::parse)
        fun parse(input: InputStream): FirmwareRelease {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(output.size() + n <= 8192) { "版本清单过大" }
                output.write(buffer, 0, n)
            }
            val json = JSONObject(output.toString("UTF-8"))
            require(json.getString("model") == "mobilerf-esp32c3")
            val version = json.getString("version")
            versionCodeOf(version)
            val size = json.get("size").toString().toInt()
            val gzipSize = json.get("gzipSize").toString().toInt()
            val digest = json.getString("sha256")
            require(size in 8192..0x1f0000 && size % 4096 == 0 && gzipSize in 1..0x200000)
            require(digest.matches(Regex("[a-fA-F0-9]{64}")))
            return FirmwareRelease(version, size, gzipSize, digest)
        }
    }
}
