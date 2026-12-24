# ProGuard/R8-Regeln für SegmentPacer.
# Hinweis: isMinifyEnabled ist bewusst false (siehe app/build.gradle.kts), weil karoo-ext
# seine Modelle über kotlinx.serialization serialisiert. Diese Datei existiert als sauberer
# Platzhalter, falls Minification künftig gezielt mit Geräte-Tests aktiviert wird.

-keepattributes *Annotation*, InnerClasses
-keep class io.hammerhead.karooext.** { *; }
-keep class io.hammerhead.rollingpower.model.** { *; }
