package com.armsx2

import com.armsx2.runtime.MainActivityRuntime
import kr.co.iefriends.pcsx2.NativeApp
import java.io.File

/**
 * Cheats of the running game, for the second-screen cheat list (AYN Thor fork).
 *
 * The patch manager can already switch cheats, but only from the pause menu, so turning one on
 * meant leaving the game. This gives the bottom screen the same switch while the game keeps
 * running. It follows the patch manager's own rules (PatchManagerViewModel.toggleLocalCheat):
 *
 *  - the cheat's `patch=` lines are commented or uncommented in the .pnach, so the choice is
 *    kept on disk;
 *  - the file's names are pushed to the [Cheats]/[Patches] Enable list, because the core only
 *    applies a LABELLED group whose name is on that list;
 *  - the core is asked to reload its patches.
 *
 * Only files that belong to the running game are listed, matched the way the core looks them up
 * (`<SERIAL>_<CRC>*.pnach` or `<CRC>*.pnach`).
 *
 * Call everything here off the main thread: it reads files and, for the CRC, the VM.
 */
object ThorCheats {

    data class Item(val file: File, val cheat: PatchRepo.LocalCheat) {
        val name: String get() = cheat.name
        val enabled: Boolean get() = cheat.enabled
    }

    private val SERIAL_RE = Regex("^[A-Z]{4}-\\d{5}$")

    private fun serial(): String? =
        (com.armsx2.ui.InGameOverlay.currentSerial.value
            ?: runCatching { NativeApp.getGameSerial() }.getOrNull())
            ?.trim()?.uppercase()?.takeIf { SERIAL_RE.matches(it) }

    private fun crc(): String? =
        runCatching { NativeApp.getGameCRC() }.getOrNull()
            ?.takeIf { it.length == 8 && it != "00000000" }?.uppercase()

    private fun directories(): List<File> {
        val activity = MainActivityRuntime.instance ?: return emptyList()
        val root = File(MainActivityRuntime.assetCopyRoot(activity))
        return listOf(File(root, "cheats"), File(root, "patches"), File(root, "cheats_ws"))
    }

    /** The running game's .pnach files, cheats folder first. Empty with no game running. */
    fun files(): List<File> {
        val serial = serial()
        val crc = crc()
        if (serial == null && crc == null) return emptyList()
        return directories().flatMap { dir ->
            if (!dir.isDirectory) emptyList()
            else dir.walkTopDown().filter { it.isFile && it.extension.equals("pnach", true) }.toList()
        }.filter { f ->
            val n = f.nameWithoutExtension.uppercase()
            (serial != null && n.startsWith("${serial}_")) || (crc != null && n.startsWith(crc))
        }.distinctBy { it.absolutePath }
    }

    /**
     * Every labelled cheat of the running game.
     *
     * Only the cheats folder is listed by default: widescreen and fix patches have their own
     * settings, and switching them here as well would give two controls that can disagree.
     */
    fun load(includePatches: Boolean = false): List<Item> =
        files()
            .filter { includePatches || it.parentFile?.name == "cheats" }
            .flatMap { file ->
                runCatching {
                    PatchRepo.parseInstalled(normalised(file), file.parentFile?.name ?: "cheats").second
                }.getOrDefault(emptyList())
                    .filter { it.name.isNotBlank() && it.name != "Unlabelled" }
                    .map { Item(file, it) }
            }

    /**
     * Switch one cheat on or off. Returns the cheat as it now is on disk, or null when the file
     * could not be updated (its block was not found, usually because it was edited meanwhile).
     */
    fun set(item: Item, enable: Boolean): Item? {
        val file = item.file
        val text = runCatching { normalised(file) }.getOrNull() ?: return null
        // Re-read the block from disk rather than trusting the caller's copy, so two quick taps,
        // or an edit in the patch manager in between, cannot write a stale body back.
        val source = file.parentFile?.name ?: "cheats"
        val current = PatchRepo.parseInstalled(text, source).second
            .firstOrNull { it.name == item.name } ?: return null
        val newBody = setBodyEnabled(current.body, enable)
        if (newBody != current.body) {
            val updated = text.replaceFirst(current.body, newBody)
            if (updated == text) return null
            runCatching { file.writeText(updated) }.getOrElse { return null }
        }
        // Always push the Enable list, even when the body did not change: community files ship
        // with active patch= lines, so "enable" leaves the body as it is, and the list is what
        // actually arms a labelled group (see toggleLocalCheat).
        pushEnableList(file)
        if (MainActivityRuntime.nativeReady.value) runCatching { NativeApp.reloadPatches() }
        return item.copy(cheat = current.copy(enabled = enable, body = newBody))
    }

    /** Result of [toPnachLines]: the converted lines, or the first line that could not be read. */
    data class Converted(val lines: List<String>, val badLine: String?)

    private val RAW_RE = Regex("^([0-9A-Fa-f]{8})[\\s:,-]+([0-9A-Fa-f]{8})$")

    /**
     * Turn typed or pasted codes into pnach `patch=` lines.
     *
     * Accepts unencrypted RAW codes as found on most cheat sites (`2012A4C0 000003E7`, one code
     * per line) and lines that are already `patch=...`. Blank lines and `//` comments are
     * skipped. Encrypted CodeBreaker / Action Replay MAX codes look the same as RAW ones and
     * cannot be told apart here; they convert but do nothing useful in game.
     */
    fun toPnachLines(codes: String): Converted {
        val out = mutableListOf<String>()
        for (raw in codes.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("//")) continue
            if (PatchRepo.isPatchCommand(line)) { out += line.trimStart('/').trim(); continue }
            val m = RAW_RE.matchEntire(line) ?: return Converted(out, line)
            out += "patch=1,EE,${m.groupValues[1].uppercase()},extended,${m.groupValues[2].uppercase()}"
        }
        return Converted(out, null)
    }

    /** The parser builds bodies from LF lines, so a CRLF file would never match verbatim. */
    private fun normalised(file: File): String =
        file.readText().replace("\r\n", "\n").replace("\r", "\n")

    /** Same rewrite as the patch manager: comment out to disable, uncomment to enable. */
    private fun setBodyEnabled(body: String, enable: Boolean): String =
        body.lines().joinToString("\n") { line ->
            if (!PatchRepo.isPatchCommand(line)) return@joinToString line
            val lead = line.takeWhile { it == ' ' || it == '\t' }
            val bare = line.substring(lead.length).trimStart('/').trimStart()
            if (enable) lead + bare else "$lead//$bare"
        }

    /** Mirror this file's on-disk state into the core's Enable list. Only this file's names are
     *  dropped and re-added, so other games' cheats are left alone. */
    private fun pushEnableList(file: File) {
        if (!MainActivityRuntime.nativeReady.value) return
        val cheatsSection = file.parentFile?.name == "cheats"
        val parsed = runCatching {
            PatchRepo.parseInstalled(normalised(file), file.parentFile?.name ?: "cheats").second
        }.getOrDefault(emptyList())
        val all = parsed.mapNotNull { it.name.takeIf(String::isNotBlank) }.distinct().toTypedArray()
        if (all.isEmpty()) return
        val enabled = parsed.filter { it.enabled }
            .mapNotNull { it.name.takeIf(String::isNotBlank) }.distinct().toTypedArray()
        runCatching { NativeApp.setEnabledPatches(cheatsSection, all, enabled, serial()) }
    }
}
