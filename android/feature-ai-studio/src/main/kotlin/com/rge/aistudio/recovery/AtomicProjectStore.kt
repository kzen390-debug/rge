package com.rge.aistudio.recovery

import java.io.File
import java.io.FileOutputStream

/**
 * Result of checking crash sentinels when a new editor session starts.
 */
data class CrashSessionStatus(
    val uncleanPreviousShutdown: Boolean,
    val consecutiveCrashes: Int,
    val safeModeBootLoopGuard: Boolean,
)

/**
 * Outcome of attempting to restore the authored project from atomic autosave storage.
 */
sealed class RecoveryOutcome {
    data class RecoveredPrimary(val afterUncleanShutdown: Boolean) : RecoveryOutcome()
    data class RecoveredBackup(val quarantinedFile: File?) : RecoveryOutcome()
    data class SafeModeStarterFallback(val consecutiveCrashes: Int, val quarantinedFile: File?) : RecoveryOutcome()
    data class StarterFallback(val hadCorruptAutosave: Boolean) : RecoveryOutcome()
}

/**
 * Crash-resilient, atomic `.rge` project autosave store with:
 * - Durable temp-file + `fsync` + atomic rename writes (`autosave.rge.tmp` -> `autosave.rge`).
 * - Rotating last-known-good backup (`autosave.prev.rge`).
 * - Corrupt archive quarantine (`crash_quarantine/`) so user data is never silently destroyed.
 * - Unclean-shutdown sentinel (`session.lock`) and boot-loop safe-mode breaker.
 *
 * Pure JVM `java.io.File` implementation so both Android `:app` and JVM unit tests share identical logic.
 */
class AtomicProjectStore(
    private val rootDir: File,
    private val maxBootLoopCrashes: Int = DEFAULT_MAX_BOOT_LOOP_CRASHES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    val primaryFile: File = File(rootDir, "autosave.rge")
    val backupFile: File = File(rootDir, "autosave.prev.rge")
    val tempFile: File = File(rootDir, "autosave.rge.tmp")
    val sessionLockFile: File = File(rootDir, "session.lock")
    val crashCountFile: File = File(rootDir, "crash_count.txt")
    val quarantineDir: File = File(rootDir, "crash_quarantine")

    companion object {
        const val DEFAULT_MAX_BOOT_LOOP_CRASHES = 3
        private const val MAX_QUARANTINED_FILES = 5
    }

    /**
     * Marks the start of an active editor session and detects whether the previous session
     * exited abnormally (leaving `session.lock` behind).
     */
    fun beginSession(): CrashSessionStatus {
        rootDir.mkdirs()
        val unclean = sessionLockFile.exists()
        val crashes = if (unclean) {
            val prev = readCrashCount()
            val next = prev + 1
            writeCrashCount(next)
            next
        } else {
            0
        }
        runCatching { sessionLockFile.writeText(clockMs().toString()) }
        return CrashSessionStatus(
            uncleanPreviousShutdown = unclean,
            consecutiveCrashes = crashes,
            safeModeBootLoopGuard = crashes >= maxBootLoopCrashes,
        )
    }

    /**
     * Marks a clean session shutdown, clearing `session.lock` and resetting the crash counter.
     */
    fun markCleanShutdown() {
        runCatching {
            if (sessionLockFile.exists()) sessionLockFile.delete()
            writeCrashCount(0)
        }
    }

    /**
     * Atomically writes [bytes] to `autosave.rge` using `fsync` + temp-file rename,
     * rotating the previous valid `autosave.rge` to `autosave.prev.rge`.
     */
    fun saveAtomic(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return runCatching {
            rootDir.mkdirs()
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }

            if (primaryFile.exists() && primaryFile.length() > 0L) {
                if (backupFile.exists()) backupFile.delete()
                primaryFile.copyTo(backupFile, overwrite = true)
            }

            if (primaryFile.exists()) {
                primaryFile.delete()
            }
            val renamed = tempFile.renameTo(primaryFile)
            if (!renamed) {
                tempFile.copyTo(primaryFile, overwrite = true)
                tempFile.delete()
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Recovers the best valid project archive using [loader], quarantining any corrupt file
     * and tripping safe-mode fallback if repeated boot-loop crashes were detected.
     */
    fun recoverProject(
        sessionStatus: CrashSessionStatus,
        loader: (ByteArray) -> Boolean,
    ): RecoveryOutcome {
        if (sessionStatus.safeModeBootLoopGuard) {
            val quarantined = quarantineIfPresent(primaryFile, "bootloop")
            writeCrashCount(0)
            return RecoveryOutcome.SafeModeStarterFallback(
                consecutiveCrashes = sessionStatus.consecutiveCrashes,
                quarantinedFile = quarantined,
            )
        }

        var hadCorrupt = false
        var quarantinedPrimary: File? = null

        if (primaryFile.exists() && primaryFile.length() > 0L) {
            val bytes = runCatching { primaryFile.readBytes() }.getOrNull()
            if (bytes != null && runCatching { loader(bytes) }.getOrDefault(false)) {
                return RecoveryOutcome.RecoveredPrimary(
                    afterUncleanShutdown = sessionStatus.uncleanPreviousShutdown,
                )
            }
            hadCorrupt = true
            quarantinedPrimary = quarantineIfPresent(primaryFile, "corrupt_primary")
        }

        if (backupFile.exists() && backupFile.length() > 0L) {
            val bytes = runCatching { backupFile.readBytes() }.getOrNull()
            if (bytes != null && runCatching { loader(bytes) }.getOrDefault(false)) {
                // Promote healthy backup back to primary so subsequent sessions start clean.
                saveAtomic(bytes)
                return RecoveryOutcome.RecoveredBackup(quarantinedFile = quarantinedPrimary)
            }
            hadCorrupt = true
            quarantineIfPresent(backupFile, "corrupt_backup")
        }

        return RecoveryOutcome.StarterFallback(hadCorruptAutosave = hadCorrupt)
    }

    private fun quarantineIfPresent(file: File, reason: String): File? {
        if (!file.exists()) return null
        return runCatching {
            quarantineDir.mkdirs()
            val target = File(quarantineDir, "${reason}_${clockMs()}.rge")
            file.copyTo(target, overwrite = true)
            file.delete()
            pruneQuarantine()
            target
        }.getOrNull()
    }

    private fun pruneQuarantine() {
        val files = quarantineDir.listFiles()?.sortedBy { it.lastModified() } ?: return
        if (files.size > MAX_QUARANTINED_FILES) {
            files.take(files.size - MAX_QUARANTINED_FILES).forEach { it.delete() }
        }
    }

    private fun readCrashCount(): Int =
        runCatching { crashCountFile.readText().trim().toIntOrNull() ?: 0 }.getOrDefault(0)

    private fun writeCrashCount(count: Int) {
        runCatching {
            rootDir.mkdirs()
            crashCountFile.writeText(count.toString())
        }
    }
}
