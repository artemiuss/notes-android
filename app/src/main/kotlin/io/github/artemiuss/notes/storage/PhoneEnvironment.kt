package io.github.artemiuss.notes.storage

import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.artemiuss.notes.sync.Environment
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class PhoneEnvironment internal constructor(context: Context, private val clock: () -> Long) : Environment {
    constructor(context: Context) : this(context, System::currentTimeMillis)

    private val resolver = context.applicationContext.contentResolver

    override fun now(): Long = clock()

    override fun newId(): String = UUID.randomUUID().toString()

    override fun timeForName(): String = NAME_TIME.format(Instant.ofEpochMilli(now()).atZone(ZoneId.systemDefault()))

    /** The name from the phone settings, which tells two phones of the same model apart, or else the model. */
    override val deviceName: String
        get() = sequenceOf(Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME), Build.MODEL)
            .filterNotNull().map(::cleanDeviceName).firstOrNull { it.isNotEmpty() } ?: "Android"

    private companion object {
        /** Not the locale of the phone: some have their own digits. */
        val NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm", Locale.ROOT)
    }
}

private const val LONGEST_DEVICE_NAME = 30

/** Removes what a file name on Windows or Android cannot contain, and invisible characters. */
private val UNWANTED = Regex("""[\\/:*?"<>|\p{C}\s]+""")

internal fun cleanDeviceName(name: String): String {
    val clean = name.replace(UNWANTED, " ").trim()
    val end = if (clean.length <= LONGEST_DEVICE_NAME) clean.length
    else LONGEST_DEVICE_NAME - (if (clean[LONGEST_DEVICE_NAME - 1].isHighSurrogate()) 1 else 0)
    return clean.take(end).trim()
}
