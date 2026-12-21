# AndroidViewModelFactory reflects the Application constructor. The post-R8
# verifier checks this class by name alongside the manifest entry points.
-keep,allowoptimization class com.lunaplayer.app.LunaViewModel {
    public <init>(android.app.Application);
}

# Jaudiotagger constructs ID3 frame bodies by class name. Android mode avoids
# the desktop artwork implementation; retain reflective tag readers/writers.
-keep class !org.jaudiotagger.test.**,org.jaudiotagger.** { *; }
-dontwarn java.awt.**
-dontwarn javax.imageio.**
