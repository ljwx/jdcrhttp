package android.system

import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** JVM test replacement for the Android framework file rename call. */
object Os {
    @JvmStatic
    fun rename(oldPath: String, newPath: String) {
        Files.move(
            Paths.get(oldPath),
            Paths.get(newPath),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}
