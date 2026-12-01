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
-keep @androidx.annotation.Keep class * { *; }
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

# Preserve AIDL Binder interfaces, LuaJava JFunction callbacks, Parcelable, Enum, and Gson models.
-keep class * implements android.os.IInterface {
    *;
}
-keepclassmembers class * implements party.iroiro.luajava.JFunction {
    public int __call(party.iroiro.luajava.Lua);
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
-keep class party.iroiro.luajava.** { *; }
-keep class org.luaj.** { *; }
-keep class zxingcpp.** { *; }
-keep class com.google.ai.edge.** { *; }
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
-dontwarn org.luaj.**
-dontwarn party.iroiro.luajava.**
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
-keep class com.google.android.accessibility.talkback.appstore.PluginManager { *; }
-keep class com.google.android.accessibility.talkback.appstore.PluginAppComponentFactory { *; }
-keep class com.google.android.accessibility.talkback.appstore.PluginFragmentFactory { *; }
-keep class com.google.android.accessibility.talkback.appstore.KeyboardModule { *; }
-keep class com.google.android.accessibility.talkback.appstore.KeyboardModule$Actions { *; }
-keep class com.google.android.accessibility.talkback.appstore.KeyboardSoundFiles { *; }
-keep class com.google.android.accessibility.talkback.appstore.KeyboardSoundFiles$* { *; }
-keep class com.google.android.accessibility.talkback.R$string { public static int *; }
-keep class com.google.android.accessibility.talkback.R$raw { public static int *; }
-keep class com.google.android.accessibility.talkback.R$id { public static int *; }
-keep class com.google.android.accessibility.talkback.R$xml { public static int *; }
-keep class com.google.android.accessibility.talkback.R$color { public static int *; }
-keep class com.google.android.accessibility.talkback.R$bool { public static int *; }
-keep class com.google.android.accessibility.talkback.R$integer { public static int *; }
-keep class com.google.android.accessibility.talkback.R$array { public static int *; }
-keep class com.google.android.accessibility.talkback.R$plurals { public static int *; }
-keep class com.google.android.accessibility.talkback.R$dimen { public static int *; }
-keep class com.google.android.accessibility.talkback.R$drawable { public static int *; }
-keep class com.google.android.accessibility.talkback.soundthemes.LibrarySound { *; }
-keep class com.google.android.accessibility.talkback.TalkBackService { *; }
-keep class com.google.android.accessibility.talkback.ActorState { *; }
-keep class com.google.android.accessibility.talkback.Feedback { *; }
-keep class com.google.android.accessibility.talkback.Feedback$* { *; }
-keep class com.google.android.accessibility.talkback.Pipeline { *; }
-keep class com.google.android.accessibility.talkback.Pipeline$* { *; }
-keep class com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader { *; }
-keep class com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader$* { *; }
-keep class com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles { *; }
-keep class com.google.android.accessibility.talkback.contextmenu.ContextMenu { *; }
-keep class com.google.android.accessibility.talkback.contextmenu.ContextMenuItem { *; }
-keep class com.google.android.accessibility.talkback.contextmenu.ContextMenuItem$* { *; }
-keep class com.google.android.accessibility.talkback.dictation.SandflyDictation { *; }
-keep class com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor { *; }
-keep class com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration { *; }
-keep class com.google.android.accessibility.talkback.gesture.SubmitText { *; }
-keep class com.google.android.accessibility.talkback.keyboardecho.BrailleKeyboardEchoSettings { *; }
-keep class com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings { *; }
-keep class com.google.android.accessibility.talkback.menurules.NodeMenu { *; }
-keep class com.google.android.accessibility.talkback.pause.PauseController { *; }
-keep class com.google.android.accessibility.talkback.preference.base.ActionablePreference { *; }
-keep class com.google.android.accessibility.talkback.preference.base.PreferenceCustomActions { *; }
-keep class com.google.android.accessibility.talkback.preference.base.SearchMatcher { *; }
-keep class com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment { *; }
-keep class com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment { *; }
-keep class com.google.android.accessibility.talkback.selector.SelectorController { *; }
-keep class com.google.android.accessibility.talkback.soundthemes.SoundLibraryKt { *; }
-keep class com.google.android.accessibility.talkback.timer.SoundChoiceStore { *; }
-keep class com.google.android.accessibility.talkback.timer.SoundChooser { *; }
-keep class com.google.android.accessibility.talkback.timer.SoundFileStore { *; }
-keep class com.google.android.accessibility.talkback.timer.SoundSlot { *; }
-keep class com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference { *; }
-keep class com.google.android.accessibility.material.preference.AccessibilitySuitePreference { *; }
-keep class com.google.android.accessibility.utils.AccessibilityEventUtils { *; }
-keep class com.google.android.accessibility.utils.AccessibilityNodeInfoUtils { *; }
-keep class com.google.android.accessibility.utils.Performance { *; }
-keep class com.google.android.accessibility.utils.Performance$* { *; }
-keep class com.google.android.accessibility.utils.Role { *; }
-keep class com.google.android.accessibility.utils.SharedPreferencesUtils { *; }
-keep class com.google.android.accessibility.utils.input.CursorGranularity { *; }
-keep class com.google.android.accessibility.utils.input.ImeEditFeedback { *; }
-keep class com.google.android.accessibility.utils.input.TextCursorTracker { *; }
-keep class com.google.android.accessibility.utils.input.TextEventFilter { *; }
-keep class com.google.android.accessibility.utils.input.TextEventFilter$* { *; }
-keep class com.google.android.accessibility.utils.output.AudioTrackSpeechCachePlayer { *; }
-keep class com.google.android.accessibility.utils.output.FeedbackController { *; }
-keep class com.google.android.accessibility.utils.output.FeedbackItem { *; }
-keep class com.google.android.accessibility.utils.output.SpeechCachePlayer { *; }
-keep class com.google.android.accessibility.utils.output.SpeechCachePlayer$* { *; }
-keep class com.google.android.accessibility.utils.output.SpeechCleanupUtils { *; }
-keep class com.google.android.accessibility.utils.output.SpeechController { *; }
-keep class com.google.android.accessibility.utils.output.SpeechController$* { *; }
-keep class com.google.android.accessibility.utils.output.SpeechControllerImpl { *; }
-keep class com.google.android.accessibility.utils.output.VoiceProfiles { *; }
-keep class com.google.android.accessibility.utils.output.VoiceProfiles$* { *; }
-keep class com.google.android.accessibility.utils.widget.KeyboardSafeEditText { *; }
-keep class com.google.android.libraries.accessibility.utils.log.LogUtils { *; }

# Preserve Kotlin stdlib & AndroidX APIs used by dynamically loaded .mpk plugins.
-keep class kotlin.** { *; }
-keep class androidx.preference.** { *; }
-keep class androidx.fragment.app.Fragment { *; }
-keep class androidx.appcompat.app.AlertDialog { *; }
-keep class androidx.appcompat.app.AlertDialog$Builder { *; }
-keep class androidx.core.os.UserManagerCompat { *; }
-keep class androidx.core.content.ContextCompat { *; }
-keep class androidx.core.view.AccessibilityDelegateCompat { *; }
-keep class androidx.core.view.ViewCompat { *; }
-keep class androidx.core.view.accessibility.AccessibilityNodeInfoCompat { *; }
-keep class androidx.core.view.accessibility.AccessibilityNodeProviderCompat { *; }
-keep class androidx.core.view.accessibility.AccessibilityWindowInfoCompat { *; }
-keep class androidx.customview.widget.ExploreByTouchHelper { *; }
-keep class androidx.lifecycle.LifecycleOwner { *; }
-keep class androidx.lifecycle.MutableLiveData { *; }
-keep class androidx.lifecycle.Observer { *; }
