package app.nlg

import java.io.File

/*
 * Rules for what other apps and the lock screen may hand to NLG. Pure functions, so that JVM tests cover them.
 */

/**
 * Lock screen camera: the session start [saved] before a configuration change is taken over only from the same process
 * ([savedProc] equals [nowProc]) and never later than [now]; otherwise the session starts [now]. So no older photos
 * become visible after a process restart.
 */
internal fun restoreSince(saved: Long?, savedProc: Long?, nowProc: Long, now: Long): Long =
    if (savedProc == nowProc && saved != null && saved in 1..now) saved else now

/** The activity is exported: [path] (EXTRA_DNG) is accepted only if the file is in the captures folder [shotsDir]. */
internal fun acceptedDng(path: String?, shotsDir: File): String? {
    val dir = shotsDir.canonicalPath + File.separator
    return path?.takeIf { runCatching { File(it).canonicalPath.startsWith(dir) }.getOrDefault(false) }
}

/**
 * Shared or opened images: only content URIs of other apps. No file:// URIs and nothing from NLG's own provider
 * ([ownAuthority]), otherwise another app could make NLG copy NLG's private files into a new capture.
 */
internal fun acceptSharedUri(scheme: String?, authority: String?, ownAuthority: String): Boolean =
    scheme.equals("content", ignoreCase = true) && authority != null && !authority.equals(ownAuthority, ignoreCase = true)
