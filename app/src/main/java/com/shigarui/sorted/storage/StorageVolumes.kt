package com.shigarui.sorted.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.core.content.ContextCompat
import com.shigarui.sorted.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** A mounted drive other than the phone's own storage: a USB stick / drive (OTG) or an SD card. */
data class ExternalVolume(
    /** Where Android mounts it, e.g. `/storage/1A2B-3C4D`. */
    val path: String,
    /** Android's name for it ("SanDisk USB drive", "SD card"). */
    val label: String,
    val readOnly: Boolean,
) {
    val isUsb: Boolean get() = label.contains("usb", ignoreCase = true)
}

/** Free and total bytes of a drive. */
data class DriveSpace(val free: Long, val total: Long) {
    /** Under 5% or under 512 MB left: a ROM copy or the drive trash may not fit. */
    val isLow: Boolean get() = total > 0 && (free < 512L * 1024 * 1024 || free * 20 < total)

    /** "12.3 GB free" */
    val freeText: String get() = FilePaths.humanSize(free.coerceAtLeast(0)) + " free"

    /** "12.3 GB free of 59.5 GB" */
    val longText: String get() = "$freeText of ${FilePaths.humanSize(total)}"
}

/**
 * Warning shown when an SD card / USB drive is low on space ([DriveSpace.isLow]) and its `.SortedTrash`
 * either is about to receive items (moving to trash won't free space) or already holds items taking up room.
 */
data class DriveTrashWarning(
    val volume: ExternalVolume,
    val space: DriveSpace,
    val trashBytes: Long = 0L,
) {
    /** Shown in a delete confirmation before moving items into a low-space drive's trash. */
    fun beforeDeleteMessage(): String =
        "Low space on ${volume.label} (${space.freeText}): moving to trash keeps files on the drive for " +
            "${Trash.KEEP_DAYS} days and won't free space. Delete for good to free space now, or empty the trash afterwards."

    /** Shown in the Trash dialog when a low-space drive has items sitting in its trash. */
    fun inTrashMessage(): String =
        "Low space on ${volume.label} (${space.freeText}) — ${FilePaths.humanSize(trashBytes)} in its trash. Empty trash to free space."

    companion object {
        /**
         * Returns a warning when any trashable path in [paths] is on an external drive whose [DriveSpace.isLow] is true.
         * Pure, so it can be unit-tested without Android.
         */
        fun checkBeforeTrash(
            paths: Collection<String>,
            volumes: List<ExternalVolume>,
            spaceOf: (String) -> DriveSpace?,
            canTrash: (String) -> Boolean,
        ): DriveTrashWarning? {
            val trashable = paths.filter(canTrash)
            if (trashable.isEmpty()) return null
            val vol = trashable.firstNotNullOfOrNull { StorageVolumes.volumeOf(it.replace('\\', '/'), volumes) } ?: return null
            val space = spaceOf(vol.path) ?: return null
            return if (space.isLow) DriveTrashWarning(vol, space) else null
        }

        /**
         * Returns one warning per plugged-in external drive that has items in its trash while [DriveSpace.isLow] is true.
         * Pure, so it can be unit-tested without Android.
         */
        fun checkInTrash(
            items: List<Trash.Item>,
            volumes: List<ExternalVolume>,
            spaceOf: (String) -> DriveSpace?,
        ): List<DriveTrashWarning> {
            if (items.isEmpty()) return emptyList()
            return volumes.mapNotNull { vol ->
                val prefix = vol.path.replace('\\', '/').trimEnd('/') + "/"
                val volItems = items.filter { it.trashPath.replace('\\', '/').startsWith(prefix) }
                if (volItems.isEmpty()) return@mapNotNull null
                val space = spaceOf(vol.path) ?: return@mapNotNull null
                if (!space.isLow) return@mapNotNull null
                DriveTrashWarning(vol, space, volItems.sumOf { it.size })
            }
        }
    }
}

/**
 * Lists external drives plugged into the phone and keeps the list fresh as they are plugged in, ejected or pulled
 * out. Sorted reads them as ordinary folders (the "All files access" permission covers every storage volume), so
 * browsing, copying, moving, search and rules all work on them like on phone storage.
 */
object StorageVolumes {
    private val _volumes = MutableStateFlow<List<ExternalVolume>>(emptyList())
    val volumes: StateFlow<List<ExternalVolume>> = _volumes

    /** Called after the list changes (e.g. to move a pane off a drive that was just pulled out). */
    var onChanged: ((List<ExternalVolume>) -> Unit)? = null

    private var registered = false

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        refresh(app)
        if (registered) return
        registered = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                AppLog.i("Volumes", "${intent.action?.substringAfterLast('.')}: ${intent.data?.path}")
                refresh(context.applicationContext)
            }
        }
        // System broadcasts still reach a not-exported receiver.
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun refresh(ctx: Context) {
        val list = runCatching { read(ctx) }.getOrElse {
            AppLog.w("Volumes", "Could not list drives: ${it.message}")
            emptyList()
        }
        if (list != _volumes.value) {
            _volumes.value = list
            onChanged?.invoke(list)
        }
    }

    private fun read(ctx: Context): List<ExternalVolume> {
        val sm = ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        return sm.storageVolumes.mapNotNull { v ->
            if (v.isPrimary) return@mapNotNull null
            val state = v.state
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
            val dir = directoryOf(v) ?: return@mapNotNull null
            ExternalVolume(
                path = dir.absolutePath,
                label = v.getDescription(ctx)?.takeIf { it.isNotBlank() } ?: dir.name,
                readOnly = state == Environment.MEDIA_MOUNTED_READ_ONLY,
            )
        }.distinctBy { it.path }
    }

    private fun directoryOf(v: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) return v.directory
        // Android 10: no public getter; the mount point is /storage/<uuid>.
        val viaReflection = runCatching { v.javaClass.getMethod("getPathFile").invoke(v) as? File }.getOrNull()
        return viaReflection ?: v.uuid?.let { File("/storage/$it") }
    }

    /** Free and total space of the drive at [path], or null if it can't be read (unplugged, not allowed). */
    fun spaceOf(path: String): DriveSpace? {
        val f = File(path)
        val total = f.totalSpace
        return if (total > 0) DriveSpace(f.usableSpace, total) else null
    }

    /** The drive [path] is on, or null for phone storage / anything else. */
    fun volumeOf(path: String, volumes: List<ExternalVolume> = _volumes.value): ExternalVolume? =
        volumes.firstOrNull { path == it.path || path.startsWith(it.path + "/") }

    /**
     * The top folder "Up" stops at for [path]: the drive it is on, else phone storage.
     * Pure, so it can be tested without Android.
     */
    fun rootFor(path: String, phoneRoot: String, volumePaths: List<String>): String {
        val clean = path.trimEnd('/').ifEmpty { "/" }
        return volumePaths.map { it.trimEnd('/') }.firstOrNull { clean == it || clean.startsWith("$it/") } ?: phoneRoot
    }

    /**
     * True when [path] is on an SD card / USB drive that isn't plugged in right now. Double-checked against the
     * file system so a drive Android failed to list but that still reads is never treated as missing.
     */
    fun isGone(path: String): Boolean =
        isOnMissingDrive(path, "/storage/emulated/0", _volumes.value.map { it.path }) && !File(path).exists()

    /** True when [path] is on a drive that is no longer plugged in (so a pane showing it should move away). */
    fun isOnMissingDrive(path: String, phoneRoot: String, volumePaths: List<String>): Boolean {
        val clean = path.trimEnd('/')
        if (clean == phoneRoot.trimEnd('/') || clean.startsWith(phoneRoot.trimEnd('/') + "/")) return false
        if (volumePaths.any { clean == it.trimEnd('/') || clean.startsWith(it.trimEnd('/') + "/") }) return false
        // /storage/<something>/... that isn't the phone or a mounted drive: a drive that was there and is gone.
        return Regex("""^/storage/[^/]+(/.*)?$""").matches(clean) && !clean.startsWith("/storage/emulated") && !clean.startsWith("/storage/self")
    }
}
