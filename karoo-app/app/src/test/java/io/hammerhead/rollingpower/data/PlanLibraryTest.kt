package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.PacingSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlanLibraryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dir: File by lazy { File(tmp.root, "plans") }
    private val library by lazy { PlanLibrary { dir } }

    private fun plan(
        id: String = "p1",
        name: String = "Radmarathon",
        watts: Int = 200,
        savedAt: Long = 1_000L
    ) = Plan(
        id = id,
        name = name,
        savedAtMillis = savedAt,
        settings = AppSettings(
            segments = listOf(PacingSegment(id = "s1", startKm = 0.0, endKm = 12.35, targetWatts = watts))
        )
    )

    // ------------------------------------------------------------------
    // Zurückschreiben
    // ------------------------------------------------------------------

    @Test
    fun `writeBack uebernimmt die Einstellungen und behaelt Id und Namen`() {
        // Genau der gemeldete Fall: Am Karoo bearbeitet, das Tool zeigte den alten Stand.
        library.save(plan())
        val changed = plan(watts = 260).settings

        val updated = library.writeBack("p1", changed, nowMillis = 5_000L)

        assertNotNull(updated)
        val reloaded = library.find("p1")!!
        assertEquals("Radmarathon", reloaded.name)
        assertEquals(260, reloaded.settings.segments.single().targetWatts)
        assertEquals(5_000L, reloaded.savedAtMillis)
        // Die Segmentgrenze bleibt exakt — kein Rundungsverlust beim Zurückschreiben.
        assertEquals(12.35, reloaded.settings.segments.single().endKm, 0.0)
    }

    @Test
    fun `writeBack auf geloeschten Plan legt nichts neu an`() {
        // Übers Tool gelöscht, am Karoo danach gespeichert: Der Plan darf nicht still
        // wieder auftauchen.
        library.save(plan())
        library.delete(library.list().single())

        assertNull(library.writeBack("p1", plan(watts = 300).settings, nowMillis = 5_000L))
        assertTrue(library.list().isEmpty())
    }

    @Test
    fun `writeBack erzeugt keine zweite Datei`() {
        library.save(plan())
        library.writeBack("p1", plan(watts = 250).settings, nowMillis = 2_000L)
        library.writeBack("p1", plan(watts = 260).settings, nowMillis = 3_000L)
        assertEquals(1, library.list().size)
        assertFalse(File(dir, "p1.tmp").exists())
    }

    // ------------------------------------------------------------------
    // Umbenennen
    // ------------------------------------------------------------------

    @Test
    fun `rename behaelt Id und Dateiname`() {
        val file = library.save(plan())

        val renamed = library.rename("p1", "  Ötztaler 2027 ", nowMillis = 7_000L)

        assertEquals("Ötztaler 2027", renamed!!.name)
        val entry = library.list().single()
        assertEquals(file.name, entry.file.name)
        assertEquals("p1", entry.plan!!.id)
        assertEquals("Ötztaler 2027", entry.plan!!.name)
        // Inhalt bleibt unangetastet.
        assertEquals(200, entry.plan!!.settings.segments.single().targetWatts)
    }

    @Test
    fun `rename eines unbekannten Plans liefert null`() {
        assertNull(library.rename("gibtsnicht", "X", nowMillis = 1L))
    }

    @Test
    fun `Namenspruefung ignoriert Gross- und Kleinschreibung und den eigenen Plan`() {
        library.save(plan(id = "p1", name = "Radmarathon"))
        library.save(plan(id = "p2", name = "Training"))

        assertTrue(library.isNameTaken("radmarathon"))
        assertTrue(library.isNameTaken(" Training "))
        assertFalse(library.isNameTaken("Neu"))
        // Beim Umbenennen darf der Plan seinen eigenen Namen behalten.
        assertFalse(library.isNameTaken("Radmarathon", exceptId = "p1"))
        assertTrue(library.isNameTaken("Training", exceptId = "p1"))
    }

    // ------------------------------------------------------------------
    // Liste
    // ------------------------------------------------------------------

    @Test
    fun `defekte Datei bleibt sichtbar und stoert find nicht`() {
        library.save(plan())
        dir.mkdirs()
        File(dir, "kaputt.json").writeText("{ kein json")

        val entries = library.list()
        assertEquals(2, entries.size)
        assertNotNull(entries.single { it.plan == null }.error)
        assertEquals("Radmarathon", library.find("p1")!!.name)
    }

    @Test
    fun `Liste ist nach Speicherzeit sortiert, neueste zuerst`() {
        library.save(plan(id = "alt", name = "Alt", savedAt = 1_000L))
        library.save(plan(id = "neu", name = "Neu", savedAt = 9_000L))
        assertEquals(listOf("Neu", "Alt"), library.list().map { it.plan!!.name })
    }

    @Test
    fun `ohne Plan gibt es keine erfundenen Zielwatt`() {
        assertTrue(AppSettings().segments.isEmpty())
        library.save(Plan(id = "leer", name = "Leer", savedAtMillis = 1L, settings = AppSettings()))
        assertTrue(library.find("leer")!!.settings.segments.isEmpty())
    }

    @Test
    fun `find findet Plan direkt per Dateiname und per Fallback bei umbenannter Datei`() {
        library.save(plan(id = "p-direct", name = "Direkt"))
        assertEquals("Direkt", library.find("p-direct")!!.name)

        // Manuell umbenannte Datei mit abweichendem Dateinamen: Fallback muss sie dennoch finden.
        val customFile = File(dir, "manuell_umbenannt.json")
        customFile.writeText(PlanFile.toJson(plan(id = "p-custom", name = "Umbenannt")))
        assertEquals("Umbenannt", library.find("p-custom")!!.name)
    }
}
