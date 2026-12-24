# Maximum full-app R8 obfuscation & shrinking for Meridian.
# Strips SourceFile, LineNumberTable, and LocalVariableTable while keeping only the
# minimum runtime reflection/XML/JNI entry points required for stability.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault
# Disable R8 bytecode optimization and horizontal lambda class merging while keeping
# obfuscation and shrinking active. Prevents ART VerifyError ("expected to be within a
# catch-all for an instruction where a monitor is held") in merged Kotlin Function1 classes
# used by CameraX, SODA, Coroutines, and TalkBack.
-dontoptimize
-repackageclasses p
-renamesourcefileattribute ""
-overloadaggressively
-allowaccessmodification

# Strip Android Log calls so licensing/activation log tags and messages cannot guide reverse engineering.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}

# Preserve Android XML-instantiated Fragment, Preference, and custom View class names and
# constructors only (their internal methods and fields remain obfuscated).
-keep class * extends androidx.fragment.app.Fragment {
    public <init>();
}
-keep class * extends androidx.preference.Preference {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
}
-keep class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
}

# Preserve explicit reflection / native annotations and JNI bridges.
-keep,includedescriptorclasses @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
    @com.google.android.apps.common.proguard.UsedByReflection *;
    @com.google.android.apps.common.proguard.UsedByNative *;
}
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.google.android.accessibility.luamemory.LuaMemory {
    native <methods>;
}
-keep class io.github.aaron_gh.sandfly.ai.SandflyAiEntry {
    public <init>();
}

-keep class * implements android.os.IInterface {
    *;
}
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.google.android.accessibility.gemineye.screenoverview.json.** {
    <fields>;
    <init>(...);
}

# Preserve third-party native / JNI, ML Kit, Firebase Components, CV, and TFLite libraries.
-keep class com.google.android.accessibility.utils.output.NativeAAudioOutput { *; }
-keep class com.google.android.libraries.assistant.soda.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class com.googlecode.tesseract.** { *; }
-keep class com.googlecode.leptonica.** { *; }
-keep class org.opencv.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class com.k2fsa.sherpa.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class com.google.firebase.components.** { *; }
-keep class com.google.firebase.encoders.** { *; }
-keep class com.google.android.datatransport.** { *; }
-keep class com.google.android.gms.internal.mlkit_translate.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_language_id.** { *; }
-keep class com.google.android.gms.internal.mlkit_language_id_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_language_id_bundled.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_face.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_face_bundled.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-keep class com.google.android.gms.vision.** { *; }
-keep class com.google.protobuf.** { *; }
-keep class androidx.camera.** { *; }
-keep class androidx.exifinterface.** { *; }
-keep class com.android.volley.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class com.google.gson.** { *; }
-keep class com.google.android.gms.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class com.google.android.accessibility.talkback.compositor.parsetree.** { *; }

# Keep EndpointCodec.decode obfuscated but callable.
-keepclassmembers,allowobfuscation class io.meridian.licensing.EndpointCodec {
    public static java.lang.String decode(java.lang.String, int);
}

-dontwarn java.lang.invoke.MethodHandleProxies
-dontwarn javax.script.ScriptEngine
-dontwarn javax.script.ScriptEngineManager
-dontwarn ai.onnxruntime.**
-dontwarn com.googlecode.tesseract.**
-dontwarn com.googlecode.leptonica.**
-dontwarn org.opencv.**
-dontwarn org.tensorflow.lite.**
-dontwarn com.k2fsa.sherpa.**
-dontwarn com.google.firebase.**
-dontwarn com.google.android.datatransport.**
-dontwarn com.google.android.gms.internal.mlkit_translate.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn androidx.camera.**
-dontwarn com.google.android.gms.**

# Preserve Meridian plugin host ABI so independently built .mpk plugins stay compatible across
# host app version updates without rebuilding plugins.
# Every non-R class keeps its nested/companion classes ($*) and descriptor class names so R8
# never strips Companion objects or renames return/parameter types in plugin-facing signatures.
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginAppComponentFactory { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginFragmentFactory { *; }
-keep class com.google.android.accessibility.talkback.R$array { public static int *; }
-keep class com.google.android.accessibility.talkback.R$bool { public static int *; }
-keep class com.google.android.accessibility.talkback.R$color { public static int *; }
-keep class com.google.android.accessibility.talkback.R$dimen { public static int *; }
-keep class com.google.android.accessibility.talkback.R$drawable { public static int *; }
-keep class com.google.android.accessibility.talkback.R$id { public static int *; }
-keep class com.google.android.accessibility.talkback.R$integer { public static int *; }
-keep class com.google.android.accessibility.talkback.R$layout { public static int *; }
-keep class com.google.android.accessibility.talkback.R$plurals { public static int *; }
-keep class com.google.android.accessibility.talkback.R$raw { public static int *; }
-keep class com.google.android.accessibility.talkback.R$string { public static int *; }
-keep class com.google.android.accessibility.talkback.R$style { public static int *; }
-keep class com.google.android.accessibility.talkback.R$xml { public static int *; }
-keep,includedescriptorclasses class com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.material.preference.AccessibilitySuitePreference { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.material.preference.AccessibilitySuitePreference$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.ActorState { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.ActorState$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.Feedback { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.Feedback$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.Pipeline { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.Pipeline$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.TalkBackService { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.TalkBackService$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.DirectionNavigationActor$StateReader { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.DirectionNavigationActor$StateReader$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.TextEditActor$State { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.TextEditActor$State$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.KeyboardModule { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.KeyboardModule$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.AssistantHostCallbacks { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.AssistantHostCallbacks$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.AssistantPluginBridge { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.AssistantPluginBridge$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.KeyboardSoundFiles { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.KeyboardSoundFiles$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginManager { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginManager$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.collapse.CollapseScript { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.collapse.CollapseScript$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.collapse.CollapsedItem { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.collapse.CollapsedItem$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.collapse.ItemScan { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.collapse.ItemScan$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.contextmenu.ContextMenu { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.contextmenu.ContextMenu$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.contextmenu.ContextMenuItem { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.contextmenu.ContextMenuItem$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.SandflyDictation { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.SandflyDictation$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.gesture.SubmitText { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.gesture.SubmitText$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.keyboardecho.BrailleKeyboardEchoSettings { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.keyboardecho.BrailleKeyboardEchoSettings$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.menurules.NodeMenu { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.menurules.NodeMenu$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.pause.PauseController { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.pause.PauseController$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.ActionablePreference { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.ActionablePreference$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.PreferenceCustomActions { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.PreferenceCustomActions$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.SearchMatcher { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.SearchMatcher$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LiveRecognitionActivity { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LiveRecognitionActivity$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.selector.SelectorController { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.selector.SelectorController$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginActivityDelegate { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginActivityDelegate$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginDiagnosticsHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginDiagnosticsHost$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginHostBridge { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginHostBridge$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginMenuHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginMenuHost$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyActivity { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyActivity$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyReceiver { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyReceiver$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyService { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyService$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyTranslucentActivity { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginProxyTranslucentActivity$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginReceiverHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginReceiverHost$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginServiceHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginServiceHost$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.RecorderHostBridge { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.RecorderHostBridge$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.VnspeakEngine { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.VnspeakEngine$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginAppHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.MeridianLauncherHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.MeridianSmsHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.MeridianSmsHost$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.MeridianLauncherImportHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.MeridianLauncherRuntime { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.MeridianLauncherRuntimeHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginCommandHost { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginManager { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.appstore.PluginManager$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.soundthemes.LibrarySound { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.soundthemes.LibrarySound$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.soundthemes.SoundLibraryKt { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.soundthemes.SoundLibraryKt$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundChoiceStore { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundChoiceStore$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundChooser { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundChooser$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundFileStore { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundFileStore$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundSlot { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.timer.SoundSlot$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.AccessibilityEventUtils { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.AccessibilityEventUtils$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.AccessibilityNodeInfoUtils { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.AccessibilityNodeInfoUtils$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.AppAccessibilityPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.AppAccessibilityPlugin$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.Performance { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.Performance$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.Role { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.Role$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.SharedPreferencesUtils { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.SharedPreferencesUtils$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.CursorGranularity { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.CursorGranularity$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.ImeEditFeedback { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.ImeEditFeedback$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.TextCursorTracker { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.TextCursorTracker$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.TextEventFilter { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.input.TextEventFilter$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.AudioTrackSpeechCachePlayer { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.AudioTrackSpeechCachePlayer$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.FailoverTextToSpeech { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.FailoverTextToSpeech$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.FeedbackController { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.FeedbackController$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.FeedbackItem { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.FeedbackItem$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechCachePlayer { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechCachePlayer$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechCleanupUtils { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechCleanupUtils$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechController { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechController$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechControllerImpl { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.SpeechControllerImpl$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.VoiceProfiles { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.VoiceProfiles$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.widget.KeyboardSafeEditText { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.widget.KeyboardSafeEditText$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.widget.AccessibleSpinner { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.widget.AccessibleSpinner$* { *; }
-keep,includedescriptorclasses class com.google.android.libraries.accessibility.utils.log.LogUtils { *; }
-keep,includedescriptorclasses class com.google.android.libraries.accessibility.utils.log.LogUtils$* { *; }

# Preserve Kotlin stdlib, AndroidX, and Material APIs used by current and future .mpk plugins.
-keep class kotlin.** { *; }
-keep class androidx.preference.** { *; }
-keep class androidx.fragment.app.Fragment { *; }
-keep class androidx.fragment.app.FragmentActivity { *; }
-keep class androidx.fragment.app.FragmentManager { *; }
-keep class androidx.fragment.app.FragmentTransaction { *; }
-keep class androidx.appcompat.app.AlertDialog { *; }
-keep class androidx.appcompat.app.AlertDialog$* { *; }
-keep class androidx.appcompat.app.AppCompatActivity { *; }
-keep class androidx.core.os.UserManagerCompat { *; }
-keep class androidx.core.content.ContextCompat { *; }
-keep class androidx.core.view.AccessibilityDelegateCompat { *; }
-keep class androidx.core.view.ViewCompat { *; }
-keep class androidx.core.view.accessibility.AccessibilityNodeInfoCompat { *; }
-keep class androidx.core.view.accessibility.AccessibilityNodeInfoCompat$* { *; }
-keep class androidx.core.view.accessibility.AccessibilityNodeProviderCompat { *; }
-keep class androidx.core.view.accessibility.AccessibilityWindowInfoCompat { *; }
-keep class androidx.customview.widget.ExploreByTouchHelper { *; }
-keep class androidx.lifecycle.LifecycleOwner { *; }
-keep class androidx.lifecycle.LiveData { *; }
-keep class androidx.lifecycle.MutableLiveData { *; }
-keep class androidx.lifecycle.Observer { *; }
-keep class androidx.recyclerview.widget.RecyclerView { *; }
-keep class androidx.recyclerview.widget.RecyclerView$* { *; }
-keep class androidx.recyclerview.widget.LinearLayoutManager { *; }
-keep class com.google.android.material.button.MaterialButton { *; }
-keep class com.google.android.material.card.MaterialCardView { *; }
-keep class com.google.android.material.dialog.MaterialAlertDialogBuilder { *; }
-keep class com.google.android.material.progressindicator.LinearProgressIndicator { *; }

-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.LocalLlm { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.LocalLlmEngine { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.LocalLlmCancelledException { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.LocalLlmMemoryException { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.actor.gemini.local.LocalLlmException { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.QrBarcodePlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.imagecaption.OcrRecognizerPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.imagecaption.PaddleTextDetector { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.imagecaption.OcrEngine { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.imagecaption.OcrBreadcrumb { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.imagecaption.TesseractOcr { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.imagecaption.TesseractOcr$TextLine { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.GuidedPhotoPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.PhotoSubject { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.PhotoSubjectKind { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.PhotoBox { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.DocumentAlignmentState { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.translation.OnDeviceTranslation { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.translation.TranslationLanguages { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.CurrencyReaderPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.CurrencyPrediction { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.CurrencyInputLayout { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.CurrencyModelOutput { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.ObjectFinderRecognizer { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.DetectedObject { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.CocoObjectCatalog { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LiveColorPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.ColorSample { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LiveLightPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.ColorNameUtils { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.utils.output.ColorNameUtils$LabColor { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.CurrencyInputLayout$Companion { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.ObjectFinderRecognizer$Companion { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.DocumentLabelPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LivePromptPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryRegion { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryStation { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.ParsedLotteryTicket { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.ParsedLotteryTicket$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryRecognitionOutcome { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryRecognitionOutcome$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryCheckResult { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.recognition.LotteryCheckResult$* { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.OfflineSodaPlugin { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.SodaEngineFiles { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.ZipformerModels$Part { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.SpeechTranscriber { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.ZipformerModels { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.dictation.ZipformerModels$* { *; }
-keep,includedescriptorclasses class vn.nghetruyen.app.audio.localtts.SeaPhonemizer { *; }

-keep,includedescriptorclasses class com.google.android.accessibility.talkback.taskassistant.** { *; }

-keep,includedescriptorclasses class com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker { *; }
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker$* { *; }

# Keep ServerAssetVault and VpsTlsPinning invoked via reflection from meridian-spatial.
-keep,includedescriptorclasses class com.google.android.accessibility.talkback.licensing.ServerAssetVault { *; }
-keep,includedescriptorclasses class io.meridian.licensing.VpsTlsPinning { *; }
