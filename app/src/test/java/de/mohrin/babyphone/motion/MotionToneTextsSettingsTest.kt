package de.mohrin.babyphone.motion

import de.mohrin.babyphone.R
import de.mohrin.babyphone.parent.AlarmTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

class MotionToneTextsSettingsTest {
    // Tone

    @Test
    fun chimePcm() {
        val pcm = MotionTone.pcm()
        assertEquals(2 * (3 * 150 + 2 * 40) + 500, MotionTone.durationMs())
        val chime = 3 * 3_307 + 2 * 882 // samples per segment at 22.05 kHz
        assertEquals(2 * chime + 11_025, pcm.size)
        assertEquals(0, pcm.first().toInt())
        assertEquals(0, pcm.last().toInt())
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue(peak <= (MotionTone.AMPLITUDE * Short.MAX_VALUE).toInt() + 1)
        assertTrue(peak > (0.3 * Short.MAX_VALUE).toInt())
        assertEquals(chime, MotionTone.pcm(1).size)
        // The pause between the chimes is silent.
        assertTrue((chime until chime + 11_025).all { pcm[it].toInt() == 0 })
        // Not the alarm.
        assertFalse(pcm.contentEquals(AlarmTone.pcm()))
        assertEquals(listOf(784.0, 988.0, 1_175.0), MotionTone.NOTES_HZ)
        // Float form for a float AudioTrack.
        val f = MotionTone.pcmFloat()
        assertEquals(pcm.size, f.size)
        assertTrue(f.all { it in -1f..1f })
    }

    @Test
    fun chimeNotesRiseInPitch() {
        // Zero crossings per note: higher note -> more crossings.
        val pcm = MotionTone.pcm(1)
        val n = 3_307
        val gap = 882
        val crossings = (0 until 3).map { k ->
            val start = k * (n + gap)
            var c = 0
            for (i in start + 1 until start + n / 2) if ((pcm[i - 1] < 0) != (pcm[i] < 0)) c++
            c
        }
        assertTrue("$crossings", crossings[0] < crossings[1] && crossings[1] < crossings[2])
    }

    // Texts

    /** The app's string resources, parsed from the XML (name -> text as the app gets it). */
    private fun strings(dir: String): Map<String, String> {
        val file = listOf(File("src/main/res/$dir/strings.xml"), File("app/src/main/res/$dir/strings.xml")).first { it.exists() }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val list = doc.getElementsByTagName("string")
        val out = HashMap<String, String>()
        for (i in 0 until list.length) {
            val e = list.item(i) as Element
            var v = e.textContent
            if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
            out[e.getAttribute("name")] = v.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
        }
        return out
    }

    private val en by lazy { strings("values") }
    private val de by lazy { strings("values-de") }

    private fun MotionUiText.text(lang: Map<String, String>): String =
        resolve { t, a -> String.format(Locale.ROOT, lang.getValue(t.key), *a) }

    private fun MotionText.text(lang: Map<String, String>): String = ui().text(lang)

    @Test
    fun textsExistInBothLanguages() {
        val placeholder = Regex("%\\d+\\$[sd]")
        for (t in MotionText.entries) {
            val e = en[t.key]
            val d = de[t.key]
            assertNotNull(t.key, e)
            assertNotNull(t.key, d)
            assertFalse(t.key, e!!.isEmpty())
            assertFalse(t.key, d!!.isEmpty())
            assertEquals(t.key, placeholder.findAll(e).map { it.value }.toSet(), placeholder.findAll(d).map { it.value }.toSet())
            // The enum's resource id is the resource of that name.
            assertEquals(t.key, R.string::class.java.getField(t.key).getInt(null), t.res)
        }
        assertEquals(MotionText.entries.size, MotionText.entries.map { it.key }.toSet().size)
        assertEquals("Bewegungsalarm", MotionText.TOGGLE.text(de))
        assertEquals("Bereich wählen…", MotionText.AREA_CHOOSE.text(de))
        assertEquals("Motion alert paused – no picture", MotionText.STATE_PAUSED_NO_PICTURE.text(en))
        // The app's German term for look-back is "Rückblick", also on the banner button.
        assertEquals("Rückblick", MotionText.BANNER_LOOKBACK.text(de))
        // The leading space survives (quoted in the XML).
        assertEquals(" · still moving", MotionText.BANNER_STILL_MOVING.text(en))
    }

    @Test
    fun composedTexts() {
        var s = MotionStatus()
        assertEquals("Motion alert off", MotionTexts.state(s).text(en))
        s = s.copy(enabled = true, phase = MotionPhase.Grace)
        assertEquals("Bewegungsalarm startet…", MotionTexts.state(s).text(de))
        s = s.copy(phase = MotionPhase.Active)
        assertEquals("Motion alert active", MotionTexts.state(s).text(en))
        assertEquals("Sound OK · Motion alert active", MotionTexts.nightStatus(s).text(en))
        s = s.copy(moving = true)
        assertEquals("Bewegung…", MotionTexts.state(s).text(de))
        s = s.copy(phase = MotionPhase.Paused(MotionPauseReason.BACKGROUND))
        assertEquals("Bewegungsalarm pausiert – App im Hintergrund", MotionTexts.state(s).text(de))
        assertEquals("Motion alert paused – picture switched off", MotionTexts.paused(MotionPauseReason.AUDIO_ONLY).text(en))
        assertEquals("Sound OK · Motion alert paused", MotionTexts.nightStatus(s).text(en))

        val utc = TimeZone.getTimeZone("UTC")
        // 2023-11-14 22:13:20 UTC
        val e = MotionEvent(
            id = 1, startMono = 1_000, startWall = 1_700_000_000_000, lastMotionMono = 7_400, endMono = null,
            peakCells = 40, cells = 37, neededCells = 8, chimed = true, repeats = 0,
        )
        assertEquals("Movement detected 22:13:20 · still moving", MotionTexts.banner(e, true, utc).text(en))
        assertEquals("Bewegung erkannt 22:13:20", MotionTexts.banner(e, false, utc).text(de))
        assertEquals("22:13:20 · moving", MotionTexts.eventRow(e, utc).text(en))
        val ended = e.copy(endMono = 12_400)
        assertEquals("22:13:20 · 6 s", MotionTexts.eventRow(ended, utc).text(de))
        assertEquals("Movement detected 22:13:20", MotionTexts.banner(ended, true, utc).text(en))

        assertEquals("45 s", MotionTexts.duration(45_000).text(en))
        assertEquals("12 min", MotionTexts.duration(12 * 60_000L + 5_000).text(en))
        assertEquals("1 h 5 min", MotionTexts.duration(65 * 60_000L).text(de))
        assertEquals(
            "Motion alert was paused for 12 min while the app was in the background",
            MotionTexts.backgroundNotice(12 * 60_000L).text(en),
        )
        assertEquals(
            "Der Bewegungsalarm war 12 min pausiert, während die App im Hintergrund war",
            MotionTexts.backgroundNotice(12 * 60_000L).text(de),
        )
        assertEquals("Hoch", MotionTexts.sensitivity(MotionSensitivity.HIGH).text(de))
        assertEquals("Mitte", MotionAreaPreset.CENTRE.text.text(de))
    }

    // Settings

    @Test
    fun settingsArePerUnit() {
        val map = HashMap<String, String>()
        val store = MotionSettingsStore(read = { map[it] }, write = { k, v -> map[k] = v })
        assertEquals(MotionSettings(), store.get("Nursery"))
        assertFalse(MotionSettings().enabled)
        assertEquals(MotionSensitivity.MEDIUM, MotionSettings().sensitivity)
        assertEquals(MotionArea.WHOLE, MotionSettings().effectiveArea)

        val a = MotionSettings(true, MotionSensitivity.HIGH, MotionArea(0.1, 0.2, 0.5, 0.4))
        store.set("Nursery", a)
        store.set("Phone 2", MotionSettings(enabled = true))
        assertEquals(a, store.get("Nursery"))
        assertEquals(MotionSettings(enabled = true), store.get("Phone 2"))
        assertNotNull(map["parent.motion.Nursery"])
        assertEquals("enabled=1 sens=high area=0.10,0.20,0.50,0.40", a.logValue)

        // JSON shape: area null for the whole picture.
        val json = map.getValue("parent.motion.Phone 2")
        assertTrue(json, json.contains("\"area\":null"))
        assertTrue(json, json.contains("\"sensitivity\":\"medium\""))
        assertTrue(json, json.contains("\"enabled\":true"))
        val withArea = map.getValue("parent.motion.Nursery")
        assertTrue(withArea, withArea.contains("\"x\":0.1"))

        // A whole-picture area is stored as null; tiny areas are clamped.
        assertNull(MotionSettings(area = MotionArea.WHOLE).area)
        assertEquals(0.1, MotionSettings(area = MotionArea(0.5, 0.5, 0.01, 0.5)).area!!.w, 1e-9)

        // Unknown or broken values fall back to the defaults.
        map["parent.motion.X"] = """{"enabled":true,"sensitivity":"extreme","area":null}"""
        assertEquals(MotionSettings(enabled = true), store.get("X"))
        map["parent.motion.Y"] = "nonsense"
        assertEquals(MotionSettings(), store.get("Y"))
        map["parent.motion.Z"] = """{"enabled":"yes","sensitivity":"low","area":{"x":0.1,"y":"a"}}"""
        assertEquals(MotionSettings(false, MotionSensitivity.LOW, null), store.get("Z"))
        assertEquals(MotionSettings(), MotionSettings.fromJson(null))
    }
}
