package com.sedmelluq.discord.lavaplayer.natives.mp3

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ShortBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Minimal JNI binding for the native `libmpg123` MP3 decoder bundled in
 * `lavaplayer-natives-2.2.3.jar` (Windows x86-64 `libmpg123-0.dll` +
 * `connector.dll`, Linux x86-64/aarch64 `libconnector.so`).
 *
 * The package and class name match the exported JNI symbol prefix
 * `Java_com_sedmelluq_discord_lavaplayer_natives_mp3_Mp3DecoderLibrary_*`
 * so zero extra Java dependencies are required.
 */
class Mp3DecoderLibrary private constructor() {
    external fun create(): Long
    external fun destroy(instance: Long)
    external fun decode(
        instance: Long,
        directInput: ByteBuffer,
        inputLength: Int,
        directOutput: ShortBuffer,
        outputLengthBytes: Int,
    ): Int

    companion object {
        const val ERROR_NEED_MORE: Int = -10
        const val ERROR_NEW_FORMAT: Int = -11

        @Volatile
        private var instance: Mp3DecoderLibrary? = null

        @Volatile
        private var loadFailure: Throwable? = null

        fun getInstance(): Mp3DecoderLibrary {
            instance?.let { return it }
            loadFailure?.let { throw IllegalStateException("Native MP3 decoder unavailable", it) }
            synchronized(this) {
                instance?.let { return it }
                loadFailure?.let { throw IllegalStateException("Native MP3 decoder unavailable", it) }
                try {
                    loadNativeLibraries()
                    val lib = Mp3DecoderLibrary()
                    instance = lib
                    return lib
                } catch (t: Throwable) {
                    loadFailure = t
                    throw IllegalStateException("Native MP3 decoder unavailable: ${t.message}", t)
                }
            }
        }

        private fun loadNativeLibraries() {
            val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
            val arch = System.getProperty("os.arch", "").lowercase(Locale.ROOT)
            val resourcePaths: List<String> = when {
                os.contains("win") && (arch.contains("64") || arch.contains("amd64") || arch.contains("x86_64")) ->
                    listOf(
                        "/natives/win-x86-64/libmpg123-0.dll",
                        "/natives/win-x86-64/connector.dll",
                    )
                os.contains("win") ->
                    listOf(
                        "/natives/win-x86/libmpg123-0.dll",
                        "/natives/win-x86/connector.dll",
                    )
                os.contains("linux") && (arch.contains("aarch64") || arch.contains("arm64")) ->
                    listOf("/natives/linux-aarch64/libconnector.so")
                os.contains("linux") && (arch.contains("64") || arch.contains("amd64") || arch.contains("x86_64")) ->
                    listOf("/natives/linux-x86-64/libconnector.so")
                os.contains("mac") || os.contains("darwin") ->
                    listOf("/natives/darwin/libconnector.dylib")
                else ->
                    throw UnsupportedOperationException("Unsupported OS/arch for native MP3 decoder: $os / $arch")
            }

            val tempDir = Files.createTempDirectory("linkpoint-mp3-natives").toFile().apply {
                deleteOnExit()
            }
            for (resPath in resourcePaths) {
                val fileName = resPath.substringAfterLast('/')
                val outFile = File(tempDir, fileName).apply { deleteOnExit() }
                val stream = Mp3DecoderLibrary::class.java.getResourceAsStream(resPath)
                    ?: throw IOException("Missing native MP3 resource: $resPath")
                stream.use { input ->
                    Files.copy(input, outFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                System.load(outFile.absolutePath)
            }
        }
    }
}
