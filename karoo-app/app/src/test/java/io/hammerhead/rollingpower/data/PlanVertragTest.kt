package io.hammerhead.rollingpower.data

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Prüft [PlanFile] gegen die gemeinsamen Testfälle in `planformat/vertragsfaelle.json`.
 *
 * Der PC-Planer liest dieselbe Datei (`test_vertrag.py`). Weicht eine Seite ab, fällt das hier auf
 * — und nicht erst mit einem halben Plan am Start.
 */
class PlanVertragTest {

    private class Fall(val name: String, val eingabe: String, val erwartet: JSONObject?)

    /** Gradle startet die Tests im Modulordner `karoo-app/app`, Android Studio je nach Version darüber. */
    private fun planformat(datei: String): File {
        var ordner: File? = File("").absoluteFile
        while (ordner != null) {
            val kandidat = File(ordner, "planformat/$datei")
            if (kandidat.isFile) return kandidat
            ordner = ordner.parentFile
        }
        throw AssertionError("planformat/$datei nicht gefunden")
    }

    private fun faelle(): List<Fall> {
        val liste = JSONObject(planformat("vertragsfaelle.json").readText()).getJSONArray("faelle")
        return (0 until liste.length()).map { i ->
            val fall = liste.getJSONObject(i)
            Fall(
                name = fall.getString("name"),
                eingabe = fall.optJSONObject("eingabe")?.toString() ?: fall.getString("eingabeText"),
                erwartet = fall.optJSONObject("erwartet")
            )
        }
    }

    @Test
    fun `alle gemeinsamen Faelle ergeben genau das vereinbarte Ergebnis`() {
        val faelle = faelle()
        assertTrue("Testfälle fehlen", faelle.size >= 15)

        for (fall in faelle) {
            val plan = try {
                PlanFile.fromJson(fall.eingabe)
            } catch (e: PlanFile.PlanFormatException) {
                if (fall.erwartet != null) fail("„${fall.name}“ wurde abgelehnt: ${e.message}")
                continue
            }
            if (fall.erwartet == null) {
                fail("„${fall.name}“ hätte abgelehnt werden müssen")
                return
            }
            val ergebnis = JSONObject(PlanFile.toJson(plan))
            assertTrue(
                "„${fall.name}“\nerwartet: ${fall.erwartet}\nerhalten: $ergebnis",
                fall.erwartet.similar(ergebnis)
            )
        }
    }

    @Test
    fun `der Beispielplan ist gueltig`() {
        val plan = PlanFile.fromJson(planformat("Beispielplan.json").readText())
        assertTrue(plan.settings.segments.isNotEmpty())
        assertTrue(
            io.hammerhead.rollingpower.pacing.SegmentValidator.validate(plan.settings.segments).isEmpty()
        )
    }
}
