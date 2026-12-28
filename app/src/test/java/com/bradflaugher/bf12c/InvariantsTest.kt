package com.bradflaugher.bf12c

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

import org.junit.Test
import java.io.File

/**
 * Guards the project rules in AGENTS.md that a compiler can't: a pure engine,
 * no permissions, optional touch, no backups, and CI actions pinned to commit SHAs.
 * Unit tests run with the app module as the working directory.
 */
class InvariantsTest {
    private val app = File(".").canonicalFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }
    private val repo = app.parentFile

    @Test fun engineHasNoAndroidImports() {
        val engine = File(app, "src/main/java/com/bradflaugher/bf12c/engine")
        val sources = engine.walk().filter { it.extension == "kt" }.toList()
        assertTrue("engine sources not found in $engine", sources.isNotEmpty())
        for (file in sources) {
            val offending = file.readLines().filter { it.startsWith("import android") || it.startsWith("import androidx") }
            assertTrue("${file.name} imports Android: $offending", offending.isEmpty())
        }
    }

    @Test fun manifestAsksForNothing() {
        val manifest = File(app, "src/main/AndroidManifest.xml").readText()
        assertFalse("no permissions allowed", manifest.contains("<uses-permission"))
        assertTrue("backups must stay off", manifest.contains("android:allowBackup=\"false\""))
    }

    @Test fun noReviewPromptsOrEmail() {
        // By design: rating is a plain menu link (Links.rateApp), never the in-app review
        // API or a prompt, and feedback goes to GitHub, not an inbox.
        val sources = File(app, "src/main").walk().filter { it.extension in setOf("kt", "xml") }.toList()
        val build = File(app, "build.gradle.kts").readText() + File(repo, "gradle/libs.versions.toml").readText()
        assertFalse("no Play review library", build.contains("com.google.android.play"))
        for (file in sources) {
            val text = file.readText()
            assertFalse("${file.name}: no review API", text.contains("ReviewManager") || text.contains("requestReviewFlow"))
            if (file.name != "Links.kt") assertFalse("${file.name}: store links live in Links.kt", text.contains("market://"))
            assertFalse("${file.name}: no email addresses", Regex("""[\w.+-]+@[\w-]+\.[a-z]{2,}""").containsMatchIn(text))
        }
    }

    @Test fun touchscreenIsOptional() {
        // Without this Play treats touch as required and hides the app from
        // keyboard-and-mouse Chromebooks, which drive every key just fine.
        val manifest = File(app, "src/main/AndroidManifest.xml").readText()
        val touch = Regex("""<uses-feature\s+android:name="android.hardware.touchscreen"\s+android:required="false"\s*/>""")
        assertTrue("touchscreen must be declared not required", touch.containsMatchIn(manifest))
    }

    @Test fun backupRulesStayEmpty() {
        val xml = File(app, "src/main/res/xml/data_extraction_rules.xml").readText()
        assertFalse("data_extraction_rules.xml must not include anything", xml.contains("<include"))
        // allowBackup=false stops cloud backup but not device-to-device transfer.
        val transfer = Regex("<device-transfer>(.*?)</device-transfer>", RegexOption.DOT_MATCHES_ALL).find(xml)
        assertTrue(
            "device-to-device transfer must exclude the preferences",
            transfer?.groupValues?.get(1)?.contains("<exclude domain=\"sharedpref\" path=\".\"") == true,
        )
    }

    @Test fun launcherLabel() {
        val strings = File(app, "src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("<string name=\"app_name\">Calculator (bf-12c)</string>"))
    }

    @Test fun workflowActionsArePinnedToShas() {
        val workflows = File(repo, ".github/workflows").listFiles { f -> f.extension == "yml" }.orEmpty()
        assertTrue("no workflows found", workflows.isNotEmpty())
        val uses = Regex("""^\s*(?:-\s*)?uses:\s*(\S+)""")
        for (file in workflows) {
            for (line in file.readLines()) {
                val ref = uses.find(line)?.groupValues?.get(1) ?: continue
                if (ref.startsWith("./")) continue
                assertTrue("${file.name}: $ref is not pinned to a commit SHA", Regex("@[0-9a-f]{40}$").containsMatchIn(ref))
            }
        }
    }

    @Test fun sdkPolicy() {
        val gradle = File(app, "build.gradle.kts").readText()
        fun level(name: String) = Regex("""$name\s*=\s*(\d+)""").find(gradle)?.groupValues?.get(1)?.toInt()
            ?: error("$name not found")
        assertEquals("compileSdk and targetSdk move together", level("compileSdk"), level("targetSdk"))
        assertTrue("minSdk cannot be above targetSdk", level("minSdk") <= level("targetSdk"))

        val checks = File(app, "src/main").walk().filter { it.extension == "kt" }
            .filter { it.readText().contains("SDK_INT") }.map { it.name }.toList()
        assertTrue("no Build.VERSION.SDK_INT checks: $checks", checks.isEmpty())
    }

    @Test fun cursorSlotUsesBlankMonospaceNbsp() {
        val displayPanel = File(app, "src/main/java/com/bradflaugher/bf12c/ui/DisplayPanel.kt").readText()
        assertTrue(
            "CURSOR_SLOT must be NBSP (\\u00A0) so no ghost digit renders under the blinking cursor",
            displayPanel.contains("""private const val CURSOR_SLOT = "\u00A0""""),
        )

        // Verify vt323.ttf maps U+00A0 to an empty glyph with the exact same advance width as '0'.
        val font = File(app, "src/main/res/font/vt323.ttf").readBytes()
        fun u16(off: Int) = ((font[off].toInt() and 0xFF) shl 8) or (font[off + 1].toInt() and 0xFF)
        fun s16(off: Int) = u16(off).toShort().toInt()
        fun u32(off: Int) = ((font[off].toInt() and 0xFF) shl 24) or
            ((font[off + 1].toInt() and 0xFF) shl 16) or
            ((font[off + 2].toInt() and 0xFF) shl 8) or
            (font[off + 3].toInt() and 0xFF)

        val tables = (0 until u16(4)).associate { i ->
            val off = 12 + i * 16
            String(font, off, 4, Charsets.US_ASCII) to u32(off + 8)
        }
        val numHMetrics = u16(tables.getValue("hhea") + 34)
        val hmtx = tables.getValue("hmtx")
        fun advance(gid: Int) = u16(hmtx + gid.coerceAtMost(numHMetrics - 1) * 4)

        val cmap = tables.getValue("cmap")
        val fmt4 = (0 until u16(cmap + 2)).firstNotNullOf { i ->
            val rec = cmap + 4 + i * 8
            val sub = cmap + u32(rec + 4)
            if (u16(sub) == 4) sub else null
        }
        val segCount = u16(fmt4 + 6) / 2
        val endBase = fmt4 + 14
        val startBase = endBase + segCount * 2 + 2
        val deltaBase = startBase + segCount * 2
        val roBase = deltaBase + segCount * 2
        fun glyphId(cp: Int): Int {
            for (i in 0 until segCount) {
                val start = u16(startBase + i * 2)
                val end = u16(endBase + i * 2)
                if (cp in start..end) {
                    val ro = u16(roBase + i * 2)
                    return if (ro == 0) (cp + s16(deltaBase + i * 2)) and 0xFFFF
                    else {
                        val g = u16(roBase + i * 2 + ro + (cp - start) * 2)
                        if (g == 0) 0 else (g + s16(deltaBase + i * 2)) and 0xFFFF
                    }
                }
            }
            return 0
        }

        val zeroGid = glyphId('0'.code)
        val nbspGid = glyphId(0x00A0)
        assertTrue("vt323.ttf must define NBSP", nbspGid != 0)
        assertEquals("NBSP must match '0' advance width", advance(zeroGid), advance(nbspGid))

        val locFmt = s16(tables.getValue("head") + 50)
        val loca = tables.getValue("loca")
        fun glyfLen(gid: Int) = if (locFmt == 0) (u16(loca + (gid + 1) * 2) - u16(loca + gid * 2)) * 2
        else u32(loca + (gid + 1) * 4) - u32(loca + gid * 4)
        assertEquals("NBSP glyph must have zero outline bytes", 0, glyfLen(nbspGid))
    }
}
