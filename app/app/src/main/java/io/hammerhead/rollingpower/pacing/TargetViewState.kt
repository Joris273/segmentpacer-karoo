package io.hammerhead.rollingpower.pacing

/**
 * Immutable Momentaufnahme dessen, was das grafische Ziel-Feld zeigt.
 *
 * Existiert allein, damit [equals] entscheiden kann, ob ein Neuzeichnen überhaupt nötig
 * ist. In v1 wurde der komplette `RemoteViews`-Baum sekündlich und bedingungslos neu
 * inflated und über den Binder in den Karoo-UI-Prozess marshalled — auch wenn sich kein
 * Pixel geändert hatte. Auf einem akkubetriebenen Radcomputer ist das der größte
 * vermeidbare Posten.
 */
data class TargetViewState(
    val backgroundColor: Int,
    val bigText: String,
    val subText: String,
    val infoText: String
)
