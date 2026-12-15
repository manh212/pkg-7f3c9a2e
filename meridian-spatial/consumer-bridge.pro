-keep class com.aistudio.mediatool.MusicSpatialPlayer {
    public <init>(android.content.Context);
    public static java.lang.String spatialContract();
    public static void initialize(android.content.Context);
    public static void resetSoundstageControls(android.content.Context);
    public static int transportVersion();
    public java.lang.String effectState();
    public java.lang.String effectLayers();
    public java.lang.String effectNote();
    public java.lang.String effectFailure();
    public boolean reloadSoundstage();
}
-keep class com.aistudio.mediatool.MeridianSpatialActivity { *; }
