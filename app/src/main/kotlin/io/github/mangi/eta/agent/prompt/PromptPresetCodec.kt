package io.github.mangi.eta.agent.prompt

import android.content.Context
import android.net.Uri
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 预设包的读写。
 *
 * 只认两种输入：zip（内含 `preset.json`）或裸 JSON。单包上限 256KB，
 * 解析失败时返回错误。
 */
internal object PromptPresetCodec {
    private const val ENTRY_NAME = "preset.json"

    sealed interface Result<out T> {
        data class Ok<T>(val value: T) : Result<T>
        data class Failure(val reason: String) : Result<Nothing>
    }

    fun read(context: Context, uri: Uri): Result<PromptPreset> {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > PromptPreset.MAX_BUNDLE_BYTES) return Result.Failure(AppStrings.get(R.string.prompt_preset_error_size, "包太大，超过 256 KB"))
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }
        }.getOrNull() ?: return Result.Failure(AppStrings.get(R.string.prompt_preset_error_read, "读不到文件内容"))

        return decode(bytes)
    }

    fun decode(bytes: ByteArray): Result<PromptPreset> {
        if (bytes.size > PromptPreset.MAX_BUNDLE_BYTES) return Result.Failure(AppStrings.get(R.string.prompt_preset_error_size, "包太大，超过 256 KB"))
        val json = if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            readZipEntry(bytes) ?: return Result.Failure(AppStrings.get(R.string.prompt_preset_error_entry, "zip 里没有 preset.json"))
        } else {
            bytes.toString(Charsets.UTF_8)
        }
        val preset = runCatching { PromptPreset.fromJson(JSONObject(json)) }.getOrNull()
            ?: return Result.Failure(AppStrings.get(R.string.prompt_preset_error_invalid, "preset.json 格式不对"))
        return Result.Ok(preset)
    }

    fun write(context: Context, uri: Uri, preset: PromptPreset): Result<Unit> {
        return runCatching {
            val payload = encode(preset)
            context.contentResolver.openOutputStream(uri)?.use { it.write(payload) }
                ?: return Result.Failure(AppStrings.get(R.string.prompt_preset_error_write, "无法写入目标文件"))
            Result.Ok(Unit)
        }.getOrElse { Result.Failure(AppStrings.get(R.string.prompt_preset_error_write, "无法写入目标文件")) }
    }

    fun encode(preset: PromptPreset): ByteArray {
        val json = preset.toJson().toString(2).toByteArray(Charsets.UTF_8)
        require(json.size <= PromptPreset.MAX_BUNDLE_BYTES) { "包太大，超过 256 KB" }
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry(ENTRY_NAME))
            zip.write(json)
            zip.closeEntry()
        }
        require(buffer.size() <= PromptPreset.MAX_BUNDLE_BYTES) { "包太大，超过 256 KB" }
        return buffer.toByteArray()
    }

    /** 内置预设从 assets 读，格式与导入包里的 preset.json 完全一致。 */
    fun readAsset(context: Context, assetPath: String): PromptPreset? = runCatching {
        val text = context.assets.open(assetPath).use { it.readBytes().toString(Charsets.UTF_8) }
        PromptPreset.fromJson(JSONObject(text))?.copy(builtin = true)
    }.getOrNull()

    private fun readZipEntry(bytes: ByteArray): String? = runCatching {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            val chunk = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                val selected = !entry.isDirectory && entry.name.substringAfterLast('/') == ENTRY_NAME
                val buffer = if (selected) ByteArrayOutputStream() else null
                while (true) {
                    val read = zip.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > PromptPreset.MAX_BUNDLE_BYTES) return null
                    buffer?.write(chunk, 0, read)
                }
                if (buffer != null) return buffer.toString(Charsets.UTF_8.name())
            }
            null
        }
    }.getOrNull()
}
