-keep class com.aistudio.mediatool.MusicSpatialPlayer {
    public <init>(android.content.Context);
    public static java.lang.String spatialContract();
    public static java.lang.String importMusicAsset(android.content.Context,java.lang.String,boolean);
    public static void initialize(android.content.Context);
    public static void resetSoundstageControls(android.content.Context);
    public static int transportVersion();
    public static int settingsVersion();
    public static boolean roomNeedsSpeaker(android.content.Context);
    public java.lang.String effectState();
    public java.lang.String effectLayers();
    public java.lang.String effectNote();
    public java.lang.String effectFailure();
    public boolean reloadSoundstage();
}
-keep class com.aistudio.mediatool.MeridianSpatialActivity { *; }
-keep class com.google.android.libraries.accessibility.utils.log.LogUtils {
    public static boolean isEnabled();
    public static void log(java.lang.String, int, java.lang.Throwable, java.lang.String, java.lang.Object[]);
}
