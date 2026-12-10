# kotlinx.serialization: modele z adnotacją @Serializable mają generowane serializery
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class pl.notatki.android.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
