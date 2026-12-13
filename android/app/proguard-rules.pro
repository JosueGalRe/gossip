# JNA reads @Structure.FieldOrder from the class itself, plus public fields, constructors and callbacks.
-keep class com.sun.jna.** { *; }
-keep class uniffi.gossip_ffi.* extends com.sun.jna.* { public *; }
-dontwarn java.awt.*

# Screen mirroring starts this entry point from app_process and reflects into Shizuku.
-keep,allowoptimization class io.github.josuegalre.mando.features.screenmirror.ShellRelay {
    public static void main(java.lang.String[]);
}
-keepclassmembers class rikka.shizuku.Shizuku {
    private static *** newProcess(java.lang.String[], java.lang.String[], java.lang.String);
}
