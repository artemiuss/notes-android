package io.github.artemiuss.notes.updates

/**
 * Downloads and installs a new version after a tap on "Update". The code is in `src/selfUpdate`. Some builds do not have
 * it, and then `src/noSelfUpdate` takes its place, see build.gradle.kts.
 */
interface UpdateInstaller {
    /** Removes what an earlier process has left behind. Must be called when the process starts. */
    fun cleanUp()

    /** Asks GitHub for the latest version again and installs it. Does nothing if an update is running. */
    fun start()
}
