package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.live.FuelCheck
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.FuelSettings
import io.hammerhead.rollingpower.model.PacingMode
import io.hammerhead.rollingpower.model.WPrimeModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Prüft [ProfileFile] und [FuelCheck] gegen `planformat/profilfaelle.json`. Der Windows-Planer liest
 * dieselbe Datei (`test_profil.py`).
 */
class ProfilVertragTest {

    private fun planformat(datei: String): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "planformat/$datei") }
        .firstOrNull { it.isFile } ?: throw AssertionError("planformat/$datei nicht gefunden")

    private val faelle = JSONObject(planformat("profilfaelle.json").readText())

    @Test
    fun `alle gemeinsamen Faelle ergeben genau das vereinbarte Ergebnis`() {
        val liste = faelle.getJSONArray("faelle")
        assertTrue("Testfälle fehlen", liste.length() >= 30)
        for (i in 0 until liste.length()) {
            val fall = liste.getJSONObject(i)
            val name = fall.getString("name")
            val eingabe = fall.optJSONObject("eingabe")?.toString() ?: fall.getString("eingabeText")
            val erwartet = fall.optJSONObject("erwartet")
            val profil = try {
                ProfileFile.fromJson(eingabe, AthleteSettings())
            } catch (e: ProfileFile.InvalidProfile) {
                if (erwartet != null) fail("„$name“ wurde abgelehnt: ${e.message}")
                assertTrue("„$name“ ohne Begründung", !e.message.isNullOrBlank())
                continue
            }
            if (erwartet == null) throw AssertionError("„$name“ hätte abgelehnt werden müssen")
            val ergebnis = JSONObject(ProfileFile.toJson(profil))
            assertTrue("„$name“\nerwartet: $erwartet\nerhalten: $ergebnis", erwartet.similar(ergebnis))
        }
    }

    @Test
    fun `Vorratspruefung rechnet wie der Planer`() {
        val liste = faelle.getJSONArray("vorrat")
        assertTrue(liste.length() >= 10)
        for (i in 0 until liste.length()) {
            val fall = liste.getJSONObject(i)
            val stunden = fall.getDouble("stunden")
            assertEquals("$fall", fall.getDouble("gramm"), FuelCheck.carbs(stunden, fall.getDouble("hoechstens")), 1e-5)
            assertEquals("$fall", fall.getDouble("mlVon"), FuelCheck.fluid(stunden).start, 1e-5)
            assertEquals("$fall", fall.getDouble("mlBis"), FuelCheck.fluid(stunden).endInclusive, 1e-5)
        }
    }

    @Test
    fun `das Beispielprofil ist gueltig`() {
        val profil = ProfileFile.fromJson(planformat("Beispielprofil.json").readText(), AthleteSettings())
        assertEquals(PacingMode.AUTO, profil.mode)
        assertTrue(profil.athlete.isConfigured && profil.fuel.hasSupply)
    }

    @Test
    fun `was nicht in der Datei steht, bleibt wie es war`() {
        val bisher = AthleteSettings(criticalPowerWatts = 200, model = WPrimeModel.BARTRAM, alertsEnabled = false, soundEnabled = false)
        val neu = ProfileFile.fromJson(planformat("Beispielprofil.json").readText(), bisher).athlete
        assertEquals(250, neu.criticalPowerWatts)
        assertEquals(WPrimeModel.BARTRAM, neu.model)
        assertEquals(false, neu.alertsEnabled)
        assertEquals(false, neu.soundEnabled)
    }

    // ------------------------------------------------------------------
    // Vom Profil zur Rechnung
    // ------------------------------------------------------------------

    @Test
    fun `Fehlende Werte bekommen einen sinnvollen Ersatz`() {
        assertNull("ohne CP und FTP keine Rechnung", AthleteSettings(wPrimeJoule = 20_000).liveRider(70.0, indoor = false))

        // Dieselbe Zahl steht im Hinweis nach einer Fahrt: „mit einer CP von … W nicht möglich“.
        assertEquals("nur FTP", 240, AthleteSettings(ftpWatts = 240).usedCpWatts)
        assertEquals("CP geht vor", 260, AthleteSettings(criticalPowerWatts = 260, ftpWatts = 240).usedCpWatts)
        assertEquals("nichts eingetragen", 0, AthleteSettings().usedCpWatts)

        val nurFtp = AthleteSettings(ftpWatts = 240).liveRider(71.5, indoor = false)!!
        assertEquals(240.0, nurFtp.cp, 0.0)
        assertEquals("vorsichtig", 15_000.0, nurFtp.wPrime, 0.0)
        assertEquals("Gewicht aus dem Karoo-Profil", 71.5, nurFtp.riderKg, 0.0)
        assertEquals(1.0, nurFtp.altitude, 0.0)

        val voll = AthleteSettings(criticalPowerWatts = 250, wPrimeJoule = 18_000, ftpWatts = 240, riderKg = 72.0, bikeKg = 9.0)
        val fahrer = voll.liveRider(99.0, indoor = true)!!
        assertEquals("CP geht vor FTP", 250.0, fahrer.cp, 0.0)
        assertEquals("eigenes Gewicht geht vor", 81.0, fahrer.mass, 1e-9)
        assertEquals("drinnen keine Höhe", 0.0, fahrer.altitude, 0.0)

        for (unsinn in listOf(null, 0.0, 12.0, 400.0)) {
            assertEquals(AthleteSettings.DEFAULT_RIDER_KG, AthleteSettings(ftpWatts = 240).liveRider(unsinn, false)!!.riderKg, 0.0)
        }
    }

    @Test
    fun `Vorrat nur, wenn etwas dabei ist und gemeldet werden soll`() {
        val f = FuelSettings(bottles = 1, bottleMl = 500, bottleCarbs = 40, gels = 2, caffeineGels = 1, gelCarbs = 25)
        assertEquals(40 + 75, f.totalCarbs)
        assertEquals(f.totalCarbs.toDouble(), f.supply()!!.totalCarbs, 1e-9)
        assertNull(f.copy(enabled = false).supply())
        assertNull(FuelSettings().supply())
        assertTrue(FuelSettings(caffeineGels = 1).hasSupply)
    }
}
