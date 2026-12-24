package io.hammerhead.rollingpower.data

/**
 * Macht Kennungen innerhalb einer Liste eindeutig.
 *
 * Segmente und Verpflegungspunkte werden überall über ihre Kennung wiedererkannt. Trägt eine von
 * Hand kopierte Plandatei sie doppelt, galten zwei Gels als eines — das zweite kam nie. Doppelte
 * bekommen `-2`, `-3` … in der Reihenfolge der Datei, geprüft gegen alle bereits vergebenen. Der
 * PC-Planer rechnet genauso (`plan.py`, `_eindeutig`); festgehalten in `planformat`.
 */
class UniqueIds {
    private val taken = HashSet<String>()

    fun next(id: String): String {
        if (taken.add(id)) return id
        var number = 2
        while (!taken.add("$id-$number")) number++
        return "$id-$number"
    }
}
