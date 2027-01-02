/*
 * Copyright (C) 2012 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback;

import static android.accessibilityservice.AccessibilityServiceInfo.FLAG_SERVICE_HANDLES_DOUBLE_TAP;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.CACHE;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.RENEW_ENSURE_FOCUS;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.RESTORE_ON_NEXT_WINDOW;
import static com.google.android.accessibility.talkback.Feedback.PassThroughMode.Action.DISABLE_PASSTHROUGH;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.INVALIDATE_FREQUENT_CONTENT_CHANGE_CACHE;
import static com.google.android.accessibility.talkback.TalkBackExitController.TalkBackMistriggeringRecoveryType.TYPE_ACCESSIBILITY_SHORTCUT;
import static com.google.android.accessibility.talkback.TalkBackExitController.TalkBackMistriggeringRecoveryType.TYPE_TALKBACK_EXIT_BANNER;
import static com.google.android.accessibility.talkback.TalkBackExitController.TalkBackMistriggeringRecoveryType.TYPE_TALKBACK_EXIT_WATERMARK;
import static com.google.android.accessibility.talkback.TalkBackServiceDumpHelperKt.getConditionDefault;
import static com.google.android.accessibility.talkback.TalkBackServiceDumpHelperKt.getConditionDefaultVerboseOnly;
import static com.google.android.accessibility.talkback.TalkBackServiceDumpHelperKt.getConditionGivenArgs;
import static com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DESC_ORDER_NAME_ROLE_STATE_POSITION;
import static com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DESC_ORDER_NAME_STATE_ROLE_POSITION;
import static com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DESC_ORDER_ROLE_STATE_NAME_POSITION;
import static com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DESC_ORDER_STATE_ROLE_NAME_POSITION;
import static com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DESC_ORDER_ROLE_NAME_STATE_POSITION;
import static com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DESC_ORDER_STATE_NAME_ROLE_POSITION;
import static com.google.android.accessibility.talkback.dynamicfeature.ModuleDownloadPrompter.Requester.ONBOARDING;
import static com.google.android.accessibility.talkback.imagecaption.ImageCaptionUtils.CaptionType.ICON_LABEL;
import static com.google.android.accessibility.talkback.imagecaption.ImageCaptionUtils.CaptionType.IMAGE_DESCRIPTION;
import static com.google.android.accessibility.talkback.ipc.IpcService.EXTRA_IS_ANY_GESTURE_CHANGED;
import static com.google.android.accessibility.talkback.ipc.IpcService.EXTRA_IS_ICON_DETECTION_UNAVAILABLE;
import static com.google.android.accessibility.talkback.ipc.IpcService.EXTRA_IS_IMAGE_DESCRIPTION_UNAVAILABLE;
import static com.google.android.accessibility.talkback.logging.EventLatencyLogger.EVENTS_TO_LOG_ATTRIBUTES;
import static com.google.android.accessibility.talkback.permission.PermissionRequestActivity.PERMISSIONS;
import static com.google.android.accessibility.talkback.speech.SpeechCacheController.DEFAULT_CACHE_SUPPORT_TTS_ENGINE;
import static com.google.android.accessibility.talkback.speech.SpeechCacheController.DEFAULT_MAX_CACHED_WINDOWS_SIZE;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId.PAGE_ID_FINISHED;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId.PAGE_ID_UNKNOWN;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId.PAGE_ID_UPDATE_WELCOME;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId.PAGE_ID_WELCOME_TO_TALKBACK;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.UNKNOWN_PAGE_INDEX;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.output.SpeechControllerImpl.CAPITAL_LETTERS_TYPE_SPEAK_CAP;
import static java.util.Arrays.stream;
import static java.util.stream.Collectors.toCollection;

import android.Manifest.permission;
import android.accessibilityservice.AccessibilityGestureEvent;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.FingerprintGestureController;
import android.accessibilityservice.FingerprintGestureController.FingerprintGestureCallback;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;
import android.content.res.Resources;
import android.media.AudioManager;
import android.os.Build;
import android.os.Build.VERSION;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.text.TextUtils;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import androidx.core.os.UserManagerCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration;
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker;
import com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge;
import com.google.android.accessibility.talkback.appstore.LyricsSessionHost;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.material.flags.MaterialFlags;
import com.google.android.accessibility.talkback.sandflyai.SandflyAi;
import com.google.android.accessibility.talkback.Feedback.DeviceInfo.Action;
import com.google.android.accessibility.talkback.PrimesController.TimerAction;
import com.google.android.accessibility.talkback.TalkBackExitController.TrainingState;
import com.google.android.accessibility.talkback.actor.AutoScrollActor;
import com.google.android.accessibility.talkback.backup.SettingsProfiles;
import com.google.android.accessibility.talkback.actor.DimScreenActor;
import com.google.android.accessibility.talkback.actor.DimScreenActor.DimScreenNotifier;
import com.google.android.accessibility.talkback.actor.DirectionNavigationActor;
import com.google.android.accessibility.talkback.actor.FocusActor;
import com.google.android.accessibility.talkback.actor.FocusActorForScreenStateChange;
import com.google.android.accessibility.talkback.actor.FocusActorForTapAndTouchExploration;
import com.google.android.accessibility.talkback.actor.FullScreenReadActor;
import com.google.android.accessibility.talkback.actor.GestureReporter;
import com.google.android.accessibility.talkback.actor.ImageCaptioner;
import com.google.android.accessibility.talkback.actor.KeyboardActor;
import com.google.android.accessibility.talkback.actor.LanguageActor;
import com.google.android.accessibility.talkback.actor.NodeActionPerformer;
import com.google.android.accessibility.talkback.actor.NumberAdjustor;
import com.google.android.accessibility.talkback.actor.PassThroughModeActor;
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor;
import com.google.android.accessibility.talkback.actor.SystemActionPerformer;
import com.google.android.accessibility.talkback.actor.TalkBackUIActor;
import com.google.android.accessibility.talkback.actor.TextEditActor;
import com.google.android.accessibility.talkback.actor.TypoNavigator;
import com.google.android.accessibility.talkback.actor.VolumeAdjustor;
import com.google.android.accessibility.talkback.actor.gemini.AiCoreEndpoint;
import com.google.android.accessibility.talkback.actor.gemini.ArateaEndpoint;
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor;
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration;
import com.google.android.accessibility.talkback.actor.gemini.GeminiFunctionUtils;
import com.google.android.accessibility.talkback.actor.gemini.GeminiRestEndpoint;
import com.google.android.accessibility.talkback.actor.gemini.LocalGemmaRequestPerformer;
import com.google.android.accessibility.talkback.actor.search.UniversalSearchActor;
import com.google.android.accessibility.talkback.actor.search.UniversalSearchManager;
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandActor;
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandProcessor;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.PeriodicDataProvider;
import com.google.android.accessibility.talkback.audio.AudioDeviceRouter;
import com.google.android.accessibility.talkback.collapse.MenuAutomation;
import com.google.android.accessibility.talkback.compositor.Compositor;
import com.google.android.accessibility.talkback.compositor.ClickFeedback;
import com.google.android.accessibility.talkback.compositor.CompositorUtils;
import com.google.android.accessibility.talkback.compositor.EarlyFocusSpeech;
import com.google.android.accessibility.talkback.compositor.EventFilter;
import com.google.android.accessibility.talkback.compositor.GlobalVariables;
import com.google.android.accessibility.talkback.compositor.PreparedFocusSpeech;
import com.google.android.accessibility.talkback.compositor.ProgressBarAnnouncer;
import com.google.android.accessibility.talkback.compositor.UsageHintMode;
import com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor.DescriptionOrder;
import com.google.android.accessibility.talkback.compositor.rule.EventTypeViewLongClickedFeedbackRule;
import com.google.android.accessibility.talkback.contextmenu.ListMenuManager;
import com.google.android.accessibility.talkback.controller.TelevisionNavigationController;
import com.google.android.accessibility.talkback.controlsounds.ControlSoundsSettings;
import com.google.android.accessibility.talkback.directtouch.DirectTouchController;
import com.google.android.accessibility.talkback.directtouch.DirectTouchSettings;
import com.google.android.accessibility.talkback.eventprocessor.AccessibilityEventProcessor;
import com.google.android.accessibility.talkback.eventprocessor.AccessibilityEventProcessor.TalkBackListener;
import com.google.android.accessibility.talkback.eventprocessor.PhoneticLetterMode;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorEmojiTraversal;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorEventQueue;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorMagnification;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorPhoneticLetters;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorVolumeStream;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorVolumeStream.TouchInteractingIndicator;
import com.google.android.accessibility.talkback.feedbackpolicy.ScreenFeedbackManager;
import com.google.android.accessibility.talkback.feedbackpolicy.WindowNamesSetting;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.flags.Flags;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.FocusFeedbackMapper;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForLogicalNavigation;
import com.google.android.accessibility.talkback.focusmanagement.ScrollAhead;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForScreenStateChange;
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration;
import com.google.android.accessibility.talkback.focusmanagement.FocusTextInsideItems;
import com.google.android.accessibility.talkback.focusmanagement.SingleTapTypingController;
import com.google.android.accessibility.talkback.focusmanagement.TikTokFeedSpeech;
import com.google.android.accessibility.talkback.focusmanagement.HomeScreenPages;
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache;
import com.google.android.accessibility.talkback.focusmanagement.AsyncTraversalOrder;
import com.google.android.accessibility.talkback.eventprocessor.BackgroundEventGate;
import com.google.android.accessibility.talkback.eventprocessor.EventProcessingStats;
import com.google.android.accessibility.talkback.compositor.roledescription.RoleDescriptionExtractor;
import com.google.android.accessibility.talkback.focusmanagement.WindowNodePrefetcher;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.TouchExplorationInterpreter;
import com.google.android.accessibility.talkback.focusmanagement.record.AccessibilityFocusActionHistory;
import com.google.android.accessibility.talkback.gesture.BackTapCommands;
import com.google.android.accessibility.talkback.gesture.EditBoxDoubleTap;
import com.google.android.accessibility.talkback.gesture.GestureController;
import com.google.android.accessibility.talkback.gesture.GestureHistory;
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping;
import com.google.android.accessibility.talkback.gesture.TwoFingerRotationSettings;
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture;
import com.google.android.accessibility.talkback.imagecaption.ImageCaptionStorage;
import com.google.android.accessibility.talkback.imagecaption.ImageCaptionUtils.CaptionType;
import com.google.android.accessibility.talkback.imagecaption.ImageContents;
import com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackSettings;
import com.google.android.accessibility.talkback.individualfeedback.SoundVibrations;
import com.google.android.accessibility.talkback.interpreters.AccessibilityEventIdleInterpreter;
import com.google.android.accessibility.talkback.interpreters.AccessibilityFocusInterpreter;
import com.google.android.accessibility.talkback.interpreters.AutoScrollInterpreter;
import com.google.android.accessibility.talkback.interpreters.DirectionNavigationInterpreter;
import com.google.android.accessibility.talkback.interpreters.FullScreenReadInterpreter;
import com.google.android.accessibility.talkback.interpreters.HintEventInterpreter;
import com.google.android.accessibility.talkback.interpreters.InputFocusInterpreter;
import com.google.android.accessibility.talkback.interpreters.ManualScrollInterpreter;
import com.google.android.accessibility.talkback.interpreters.PassThroughModeInterpreter;
import com.google.android.accessibility.talkback.interpreters.ScrollPositionInterpreter;
import com.google.android.accessibility.talkback.interpreters.StateChangeEventInterpreter;
import com.google.android.accessibility.talkback.interpreters.SubtreeChangeEventInterpreter;
import com.google.android.accessibility.talkback.interpreters.UiChangeEventInterpreter;
import com.google.android.accessibility.talkback.ipc.IpcService;
import com.google.android.accessibility.talkback.ipc.IpcService.IpcClientCallback;
import com.google.android.accessibility.talkback.ipc.IpcService.ServerOnDestroyListener;
import com.google.android.accessibility.talkback.keyboard.KeyComboManager;
import com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings;
import com.google.android.accessibility.talkback.labeling.CustomLabelManager;
import com.google.android.accessibility.talkback.labeling.StoragelessLabelManager;
import com.google.android.accessibility.talkback.labeling.TalkBackLabelManager;
import com.google.android.accessibility.talkback.logging.EventLatencyLogger;
import com.google.android.accessibility.talkback.menurules.NodeMenuRuleCreator;
import com.google.android.accessibility.talkback.menurules.NodeMenuRuleProcessor;
import com.google.android.accessibility.talkback.monitor.BatteryMonitor;
import com.google.android.accessibility.talkback.monitor.CallStateMonitor;
import com.google.android.accessibility.talkback.monitor.DeviceConfigurationMonitor;
import com.google.android.accessibility.talkback.monitor.FullScreenMonitor;
import com.google.android.accessibility.talkback.monitor.InputMethodMonitor;
import com.google.android.accessibility.talkback.monitor.KeyboardLockMonitor;
import com.google.android.accessibility.talkback.monitor.ProximityFalseTouchGuard;
import com.google.android.accessibility.talkback.monitor.ProximitySensorMonitor;
import com.google.android.accessibility.talkback.monitor.RingerModeAndScreenMonitor;
import com.google.android.accessibility.talkback.monitor.VolumeMonitor;
import com.google.android.accessibility.talkback.notificationlist.NotificationListService;
import com.google.android.accessibility.talkback.notifications.NotificationReader;
import com.google.android.accessibility.talkback.calls.CallAnnouncements;
import com.google.android.accessibility.talkback.calls.CallLimitController;
import com.google.android.accessibility.talkback.volume.TouchExplorationResumePolicy;
import com.google.android.accessibility.talkback.volume.VolumeFeedback;
import com.google.android.accessibility.talkback.volume.VolumeKeyManager;
import com.google.android.accessibility.talkback.volume.VolumeKeyVolume;
import com.google.android.accessibility.talkback.notifications.NotificationSettings;
import com.google.android.accessibility.talkback.speechdictionary.SpeechDictionary;
import com.google.android.accessibility.talkback.gesture.AppGestures;
import com.google.android.accessibility.talkback.gesture.RecentAppSwitcher;
import com.google.android.accessibility.talkback.gesture.GestureProfiles;
import com.google.android.accessibility.talkback.dictation.SandflyDictation;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.actor.FocusManagerInternal.FocusSetListener;
import com.google.android.accessibility.talkback.compositor.rule.InputTextFeedbackRules;
import com.google.android.accessibility.talkback.pause.PauseController;
import com.google.android.accessibility.talkback.report.VerboseDiagnosticsLogger;
import com.google.android.accessibility.talkback.quicksettings.SystemPanelClicker;
import com.google.android.accessibility.talkback.recognition.LiveRecognition;
import com.google.android.accessibility.talkback.scripting.ScriptHost;
import com.google.android.accessibility.talkback.scripting.ScriptServices;
import com.google.android.accessibility.talkback.scripting.Scripts;
import com.google.android.accessibility.talkback.selector.SelectorController;
import com.google.android.accessibility.talkback.selector.SelectorController.SelectorEventNotifier;
import com.google.android.accessibility.talkback.selector.StreamVolumeControl;
import com.google.android.accessibility.talkback.screenelements.ScreenElements;
import com.google.android.accessibility.talkback.shizuku.ShizukuClipboard;
import com.google.android.accessibility.talkback.shizuku.ShizukuGrants;
import com.google.android.accessibility.talkback.soundthemes.SoundThemes;
import com.google.android.accessibility.talkback.soundthemes.ThemeFeedback;
import com.google.android.accessibility.talkback.speech.SpeechCacheController;
import com.google.android.accessibility.talkback.speech.VoiceProfileNames;
import com.google.android.accessibility.talkback.speechbubble.DisableTalkBackDialog;
import com.google.android.accessibility.talkback.migration.AppIdHandOver;
import com.google.android.accessibility.talkback.status.StatusReader;
import com.google.android.accessibility.talkback.training.OnboardingInitiator;
import com.google.android.accessibility.talkback.training.TutorialInitiator;
import com.google.android.accessibility.talkback.trainingcommon.PageConfig;
import com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId;
import com.google.android.accessibility.talkback.trainingcommon.TutorialShortcuts;
import com.google.android.accessibility.talkback.tutorial.FirstRunActivity;
import com.google.android.accessibility.talkback.tutorial.TutorialHooks;
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory;
import com.google.android.accessibility.talkback.clipboard.ClipboardHistoryCapture;
import com.google.android.accessibility.talkback.translation.AutomaticTranslation;
import com.google.android.accessibility.talkback.translation.BilingualParallelSpeaker;
import com.google.android.accessibility.talkback.update.Updater;
import com.google.android.accessibility.talkback.updatetasks.TalkBackUpdateHelper;
import com.google.android.accessibility.talkback.utils.DiagnosticOverlayControllerImpl;
import com.google.android.accessibility.talkback.utils.ExperimentalUtils;
import com.google.android.accessibility.talkback.utils.NotificationUtils;
import com.google.android.accessibility.talkback.utils.SpeechRecognizerPerformer;
import com.google.android.accessibility.talkback.utils.VerbosityPreferences;
import com.google.android.accessibility.utils.AccessibilityEventListener;
import com.google.android.accessibility.utils.monitor.RecentUserInput;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils;
import com.google.android.accessibility.utils.TikTokAccessibilityHelper;
import com.google.android.accessibility.utils.KeyboardUtils;
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.ConcurrentNodeQueries;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.LynxCards;
import com.google.android.accessibility.utils.Logger;
import com.google.android.accessibility.utils.PackageManagerUtils;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.PerformanceHintHelper;
import com.google.android.accessibility.utils.BatteryUsageTracker;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.WindowCachePolicy;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Performance.StageId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.ServiceKeyEventListener;
import com.google.android.accessibility.utils.ServiceStateListener;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.WindowUtils;
import com.google.android.accessibility.utils.SpannableUtils;
import com.google.android.accessibility.utils.SpellChecker;
import com.google.android.accessibility.utils.Statistics;
import com.google.android.accessibility.utils.TreeDebug;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.input.HeadsUpNotificationEventInterpreter;
import com.google.android.accessibility.utils.input.NonmodalAlertEventInterpreter;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter;
import com.google.android.accessibility.utils.input.SelectionEventInterpreter;
import com.google.android.accessibility.utils.input.TextCursorTracker;
import com.google.android.accessibility.utils.input.TextEventFilter;
import com.google.android.accessibility.utils.input.TextEventInterpretation;
import com.google.android.accessibility.utils.input.TextEventFilter.TypingInput;
import com.google.android.accessibility.utils.input.TextEventHistory;
import com.google.android.accessibility.utils.input.TextEventInterpreter;
import com.google.android.accessibility.utils.input.WindowEventInterpreter;
import com.google.android.accessibility.utils.compat.media.AudioManagerCompatUtils;
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper;
import com.google.android.accessibility.utils.monitor.AudioPlaybackMonitor;
import com.google.android.accessibility.utils.monitor.CollectionState;
import com.google.android.accessibility.utils.monitor.DisplayMonitor;
import com.google.android.accessibility.utils.monitor.HeadphoneStateMonitor;
import com.google.android.accessibility.utils.monitor.InputDeviceMonitor;
import com.google.android.accessibility.utils.monitor.InputModeTracker;
import com.google.android.accessibility.utils.monitor.SpeechStateMonitor;
import com.google.android.accessibility.utils.monitor.TouchMonitor;
import com.google.android.accessibility.utils.output.ActorStateProvider;
import com.google.android.accessibility.utils.output.EditTextActionHistory;
import com.google.android.accessibility.utils.output.EmojiSpeech;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.FeedbackController;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.FeedbackProcessingUtils;
import com.google.android.accessibility.utils.output.LowLatencyAudio;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import com.google.android.accessibility.utils.output.SelectionStateReader;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.output.SpeechController.UtteranceCompleteRunnable;
import com.google.android.accessibility.utils.output.SpeechControllerImpl;
import com.google.android.accessibility.utils.output.SpeechControllerImpl.CapitalLetterHandlingMethod;
import com.google.android.accessibility.utils.output.TextFormattingUtils;
import com.google.android.accessibility.utils.output.ThemeVibrations;
import com.google.android.accessibility.utils.output.VoiceProfiles;
import com.google.android.accessibility.utils.output.VoiceProfiles.VoiceProfile;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.android.libraries.accessibility.utils.servicecompat.AccessibilityServiceCompat;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.lang.Thread.UncaughtExceptionHandler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import kotlin.Unit;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/** An {@link AccessibilityService} that provides spoken, haptic, and audible feedback. */
public class TalkBackService extends AccessibilityServiceCompat
    implements Thread.UncaughtExceptionHandler, SpeechController.Delegate {

  private static class IpcClientCallbackImpl
      implements IpcService.IpcClientCallback, TrainingState {

    public boolean hasTrainingPageSwitched;
    public boolean hasRequestDisableTalkBackFromMistrigger;

    private final TalkBackService talkBackService;
    private ServerOnDestroyListener serverOnDestroyListener;

    private PageId currentPageId = PAGE_ID_UNKNOWN;
    private long clientDisconnectedTimeStamp = -1;

    /**
     * If Training has TalkBack-exit banner. Tutorial and Onboarding that are initiated from
     * TalkBack settings don't have TalkBack-exit banner.
     */
    private boolean hasExitBanner = false;

    private boolean hasTrainingFinished = false;

    /** Training is recent active within the specified IPC disconnected timeout. */
    private static final int TRAINING_ACTIVE_DISCONNECTED_TIMEOUT_MS = 1000;

    IpcClientCallbackImpl(TalkBackService talkBackService) {
      this.talkBackService = talkBackService;
    }

    public void notifyServerOnDestroyIfNecessary() {
      if (serverOnDestroyListener != null) {
        serverOnDestroyListener.onServerDestroy();
      }
    }

    public void clearServerOnDestroyListener() {
      serverOnDestroyListener = null;
    }

    @Override
    public PageId getCurrentPageId() {
      return currentPageId;
    }

    private void setCurrentPageId(PageId pageId) {
      currentPageId = pageId;
    }

    @Override
    public void onClientConnected(ServerOnDestroyListener serverOnDestroyListener) {
      this.serverOnDestroyListener = serverOnDestroyListener;
      clientDisconnectedTimeStamp = 0;
    }

    @Override
    public void onClientDisconnected() {
      clearServerOnDestroyListener();
      clientDisconnectedTimeStamp = System.currentTimeMillis();
      setCaptureTrainingCombos(false);
      @Nullable GestureController gestureController = talkBackService.gestureController;
      if (gestureController != null) {
        gestureController.setCaptureGestureIdToAnnouncements(
            /* captureGestureIdToAnnouncements= */ ImmutableMap.of(),
            /* captureFingerprintGestureIdToAnnouncements= */ ImmutableMap.of());
      }

    }

    @Override
    public boolean isTrainingRecentActive() {
      return serverOnDestroyListener != null
          || (clientDisconnectedTimeStamp > 0
              && (System.currentTimeMillis() - clientDisconnectedTimeStamp)
                  < TRAINING_ACTIVE_DISCONNECTED_TIMEOUT_MS);
    }

    @Override
    public Bundle onRequestGesture(Context context) {
      GestureShortcutMapping mapping = new GestureShortcutMapping(context);
      HashMap<String, String> actionKeyToGestureText = mapping.getAllGestureTexts();

      Bundle data = new Bundle();
      actionKeyToGestureText.forEach(data::putString);
      TutorialShortcuts.put(data, mapping, talkBackService.keyComboManager);
      data.putBoolean(EXTRA_IS_ANY_GESTURE_CHANGED, GestureController.isAnyGestureChanged(context));
      // The mapping listens to preference changes until unbound.
      mapping.onUnbind();
      return data;
    }

    @Override
    public void onPageSwitched(PageId pageId) {
      @Nullable GestureController gestureController = talkBackService.gestureController;
      if (gestureController != null) {
        @Nullable PageConfig pageConfig =
            PageConfig.getPage(
                pageId, /* context= */ talkBackService, /* vendorPageIndex= */ UNKNOWN_PAGE_INDEX);
        if (pageConfig == null) {
          gestureController.setCaptureGestureIdToAnnouncements(
              /* captureGestureIdToAnnouncements= */ ImmutableMap.of(),
              /* captureFingerprintGestureIdToAnnouncements= */ ImmutableMap.of());
        } else {
          gestureController.setCaptureGestureIdToAnnouncements(
              pageConfig.getCaptureGestureIdToAnnouncements(),
              pageConfig.getCaptureFingerprintGestureIdToAnnouncements());
        }
      }

      // Store the current non-finished page ID.
      if (pageId != PAGE_ID_FINISHED) {
        // If training page has been switched by user, it means the user may be TalkBack user.
        if (currentPageId != PAGE_ID_UNKNOWN && pageId != currentPageId) {
          hasTrainingPageSwitched = true;
        }
        setCurrentPageId(pageId);
      }

      if (pageId == PAGE_ID_WELCOME_TO_TALKBACK || pageId == PAGE_ID_UPDATE_WELCOME) {
        talkBackService.registerTalkBackExitEventListener();
      } else {
        talkBackService.unregisterTalkBackExitEventListener();
      }

      setCaptureTrainingCombos(pageId == PageId.PAGE_ID_PRACTICE_KEYBOARD_GESTURES);
    }

    @Override
    public void onTrainingFinish() {
      hasTrainingFinished = true;
      talkBackService.setTrainingFinished(hasTrainingFinished);
      setCaptureTrainingCombos(false);
      @Nullable GestureController gestureController = talkBackService.gestureController;
      if (gestureController != null) {
        gestureController.setCaptureGestureIdToAnnouncements(
            /* captureGestureIdToAnnouncements= */ ImmutableMap.of(),
            /* captureFingerprintGestureIdToAnnouncements= */ ImmutableMap.of());
      }

      // Request permissions after TalkBack tutorial is finished.
      if (!NotificationUtils.hasPostNotificationPermission(talkBackService)) {
        // Post notification permission.
        NotificationUtils.requestPostNotificationPermissionIfNeeded(
            talkBackService,
            new BroadcastReceiver() {
              @Override
              public void onReceive(Context context, Intent intent) {
                String[] permissions = intent.getStringArrayExtra(PERMISSIONS);
                boolean requestPostNotificationPermission =
                    stream(permissions)
                        .anyMatch(p -> TextUtils.equals(p, permission.POST_NOTIFICATIONS));
                if (requestPostNotificationPermission) {
                  context.unregisterReceiver(this);
                }
              }
            });
      }
    }

    @Override
    public void onRequestDisableTalkBack() {
      talkBackService.requestDisableTalkBack(TYPE_TALKBACK_EXIT_BANNER.getIndex());
    }

    @Override
    public Bundle onRequestDynamicFeatureState(Context context) {
      Bundle data = new Bundle();
      data.putBoolean(
          EXTRA_IS_ICON_DETECTION_UNAVAILABLE,
          talkBackService.getImageCaptioner().needDownloadDialog(ICON_LABEL, ONBOARDING));
      data.putBoolean(
          EXTRA_IS_IMAGE_DESCRIPTION_UNAVAILABLE,
          talkBackService.getImageCaptioner().needDownloadDialog(IMAGE_DESCRIPTION, ONBOARDING));
      return data;
    }

    @Override
    public void onRequestDownloadLibrary(CaptionType type) {
      talkBackService.imageCaptioner.showDownloadDialogOrAnnounceState(type, ONBOARDING);
    }

    @Override
    public void notifyHasExitBanner(boolean hasExitBanner) {
      this.hasExitBanner = hasExitBanner;
    }

    private void setCaptureTrainingCombos(boolean captureTrainingCombos) {
      @Nullable KeyComboManager keyComboManager = talkBackService.keyComboManager;
      if (keyComboManager != null) {
        keyComboManager.setCaptureTrainingCombos(captureTrainingCombos);
      }
    }
  }

  /** Accesses the current speech language. */
  public class SpeechLanguage {
    /** Gets the current speech language. */
    public @Nullable Locale getCurrentLanguage() {
      return TalkBackService.this.getUserPreferredLocale();
    }

    /**
     * Sets the current speech language.
     *
     * @param speechLanguage null is using the system language.
     */
    public void setCurrentLanguage(@Nullable Locale speechLanguage) {
      TalkBackService.this.setUserPreferredLocale(speechLanguage);
    }
  }

  /** Interface for asking service flags to an {@link AccessibilityService}. */
  public interface ServiceFlagRequester {
    /**
     * Attempts to change the service info flag.
     *
     * @param flag to specify the service flag to change.
     * @param requestedState {@code true} to request the service flag, or {@code false} to disable
     *     the flag from the service.
     */
    void requestFlag(int flag, boolean requestedState);
  }

  /** Whether the user has seen the TalkBack tutorial. */
  public static final String PREF_FIRST_TIME_USER = "first_time_user";

  /** Whether TalkBack training has been exited by user's request. */
  public static final String PREF_HAS_TRAINING_FINISHED = "has_training_exit";

  /** Whether TalkBack onboarding has been exited by user's request. */
  public static final String PREF_HAS_ONBOARDING_FINISHED = "has_onboarding_exit";

  /** Intent to open text-to-speech settings. */
  public static final String INTENT_TTS_SETTINGS = "com.android.settings.TTS_SETTINGS";

  /** Intent to open text-to-speech settings. */
  public static final String INTENT_TTS_TV_SETTINGS = "android.settings.TTS_SETTINGS";

  /** Intent to notify talkback was enabled. */
  public static final String INTENT_TALKBACK_ENABLED =
      "com.google.android.accessibility.talkback.ENABLED";

  /** Default interactive UI timeout in milliseconds. */
  public static final int DEFAULT_INTERACTIVE_UI_TIMEOUT_MILLIS = 10000;

  /** Timeout to turn off TalkBack without waiting for callback from TTS. */
  private static final long TURN_OFF_TIMEOUT_MS = 5000;

  private static final long TURN_OFF_WAIT_PERIOD_MS = 1000;

  /** An active instance of TalkBack. */
  private static volatile @Nullable TalkBackService instance = null;

  /* Call setAnimationScale with this value will disable animation. */
  private static final float ANIMATION_OFF = 0;

  private static final String TAG = "TalkBackService";

  private static final boolean IS_DEBUG_BUILD =
      "eng".equals(Build.TYPE) || "userdebug".equals(Build.TYPE);

  /**
   * List of key event processors. Processors in the list are sent the event in the order they were
   * added until a processor consumes the event.
   */
  private final List<ServiceKeyEventListener> keyEventListeners = new ArrayList<>();

  /** The current state of the service. */
  private volatile int serviceState;

  /** Components to receive callbacks on changes in the service's state. */
  private List<ServiceStateListener> serviceStateListeners = new ArrayList<>();

  /** Controller for speech feedback. */
  private SpeechControllerImpl speechController;

  /** The second voice of a parallel bilingual reading, spoken outside the speech queue. */
  private BilingualParallelSpeaker bilingualParallelSpeaker;
  private OtherScreenReaderMonitor otherScreenReaderMonitor;
  private volatile boolean yieldingToOtherScreenReader;
  private volatile boolean remoteTouchCaptureActive;
  private volatile @Nullable String competingScreenReaderName;
  private int yieldedInputFlags;
  private final StartupUiGate startupUiGate = new StartupUiGate();
  private com.google.android.accessibility.talkback.gesture.extended.ExtendedGesturesController extendedGesturesController;
  private com.google.android.accessibility.talkback.floatingkeys.FloatingKeysController floatingKeysController;

  /**
   * Tracks whether a touch is currently passed to the app. Focus restoration leaves focus
   * alone while it is; see {@link TouchInteractionMonitor}.
   */
  private TouchInteractionMonitor touchInteractionMonitor;
  private static final long PREDICTIVE_SWIPE_DEDUP_MS = 450L;
  private int lastPredictiveSwipeGestureId = GESTURE_UNKNOWN;
  private long lastPredictiveSwipeUptimeMs;
  @Nullable private TouchExplorationInterpreter touchExplorationInterpreter;

  /** Controller for diagnostic overlay (developer mode). */
  private DiagnosticOverlayControllerImpl diagnosticOverlayController;

  /** Staged pipeline for separating interpreters, feedback-mappers, and actors. */
  private Pipeline pipeline;
  private boolean editBoxHandlesDoubleTap;
  private boolean editBoxKeyboardVisible;
  private boolean selectorHandlesDoubleTap;
  private final FullScreenMonitor fullScreenMonitor =
      new FullScreenMonitor(this, super::getRootInActiveWindow, this::canReadScreenMonitor);
  private final TikTokFeedSpeech feedSpeech =
      new TikTokFeedSpeech(() -> pipeline == null ? null
          : getActorState().getNodeActionPerformerState().getNodeActionRecord());
  private final ProgressBarAnnouncer progressBarAnnouncer =
      new ProgressBarAnnouncer(this, super::getRootInActiveWindow);

  /** Controller for audio and haptic feedback. */
  private FeedbackController feedbackController;
  private ScrollTicks scrollTicks;

  /** Watches the proximity sensor, and silences feedback when triggered. */
  private ProximitySensorMonitor proximitySensorMonitor;
  private ProximityFalseTouchGuard proximityFalseTouchGuard;

  private PassThroughModeActor passThroughModeActor;
  private SpeechRateAndPitchActor speechRateAndPitchActor;
  private CollectionState collectionState;
  private EarlyFocusSpeech earlyFocusSpeech;
  private GlobalVariables globalVariables;
  private EventFilter eventFilter;
  private TextEventInterpreter textEventInterpreter;
  private Compositor compositor;
  private DirectionNavigationActor.StateReader directionNavigationActorStateReader;
  private FullScreenReadActor fullScreenReadActor;
  private GeminiActor geminiActor;
  private EditTextActionHistory editTextActionHistory;

  /** Interface for monitoring current and previous cursor position in editable node */
  private TextCursorTracker textCursorTracker;

  /** Monitors the call state for the phone device. */
  private CallStateMonitor callStateMonitor;

  /** Monitors voice actions from other applications */
  private VoiceActionMonitor voiceActionMonitor;

  /** Monitors speech actions from other applications */
  private SpeechStateMonitor speechStateMonitor;

  /** Controller for manage keyboard commands */
  private KeyComboManager keyComboManager;

  /** Manager for showing list menus. */
  private ListMenuManager menuManager;

  /** Manager for detecting missing labels and handling custom labels. */
  private TalkBackLabelManager labelManager;

  /** Manager for the screen search feature. */
  private UniversalSearchManager universalSearchManager;

  /** Orientation monitor for watching orientation changes. */
  private DeviceConfigurationMonitor deviceConfigurationMonitor;

  /** {@link BroadcastReceiver} for tracking the ringer and screen states. */
  private RingerModeAndScreenMonitor ringerModeAndScreenMonitor;

  /** {@link BroadcastReceiver} for tracking volume changes. */
  private VolumeMonitor volumeMonitor;

  /** Changes the volume for an unmanaged volume-key press, picking the playing media session. */
  private VolumeKeyVolume volumeKeyVolume;

  /** {@link android.content.BroadcastReceiver} for tracking battery status changes. */
  private BatteryMonitor batteryMonitor;
  private StatusReader statusReader;

  /** {@link BroadcastReceiver} for tracking headphone connected status changes. */
  private HeadphoneStateMonitor headphoneStateMonitor;

  /** Tracks changes to audio output and provides information on what types of audio are playing. */
  private AudioPlaybackMonitor audioPlaybackMonitor;

  /** Manages screen dimming */
  private DimScreenActor dimScreenController;

  /** The television controller; non-null if the device is a television (Android TV). */
  private TelevisionNavigationController televisionNavigationController;

  private TelevisionDPadManager televisionDPadManager;

  /** The analytics instance, used for sending data to Google Analytics. */
  private TalkBackAnalyticsImpl analytics;

  /** The instance handle tts events for logging needed. */
  private TtsLogger ttsLogger;

  /** Callback to be invoked when fingerprint gestures are being used for accessibility. */
  private FingerprintGestureCallback fingerprintGestureCallback;

  /** Controller for the selector */
  private SelectorController selectorController;

  /** Controller for handling gestures */
  protected GestureController gestureController;

  /** Speech recognition wrapper for voice commands */
  private VoiceCommandActor voiceCommandActor;

  /** Processor for voice commands */
  private VoiceCommandProcessor voiceCommandProcessor;

  /** Shared preferences used within TalkBack. */
  private SharedPreferences prefs;

  /** The system's uncaught exception handler */
  private UncaughtExceptionHandler systemUeh;

  /** The system feature if the device supports touch screen */
  private boolean supportsTouchScreen = true;

  /** Whether the current root node is dirty or not. */
  private boolean isRootNodeDirty = true;

  /** Keep Track of current root node. */
  private AccessibilityNodeInfo rootNode;

  private AccessibilityEventProcessor accessibilityEventProcessor;

  /** Interprets subtree-change event, and sends interpretations to the pipeline. */
  private SubtreeChangeEventInterpreter subtreeChangeEventInterpreter;

  /** Keeps track of whether we need to run the locked-boot-completed callback when connected. */
  private boolean lockedBootCompletedPending;

  // Whether onUnlockedBootCompleted() has run, since both checkUnlockedBoot() and BOOT_COMPLETED
  // call it.
  private boolean unlockedBootCompleted;

  private final Handler unlockedBootHandler = new Handler(Looper.getMainLooper());
  private final Runnable checkUnlockedBoot = this::checkUnlockedBoot;

  private final InputModeTracker inputModeTracker = new InputModeTracker();
  private WindowEventInterpreter windowEventInterpreter;
  private final NavigationProbe navigationProbe = new NavigationProbe();
  private ScreenFeedbackManager processorScreen;

  // Values of the "Interrupt speech when typing" setting.
  private static final int INTERRUPT_TYPING_ALWAYS = 0;
  private static final int INTERRUPT_TYPING_EDIT_FIELDS = 1;
  private static final int INTERRUPT_TYPING_KEYBOARD_ECHO = 2;

  /** "Interrupt speech when typing" setting. */
  private int typingInterruptsSpeech = INTERRUPT_TYPING_ALWAYS;

  /** "Interrupt speech on Enter" setting. */
  private boolean enterInterruptsSpeech = true;

  /** "Physical keyboard echo" setting. */
  @TextEventFilter.KeyboardEchoType
  private int physicalKeyboardEcho = TextEventFilter.PREF_ECHO_CHARACTERS_AND_WORDS;

  private @Nullable ProcessorMagnification processorMagnification;
  /** The app of the last window that came up, for the turn-off log. */
  private @Nullable CharSequence lastWindowPackage;
  private @Nullable CharSequence lastAppWindowPackage;
  private final RecentAppSwitcher recentAppSwitcher = new RecentAppSwitcher(this);

  private volatile boolean latencyExtrasEnabled = true;
  private BackgroundEventGate backgroundEventGate;

  private final DisableTalkBackCompleteAction disableTalkBackCompleteAction =
      new DisableTalkBackCompleteAction();

  // Focus logic
  private AccessibilityFocusMonitor accessibilityFocusMonitor;
  private AccessibilityFocusInterpreter accessibilityFocusInterpreter;
  private FocusActor focuser;
  private FocusFinder focusFinder;
  private InputFocusInterpreter inputFocusInterpreter;
  private ScrollPositionInterpreter scrollPositionInterpreter;
  private ScreenStateMonitor screenStateMonitor;
  private DirectTouchController directTouchController;
  private SingleTapTypingController singleTapTypingController;
  /** Version the live re-apply of the typing preferences is still owed for, or 0 when none. */
  private long pendingLiveReapplyVersionCode;
  private static final long POST_UPDATE_TOUCH_RESET_START_DELAY_MS = 150L;
  private static final long POST_UPDATE_TOUCH_RESET_RESTORE_DELAY_MS = 250L;
  private final Handler postUpdateTouchResetHandler = new Handler(Looper.getMainLooper());
  private @Nullable Runnable postUpdateTouchResetRunnable;
  private PauseController pauseController;
  private AudioDeviceRouter audioDeviceRouter;
  private @Nullable ScriptHost scriptHost;
  private InputMethodMonitor inputMethodMonitor;
  private DisplayMonitor displayMonitor;
  private ProcessorEventQueue processorEventQueue;
  private ProcessorPhoneticLetters processorPhoneticLetters;
  private @Nullable TextEventFilter textEventFilterForBraille;

  private GestureShortcutMapping gestureShortcutMapping;
  private @Nullable Boolean systemUiActiveForGestures;
  private NodeMenuRuleProcessor nodeMenuRuleProcessor;
  private PrimesController primesController;
  private SpeechLanguage speechLanguage;
  private ImageCaptioner imageCaptioner;
  private TalkBackExitController talkBackExitController;

  private @Nullable SpeechCacheController speechCacheController;
  private LanguageActor languageActor;
  // In general, volume key should work as pass through mode, unless the touch interaction is
  // ongoing or in continuous reading mode. isTouchInteracting denotes the occurrence of key
  // event is in the time window between TYPE_TOUCH_INTERACTION_START and
  // TYPE_TOUCH_INTERACTION_END will be considered as passthrough window.
  private final com.google.android.accessibility.talkback.volume.TouchVolumeState touchVolumeState =
      new com.google.android.accessibility.talkback.volume.TouchVolumeState();
  private boolean touchInteractionActive;
  private int pendingServiceFlagsMask;
  private int pendingServiceFlagsValue;
  private @Nullable CharSequence pendingPackageFlagsPackage;

  /**
   * The service flags that make Android set up touch exploration again when they change, ending
   * the touch in progress without a {@link AccessibilityEvent#TYPE_TOUCH_INTERACTION_END}.
   */
  private static final int TOUCH_EXPLORATION_SETUP_FLAGS =
      AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
          | FLAG_SERVICE_HANDLES_DOUBLE_TAP
          | AccessibilityServiceInfo.FLAG_REQUEST_MULTI_FINGER_GESTURES
          | AccessibilityServiceInfo.FLAG_REQUEST_2_FINGER_PASSTHROUGH
          | AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS;

  private static final int COMPETING_READER_INPUT_FLAGS =
      TOUCH_EXPLORATION_SETUP_FLAGS
          | AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
          | AccessibilityServiceInfo.FLAG_REQUEST_FINGERPRINT_GESTURES;

  @Nullable private ProcessorVolumeStream processorVolumeStream;
  // In order to handle key action down/up in pair for the same functions.
  // Records whether the last keystroke of VolumeUp key occurred in the passthrough window.
  private boolean volumeUpKeyPressedInPassThroughWindow = false;
  // Records whether the last keystroke of VolumeDown key occurred in the passthrough window.
  private boolean volumeDownKeyPressedInPassThroughWindow = false;
  // What the last press of VolumeUp or VolumeDown did instead of changing the volume.
  public static final int VOLUME_KEY_CHANGES_VOLUME = 0;
  public static final int VOLUME_KEY_ADJUSTS_SLIDER = 1;
  public static final int VOLUME_KEY_MOVES_CURSOR = 2;
  private int volumeUpKeyUse = VOLUME_KEY_CHANGES_VOLUME;
  private int volumeDownKeyUse = VOLUME_KEY_CHANGES_VOLUME;

  /** "Volume keys adjust sliders" setting. */
  private boolean volumeKeysAdjustSliders = false;

  /** "Volume keys move the cursor" setting. */
  private boolean volumeKeysMoveCursor = false;

  @Nullable private BackTapCommands backTapCommands;

  private IpcClientCallbackImpl ipcClientCallback;
  private BootReceiver bootReceiver;
  private android.content.BroadcastReceiver batteryStateReceiver;
  private ClipboardHistoryCapture clipboardHistoryCapture;
  private final com.google.android.accessibility.talkback.focusmanagement.RecordingFocusGuard
      recordingFocusGuard =
          new com.google.android.accessibility.talkback.focusmanagement.RecordingFocusGuard();

  private EventLatencyLogger eventLatencyLogger;

  private UserInterface userInterface;
  private DisableTalkBackDialog disableTalkbackDialog;

  private Configuration lastConfiguration;

  private InputDeviceMonitor inputDeviceMonitor;

  @Override
  public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    if (level >= TRIM_MEMORY_RUNNING_LOW) {
      AssistantVoiceSpeaker.get(this).onTrimMemory();
    }
  }

  @Override
  public void onCreate() {
    AccessibilityBindingDiagnostics.onServiceCreate();
    bootReceiver = new BootReceiver();
    ContextCompat.registerReceiver(this, bootReceiver, BootReceiver.getFilter(), RECEIVER_EXPORTED);
    super.onCreate();
    com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(this);
    PerformanceHintHelper.start(this);
    BatteryUsageTracker.syncEnabledFromPreferences(this);
    batteryStateReceiver =
        new android.content.BroadcastReceiver() {
          @Override
          public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
              BatteryUsageTracker.onScreenStateChanged(context, true);
              PerformanceHintHelper.setPreferPowerEfficiency(false);
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
              BatteryUsageTracker.onScreenStateChanged(context, false);
              PerformanceHintHelper.setPreferPowerEfficiency(true);
            } else if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
              BatteryUsageTracker.onPowerStateChanged(context, true);
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
              BatteryUsageTracker.onPowerStateChanged(context, false);
            }
          }
        };
    IntentFilter batteryFilter = new IntentFilter();
    batteryFilter.addAction(Intent.ACTION_SCREEN_ON);
    batteryFilter.addAction(Intent.ACTION_SCREEN_OFF);
    batteryFilter.addAction(Intent.ACTION_POWER_CONNECTED);
    batteryFilter.addAction(Intent.ACTION_POWER_DISCONNECTED);
    ContextCompat.registerReceiver(
        this, batteryStateReceiver, batteryFilter, ContextCompat.RECEIVER_NOT_EXPORTED);
    backgroundEventGate = new BackgroundEventGate(
        this::handleAccessibilityEvent, this::isExpectedScrollResponse,
        this::invalidateFilteredEvent);

    this.setTheme(R.style.TalkbackBaseTheme);

    instance = this;
    // An operation that throws the saved reading order away — a click or scroll TalkBack
    // performs, a resume, a focus retry — warms the window's nodes in the background too, as
    // an event that throws it away already does; otherwise the event that would have reported
    // the change cannot, because the order is already gone.
    TraversalTreeCache.setOrderClearedListener(
        windowId -> prefetchWindowNodesInBackground(windowId));
    setServiceState(ServiceStateListener.SERVICE_STATE_INACTIVE);

    systemUeh = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler(this);
    Performance.setEventMasksForLoggingAccessibilityAttributes(EVENTS_TO_LOG_ATTRIBUTES);

    disableTalkbackDialog = new DisableTalkBackDialog(this);
    inflateDumpComponents(new ArrayList<>());
  }

  /**
   * Calculates the volume for {@link SpeechControllerImpl#setSpeechVolume(float)} when announcing
   * "TalkBack off".
   *
   * <p>TalkBack switches to use {@link AudioManager#STREAM_ACCESSIBILITY} from Android O. However,
   * when announcing "TalkBack off" before turning TalkBack off, the audio goes through {@link
   * AudioManager#STREAM_MUSIC}. It's because accessibility stream has already been shut down before
   * {@link #onUnbind(Intent)} is called.
   *
   * <p>To work around this issue, it's not recommended to directly override media stream volume.
   * Instead, we can adjust the relative TTS volume to match the original accessibility stream
   * volume.
   *
   * @return TTS volume in [0.0f, 1.0f].
   */
  private float calculateFinalAnnouncementVolume() {
    float speechVolume = userSpeechVolume();
    if (!FeatureSupport.hasAccessibilityAudioStream(this)
        || !FailoverTextToSpeech.shouldUseAccessibilityStream(this)) {
      // Speech already uses the media volume.
      return speechVolume;
    }
    return FinalAnnouncementVolume.calculate(
        (AudioManager) getSystemService(Context.AUDIO_SERVICE),
        speechVolume,
        (volumeMonitor == null) ? -1 : volumeMonitor.getCachedAccessibilityStreamVolume(),
        (volumeMonitor == null) ? -1 : volumeMonitor.getCachedAccessibilityMaxVolume());
  }

  /** The user's speech volume, from 0 to 1, from the voice profile in use if any. */
  private float userSpeechVolume() {
    @Nullable VoiceProfile voiceProfile = VoiceProfiles.readActive(prefs);
    int speechVolume =
        Math.max(
            (voiceProfile != null)
                ? voiceProfile.volume()
                : SharedPreferencesUtils.getIntFromStringPref(
                    prefs,
                    getResources(),
                    R.string.pref_speech_volume_key,
                    R.string.pref_speech_volume_default),
            getResources().getInteger(R.integer.pref_speech_volume_min));
    return speechVolume / 100.0f;
  }

  private void unregisterBatteryStateReceiver() {
    if (batteryStateReceiver != null) {
      try {
        unregisterReceiver(batteryStateReceiver);
      } catch (IllegalArgumentException ignored) {
      }
      batteryStateReceiver = null;
    }
  }

  @Override
  public boolean onUnbind(Intent intent) {
    cancelNavigationProbe();
    AccessibilityBindingDiagnostics.onServiceUnbind();
    PerformanceHintHelper.close();
    unregisterBatteryStateReceiver();
    fullScreenMonitor.stop();
    feedSpeech.clear();
    progressBarAnnouncer.stop();
    releaseTouchHandling();
    com.google.android.accessibility.talkback.licensing.ActivationReminder.stopService(this);
    com.google.android.accessibility.talkback.licensing.AdminAnnouncement.stopService(this);
    if (otherScreenReaderMonitor != null) {
      otherScreenReaderMonitor.stop();
      otherScreenReaderMonitor = null;
    }
    touchVolumeState.reset();
    recordingFocusGuard.stop();
    stopTouchInteractionMonitor();
    com.google.android.accessibility.talkback.taskassistant.TaskAssistant.closeService();
    LogUtils.d(TAG, "onUnbind start");
    // Release the full-screen circle menu before the feedback pipeline is disconnected.
    if (menuManager != null) {
      menuManager.dismissAll();
    }
    final long turningOffTime = System.currentTimeMillis();
    interruptAllFeedback(/* stopTtsSpeechCompletely= */ false);
    storeTalkBackUserUsage();
    if (pauseController != null) {
      pauseController.shutdown();
    }
    if (pipeline != null) {
      pipeline.onUnbind(calculateFinalAnnouncementVolume(), disableTalkBackCompleteAction);
    }
    if (gestureShortcutMapping != null) {
      gestureShortcutMapping.onUnbind();
    }
    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.stopMonitoring(this);
      ringerModeAndScreenMonitor.clearListeners();
    }
    VolumeKeyManager.reset();
    LyricsSessionHost.clear();
    CallLimitController.detach();
    CallAnnouncements.detach();
    detachNotificationSpeechObserver();
    NotificationReader.detach();
    NotificationListService.onSandFlyStopped();
    com.google.android.accessibility.talkback.timer.TimerKeepAliveService.Companion.stop(this);
    com.google.android.accessibility.talkback.recognition.LotteryCheckReceiver.cancelAlarm(this);
    com.google.android.accessibility.talkback.liveaudio.InternalLiveRecognitionService.stopIfRunning(this);
    com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService.stop(this);
    LiveRecognition.stop();
    AutomaticTranslation.stop();
    progressBarAnnouncer.stop();
    SpeechControllerImpl.setParallelBilingualVoice(null);
    if (bilingualParallelSpeaker != null) {
      bilingualParallelSpeaker.shutdown();
      bilingualParallelSpeaker = null;
    }
    com.google.android.accessibility.talkback.taskassistant.TaskAssistant.closeService();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      com.google.android.accessibility.talkback.speakerphone.SpeakerphoneInCallService.refreshAnnouncements();
    }
    if (pipeline != null) {
      while (true) {
        synchronized (disableTalkBackCompleteAction) {
          try {
            disableTalkBackCompleteAction.wait(TURN_OFF_WAIT_PERIOD_MS);
          } catch (InterruptedException e) {
            // Do nothing
          }
          if (System.currentTimeMillis() - turningOffTime > TURN_OFF_TIMEOUT_MS
              || disableTalkBackCompleteAction.isDone) {
            break;
          }
        }
      }
    }
    // Resume animation if necessary.
    if (prefs != null) { // Protect from early unbind case which the preference is not yet created.
      enableAnimation(/* enable= */ true);
    }
    LogUtils.d(TAG, "onUnbind finish");
    return false;
  }

  @Override
  public void onDestroy() {
    cancelNavigationProbe();
    AccessibilityBindingDiagnostics.onServiceDestroy();
    LyricsSessionHost.clear();
    recentAppSwitcher.close();
    // Keep protected plugin ClassLoaders warm across service restarts/volume-key toggles so
    // restarting Meridian does not re-decrypt all .menc plugins. License revocation/expiry
    // still evicts loaders immediately in PluginLicenseVault.onVerifiedLicenseState().
    unregisterBatteryStateReceiver();
    PerformanceHintHelper.close();
    fullScreenMonitor.stop();
    feedSpeech.clear();
    progressBarAnnouncer.stop();
    com.google.android.accessibility.talkback.licensing.ActivationReminder.stopService(this);
    com.google.android.accessibility.talkback.licensing.AdminAnnouncement.stopService(this);
    SpeechControllerImpl.setParallelBilingualVoice(null);
    if (bilingualParallelSpeaker != null) {
      bilingualParallelSpeaker.shutdown();
      bilingualParallelSpeaker = null;
    }
    // onDestroy can run without a preceding onUnbind (or after a partial startup).
    if (menuManager != null) {
      menuManager.dismissAll();
    }
    if (otherScreenReaderMonitor != null) {
      otherScreenReaderMonitor.stop();
      otherScreenReaderMonitor = null;
    }
    if (backgroundEventGate != null) {
      backgroundEventGate.clear();
    }
    com.google.android.accessibility.talkback.taskassistant.TaskAssistant.closeService();
    unlockedBootHandler.removeCallbacks(checkUnlockedBoot);
    AppGestures.setSystemUiActive(null);
    if (userInterface != null) {
      userInterface.unregisterAllListeners();
    }

    if (eventLatencyLogger != null) {
      eventLatencyLogger.destroy();
    }

    if (bootReceiver != null) {
      unregisterReceiver(bootReceiver);
      bootReceiver = null;
    }

    if (clipboardHistoryCapture != null) {
      clipboardHistoryCapture.stop();
      clipboardHistoryCapture = null;
    }
    com.google.android.accessibility.talkback.backup.DataSyncManager.stop();

    if (pauseController != null) {
      pauseController.shutdown();
    }

    if (extendedGesturesController != null) {
      extendedGesturesController.stop();
      extendedGesturesController = null;
    }
    if (floatingKeysController != null) {
      floatingKeysController.stop();
      floatingKeysController = null;
    }
    stopTouchInteractionMonitor();
    if (gestureController != null) {
      gestureController.shutdown();
    }
    AutomaticTranslation.stop();

    if (directTouchController != null) {
      directTouchController.shutdown();
      directTouchController = null;
    }

    if (singleTapTypingController != null) {
      singleTapTypingController.shutdown();
      singleTapTypingController = null;
    }

    cancelPostUpdateTouchExplorationReset();
    if (scriptHost != null) {
      Scripts.setHost(null);
      scriptHost.shutdown();
      scriptHost = null;
    }
    TutorialHooks.setFeedback(null);
    CallLimitController.detach();
    CallAnnouncements.detach();
    detachNotificationSpeechObserver();
    NotificationReader.detach();
    NotificationListService.onSandFlyStopped();
    com.google.android.accessibility.talkback.timer.TimerKeepAliveService.Companion.stop(this);
    com.google.android.accessibility.talkback.recognition.LotteryCheckReceiver.cancelAlarm(this);
    com.google.android.accessibility.talkback.liveaudio.InternalLiveRecognitionService.stopIfRunning(this);
    com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService.stop(this);
    LiveRecognition.stop();

    if (audioDeviceRouter != null) {
      audioDeviceRouter.shutdown();
      audioDeviceRouter = null;
    }

    if (touchExplorationInterpreter != null) {
      touchExplorationInterpreter.shutdown();
      touchExplorationInterpreter = null;
    }

    if (passThroughModeActor != null) {
      passThroughModeActor.onDestroy();
    }

    if (displayMonitor != null) {
      displayMonitor.clearListeners();
    }

    if (ipcClientCallback != null) {
      ipcClientCallback.notifyServerOnDestroyIfNecessary();
      ipcClientCallback.clearServerOnDestroyListener();
    }

    if (speechCacheController != null) {
      speechCacheController.destroy();
    }

    super.onDestroy();

    if (isServiceActive()) {
      suspendInfrastructure();
    }

      Updater.stopAutomaticChecks();
    ExitAfterTurnOff.schedule(getApplication());
    ShizukuGrants.onServiceDestroyed();
    ScreenElements.detach();
    if (SandflyAi.getFeatures() != null) {
      SandflyAi.getFeatures().onServiceDestroyed(this);
    }
    TutorialHooks.setFeedback(null);
    instance = null;
    // Shutdown and unregister all components.
    shutdownInfrastructure();
    setServiceState(ServiceStateListener.SERVICE_STATE_INACTIVE);
    serviceStateListeners.clear();
    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.stopMonitoring(this);
      ringerModeAndScreenMonitor.shutdown();
    }
    if (televisionNavigationController != null) {
      televisionNavigationController.onDestroy();
    }
    if (Thread.getDefaultUncaughtExceptionHandler() == this) {
      Thread.setDefaultUncaughtExceptionHandler(systemUeh);
    }
  }

  @Override
  public void onConfigurationChanged(Configuration newConfig) {
    if (extendedGesturesController != null) extendedGesturesController.configurationChanged(newConfig);
    if (floatingKeysController != null) floatingKeysController.onConfigurationChanged(newConfig);
    this.getTheme().applyStyle(R.style.TalkbackBaseTheme, /* force= */ true);

    // onConfigurationChanged may be called before TalkBack initialization. To avoid crash, each
    // listener should checks the instance is null or not.
    if (universalSearchManager != null) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(EVENT_ID_UNTRACKED, Feedback.renewOverlay(newConfig));
    }

    if (isServiceActive() && (deviceConfigurationMonitor != null)) {
      deviceConfigurationMonitor.onConfigurationChanged(newConfig);
    }

    if (gestureShortcutMapping != null) {
      gestureShortcutMapping.onConfigurationChanged(newConfig);
    }

    if (keyComboManager != null) {
      keyComboManager.onConfigurationChanged(newConfig);
    }

    if (pipeline != null) {
      updateSpeechOverlayOnConfigChange(newConfig);
      resetTouchExplorePassThrough();
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              EVENT_ID_UNTRACKED, Feedback.deviceInfo(Action.CONFIG_CHANGED, newConfig));
    }
  }

  /** Says why the model on the phone could not answer, such as low memory. */
  private void speakOnDeviceAiProblem(String text) {
    if (pipeline != null) {
      pipeline.getFeedbackReturner().returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text));
    }
  }

  private void updateSpeechOverlayOnConfigChange(Configuration newConfig) {
    if (lastConfiguration == null
        || didScreenPropertiesChange(lastConfiguration, newConfig)
        || didFontScaleChange(lastConfiguration, newConfig)) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(EVENT_ID_UNTRACKED, Feedback.updateSpeechOverlayLayout());
    }

    lastConfiguration = new Configuration(newConfig);
  }

  private boolean didFontScaleChange(Configuration oldConfig, Configuration newConfig) {
    return oldConfig.fontScale != newConfig.fontScale;
  }

  private boolean didScreenPropertiesChange(Configuration oldConfig, Configuration newConfig) {
    int diff = newConfig.diff(oldConfig);

    final int screenConfigFlags =
        ActivityInfo.CONFIG_ORIENTATION
            | ActivityInfo.CONFIG_SCREEN_LAYOUT
            | ActivityInfo.CONFIG_SCREEN_SIZE;

    return (diff & screenConfigFlags) != 0;
  }

  private boolean canReadScreenMonitor() {
    return isServiceActive()
        && !PauseController.isPaused()
        && (ringerModeAndScreenMonitor == null || ringerModeAndScreenMonitor.isInteractive())
        && !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.restricted(this)
        && (voiceActionMonitor == null || !voiceActionMonitor.isPhoneCallActive())
        && !isRecordingQuiet()
        && !com.google.android.accessibility.talkback.appstore.RecorderHostBridge.isRecordingOrStarting()
        && !com.google.android.accessibility.talkback.dictation.SandflyDictation.isTextRecording()
        && !com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge.isRecording()
        && !com.google.android.accessibility.talkback.gesture.TapTextSequenceRunner.isRecording();
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event) {
    long receivedAt = SystemClock.uptimeMillis();
    if (event.getEventType() == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      cancelNavigationProbe();
    } else if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      navigationProbe.focusReceived();
    }
    if (yieldingToOtherScreenReader) {
      com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge.stop();
      return;
    }
    if (proximityFalseTouchGuard != null && proximityFalseTouchGuard.shouldBlockTouch()) {
      int eventType = event.getEventType();
      if (eventType == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER
          || eventType == AccessibilityEvent.TYPE_VIEW_HOVER_EXIT
          || eventType == AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START
          || eventType == AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END
          || eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
          || eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
        return;
      }
    }
    if ((com.google.android.accessibility.luamemory.LuaMemory.INSTANCE.isAvailable()
            && com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(
                0x29B5E70C41F8A632L) != 0x5BBECD28023BFDD4L)
        || com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.runtimeGateToken(
            this, 0x29B5E70C41F8A632L) != 0x5BBECD28023BFDD4L) {
      com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge.stop();
      return;
    }
    com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge.onEvent(this, event);
    com.google.android.accessibility.talkback.gesture.TapTextSequenceRunner.onAccessibilityEvent(this, event);
    com.google.android.accessibility.talkback.appstore.LauncherHomeRecovery.onAccessibilityEvent(this, event);
    com.google.android.accessibility.talkback.appstore.RecorderHostBridge.onAccessibilityEvent(this, event);
    com.google.android.accessibility.talkback.appstore.AppEnhancementPrompt.onAccessibilityEvent(this, event);
    if ((event.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
            || event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        && event.getPackageName() != null
        && !event.getText().isEmpty()) {
      CharSequence first = event.getText().get(0);
      if (first != null && first.length() > 0) {
        com.google.android.accessibility.talkback.appstore.RecorderHostBridge.notifyCallerHint(
            event.getPackageName().toString(), first.toString());
      }
    }
    if (Performance.getInstance().getComputeStatsEnabled()) {
      EventProcessingStats.entryWork(event, SystemClock.uptimeMillis() - receivedAt);
    }
    if (pipeline != null) {
      if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
        feedSpeech.clear();
      }
      fullScreenMonitor.onEvent(event, pipeline.getFeedbackReturner());
      progressBarAnnouncer.onEvent(event);
    }
    if (gestureController != null) {
      updateEditBoxDoubleTap(event);
      gestureController.onRawAccessibilityEvent(event);
    }
    if (isServiceActive() && !PauseController.isPaused() && !yieldingToOtherScreenReader) {
      recentAppSwitcher.onAccessibilityEvent(event);
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        && event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        && (event.getWindowChanges() & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0
        && event.getWindowId() >= 0 && accessibilityFocusInterpreter != null) {
      accessibilityFocusInterpreter.cancelDirectKeyboardTouch(event.getEventTime(), event.getWindowId());
    }
    if (singleTapTypingController != null) {
      singleTapTypingController.onAccessibilityEvent(event);
    }
    boolean strict = backgroundEventGate != null && backgroundEventGate.isStrict();
    if (strict && !backgroundEventGate.onAccessibilityEvent(event, receivedAt)) {
      return;
    }
    BatteryUsageTracker.onAccessibilityEvent(event.getPackageName(), event.getEventType());
    if ((event.getEventType() & TraversalTreeCache.IGNORED_EVENT_TYPES) == 0) {
      LynxCards.clear();
    }
    touchVolumeState.onEvent(event.getEventType(), event.getEventTime());
    KeyboardIntegration.onBrailleKeyboardPickerClick(this, event);
    if (directTouchController != null) {
      directTouchController.onRawAccessibilityEvent(event);
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      if (voiceCommandActor != null) voiceCommandActor.onUserInteraction();
      recordingFocusGuard.onTouchStart();
      if (!com.google.android.accessibility.talkback.gesture.SyntheticTouches.isDispatching()) {
        com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService.interruptCurrentWork("user_touch");
      }
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      touchInteractionActive = true;
      LatencyExperiments.onTouch(true);
      PerformanceHintHelper.onTouchInteractionStart();
    } else if (event.getEventType() == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
      touchInteractionActive = false;
      LatencyExperiments.onTouch(false);
      if (eventFilter != null) {
        eventFilter.onTouchInteractionEnded();
      }
      if (accessibilityFocusInterpreter != null) {
        accessibilityFocusInterpreter.onTouchInteractionEnded();
      }
    }
    if (strict || backgroundEventGate == null
        || backgroundEventGate.onAccessibilityEvent(event, receivedAt)) {
      handleAccessibilityEvent(event, receivedAt);
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
      flushPendingServiceFlags();
    }
  }

  private void invalidateFilteredEvent(AccessibilityEvent event) {
    if (backgroundEventGate.isStrict()) {
      if (TraversalTreeCache.onCacheOnlyEvent(event)) {
        prefetchWindowOfClearedOrder(event);
      }
      if (rootNode == null || WindowCachePolicy.affectsRoot(event, rootNode.getWindowId())) {
        setRootDirty(true);
      }
    } else {
      AsyncTraversalOrder.onEvent(event);
      if (TraversalTreeCache.onAccessibilityEvent(event)) {
        prefetchWindowOfClearedOrder(event);
      }
      markRootDirtyForEvent(event);
    }
    PreparedFocusSpeech.onAccessibilityEvent(event);
  }

  private static final long AUTO_SCROLL_EVENT_TIME_GRACE_MS = 250L;

  private static final long FINISHED_AUTO_SCROLL_GRACE_MS = 600L;

  private boolean isExpectedScrollResponse(AccessibilityEvent event) {
    if (pipeline == null) return false;
    if (FocusProcessorForLogicalNavigation.isPendingSwipeScrollWindow(event.getWindowId())) {
      return true;
    }
    AutoScrollActor.StateReader scrollerState = pipeline.getActorState().getScrollerState();
    ScrollActionRecord record = scrollerState.get();
    if (record == null) {
      // Keep admitting TYPE_VIEW_SCROLLED while FocusProcessorForLogicalNavigation is still
      // settling or chaining multi-attempt auto-scrolls on RecyclerViews without maxScrollY
      // (e.g. Telegram/Nekogram), so BackgroundEventGate never defers/coalesces scroll feedback.
      ScrollActionRecord finished = scrollerState.getFinishedScrollActionRecord();
      if (finished != null
          && (FocusProcessorForLogicalNavigation.swipeScrollPending()
              || Math.abs(event.getEventTime() - finished.autoScrolledTime)
                  <= FINISHED_AUTO_SCROLL_GRACE_MS)) {
        record = finished;
      }
    }
    if (record == null
        || event.getEventTime() + AUTO_SCROLL_EVENT_TIME_GRACE_MS < record.autoScrolledTime) {
      return false;
    }
    AccessibilityNodeInfoCompat node = record.getScrolledNode();
    if (node == null || node.getWindowId() != event.getWindowId()) return false;
    AccessibilityNodeInfoCompat source = AccessibilityEventUtils.sourceCompat(event);
    try {
      return source == null || record.scrolledNodeMatches(source);
    } finally {
      if (source != null) source.recycle();
    }
  }

  private void handleAccessibilityEvent(AccessibilityEvent event, long receivedAt) {
    long startedAt = SystemClock.uptimeMillis();
    try {
      if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
        FocusEventSource.dispatch(event, () -> dispatchAccessibilityEvent(event, receivedAt));
      } else {
        dispatchAccessibilityEvent(event, receivedAt);
      }
    } finally {
      EventProcessingStats.handled(event, SystemClock.uptimeMillis() - startedAt);
    }
  }

  private void dispatchAccessibilityEvent(AccessibilityEvent event, long receivedAt) {
    if (yieldingToOtherScreenReader) {
      return;
    }
    if (touchExplorationResumePolicy.isSuspended()
        && (event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED
            || event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
      PowerManager power = getSystemService(PowerManager.class);
      onTouchExplorationScreenChanged(power != null && power.isInteractive());
    }
    com.google.android.accessibility.talkback.taskassistant.TaskAssistant.onAccessibilityEvent(event);
    // Paused Meridian drops events, except the end of a touch that started before the pause, so
    // that nothing still thinks a finger is down after resuming. Its feedback is dropped too.
    if (PauseController.isPaused()
        && event.getEventType() != AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
      markRootDirtyForDroppedEvent(event);
      return;
    }
    if (directTouchController != null && directTouchController.shouldSilenceKeyboardEvent(event)) {
      markRootDirtyForDroppedEvent(event);
      return;
    }
    // The quick settings panel is using the system's quick settings for the user, who doesn't need
    // to hear them open and close. Notifications that arrive meanwhile are still read.
    if (SystemPanelClicker.shouldDrop(event.getPackageName())
        && event.getEventType() != AccessibilityEvent.TYPE_TOUCH_INTERACTION_END
        && event.getEventType() != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
      markRootDirtyForDroppedEvent(event);
      return;
    }
    // While a collapsed item's menu automation is running, it owns the target app's sheet
    // events: they must not produce feedback, or the user would hear the menu open.
    if (MenuAutomation.onAccessibilityEvent(this, event)) {
      markRootDirtyForDroppedEvent(event);
      return;
    }
    // Android says that the shell pasted from the clipboard each time Meridian reads a copy through
    // Shizuku for the clipboard history.
    if (ShizukuClipboard.isReadToast(event)) {
      return;
    }
    if (VolumeFeedback.isVolumeValueEvent(this, event) && !canAnnounceVolumeChange()) {
      return;
    }
    int eventType = event.getEventType();
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      updatePackageSpecificServiceFlags(event);
    }
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        || eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      systemUiActiveForGestures = null;
    }
    if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
      FocusProcessorForLogicalNavigation.onScrollEventReceived(event);
    } else if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      FocusProcessorForLogicalNavigation.clearNativeScrollPosition();
    }
    ScrollAhead.onAccessibilityEvent(event);
    if (scriptHost != null) {
      scriptHost.onAccessibilityEvent(event);
    }
    ScreenElements.onAccessibilityEvent(event);
    if (audioDeviceRouter != null) {
      audioDeviceRouter.ensureRouting();
    }
    Performance perf = Performance.getInstance();
    EventId eventId = perf.onEventReceived(event, receivedAt);
    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
        && SettingsProfiles.watchesFocus()) {
      SettingsProfiles.onFocused(FocusEventSource.read(event));
    }
    // 2C: start building the reading order at once on focus change, so it is usually ready
    // when the 30 ms prepare timer fires. Only when no usable order is cached for the
    // focused node; warm() itself is a no-op while a build is active.
    if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && latencyExtrasEnabled) {
      AccessibilityNodeInfoCompat source = FocusEventSource.read(event);
      if (source != null) {
        try {
          int windowId = event.getWindowId();
          if (!com.google.android.accessibility.utils.WebInterfaceUtils.supportsWebActions(source)
              && !TraversalTreeCache.shouldUseLiveTraversal(windowId)
              && !FocusProcessorForLogicalNavigation.swipeScrollPending()
              && TraversalTreeCache.orderForPrediction(source) == null) {
            AsyncTraversalOrder.warm(windowId, () -> rootOfWindow(windowId));
          }
        } finally {
          source.recycle();
        }
      }
    }
    // Some launchers, such as Hyperion, don't report that their home screen is shown again after
    // the apps list, so Android's copy of its nodes keeps them hidden, and only the dock can be
    // reached until the copy is cleared.
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        && !"com.android.systemui".contentEquals(String.valueOf(event.getPackageName()))) {
      NotificationReader.onActiveApp(event.getPackageName());
    }
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      lastWindowPackage = event.getPackageName();
      // The app in front decides which app's gestures, keys and dictionary entries apply. The
      // keyboard, the volume panel and the notification shade send this event too, and closing
      // them sends none for the app under them.
      int windowType = AccessibilityEventUtils.getWindowType(event);
      if (isAppWindowType(windowType, lastWindowPackage)) {
        lastAppWindowPackage = lastWindowPackage;
        SpeechDictionary.onWindowShown(lastWindowPackage);
        AppGestures.onWindowShown(lastWindowPackage);
        // An event from Meridian whose window can't be told may be one of its overlays; the
        // window list decides on the windows change that follows.
        SettingsProfiles.onAppShown(
            lastWindowPackage,
            windowType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                || (windowType == AccessibilityWindowInfoUtils.WINDOW_TYPE_NONE
                    && TextUtils.equals(lastWindowPackage, getPackageName())));
        updateRideAppAccessibility(lastWindowPackage);
      }
    } else if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        && SettingsProfiles.watchesKeyboards()) {
      // The keyboard window comes and goes with a windows change.
      SettingsProfiles.onKeyboardShown(
          AccessibilityServiceCompatUtils.isInputWindowOnScreen(this)
              ? KeyboardUtils.getCurrentInputMethod(this)
              : null);
    }
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        && HomeScreenPages.isHomePackage(this, event.getPackageName())) {
      clearCache();
    }
    if (selectorController != null) {
      selectorController.onAccessibilityEvent(event);
    }
    AsyncTraversalOrder.onEvent(event);
    if (TraversalTreeCache.onAccessibilityEvent(event)) {
      prefetchWindowOfClearedOrder(event);
    }
    if (latencyExtrasEnabled) {
      PreparedFocusSpeech.onAccessibilityEvent(event);
    }
    if (directTouchController != null) {
      directTouchController.onAccessibilityEvent(event);
    if (floatingKeysController != null) {
      floatingKeysController.onAccessibilityEvent(event);
    }
    }
    if (gestureController != null) {
      gestureController.onAccessibilityEvent(event);
    }
    if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
        || eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
      RecentUserInput.mark();
      if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END && voiceActionMonitor != null) {
        voiceActionMonitor.onTouchEnded();
      }
    }
    if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
        && gestureController != null) {
      gestureController.onUserInputStarted();
    }
    if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      // TODO: Could move the logic of TOUCH_INTERACTION related event handling out of
      // TalkBackService, and concentrated in a dedicated module such as ?
      if (globalVariables != null) {
        globalVariables.setTapToType(false);
      }
      pipeline
          .getFeedbackReturner()
          .returnFeedback(EVENT_ID_UNTRACKED, Feedback.focus(RENEW_ENSURE_FOCUS));
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              Performance.EVENT_ID_UNTRACKED,
              Feedback.speech(INVALIDATE_FREQUENT_CONTENT_CHANGE_CACHE));
    } else if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
      NotificationReader.onTouchEnded();
    }

    accessibilityEventProcessor.onAccessibilityEvent(event, eventId);
    perf.onHandlerDone(eventId);

    if (diagnosticOverlayController != null) {
      diagnosticOverlayController.displayEvent(event);
    }
  }

  public boolean supportsTouchScreen() {
    return supportsTouchScreen;
  }

  @Override
  public @Nullable AccessibilityNodeInfo getRootInActiveWindow() {
    if (isRootNodeDirty || rootNode == null) {
      if (rootNode != null) {
        // The cache is the only owner of this instance: callers only ever receive obtain()
        // copies of it, never the instance itself.
        rootNode.recycle();
      }
      rootNode = super.getRootInActiveWindow();
      isRootNodeDirty = false;
    }
    return rootNode == null ? null : AccessibilityNodeInfo.obtain(rootNode);
  }

  public @Nullable AccessibilityNodeInfo getLauncherImportRoot() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      return super.getRootInActiveWindow(0);
    }
    return super.getRootInActiveWindow();
  }

  public @Nullable AccessibilityNodeInfo readActiveRoot() {
    return super.getRootInActiveWindow();
  }

  /**
   * Dropped events never reach {@code AccessibilityEventProcessor}, which is what normally marks
   * the cached root dirty for window changes, so a dropped window event must do it here.
   */
  private void markRootDirtyForDroppedEvent(AccessibilityEvent event) {
    EventProcessingStats.dropped(event);
    int eventType = event.getEventType();
    if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
      markRootDirtyForEvent(event);
    }
  }

  public void markRootDirtyForEvent(AccessibilityEvent event) {
    if (rootNode != null && WindowCachePolicy.isForeignContentChange(event, rootNode.getWindowId())) {
      return;
    }
    if (!LatencyExperiments.Feature.SCOPED_CACHE.enabled() || rootNode == null
        || WindowCachePolicy.affectsRoot(event, rootNode.getWindowId())) {
      setRootDirty(true);
    }
  }

  public void setRootDirty(boolean rootIsDirty) {
    isRootNodeDirty = rootIsDirty;
  }

  /**
   * The event threw away the saved reading order, so the next swipe would have to read the
   * window's nodes on the main thread. Read them in the background now instead, starting from the
   * window's current root: the cached root is only refreshed when the event processor runs later
   * in this method, so it is not asked here. Only the window id is captured here; finding the
   * root costs binder calls, so the prefetcher does it on its own executor.
   */
  private void prefetchWindowOfClearedOrder(AccessibilityEvent event) {
    if (latencyExtrasEnabled) {
      prefetchWindowNodesInBackground(LatencyExperiments.Feature.ASYNC_ORDER.enabled()
          ? TraversalTreeCache.lastClearedWindowId() : event.getWindowId());
    }
  }

  /**
   * Reads the nodes of the window with {@code windowId} in the background, so that a reading
   * order built soon after finds them already read. The one trigger every throw of the saved
   * order goes through: an event's throw is reported from {@link #onAccessibilityEvent}, an
   * operation's throw from {@link TraversalTreeCache}'s cleared listener.
   */
  private void prefetchWindowNodesInBackground(int windowId) {
    if (LatencyExperiments.Feature.ASYNC_ORDER.enabled()) {
      AsyncTraversalOrder.warm(windowId, () -> rootOfWindow(windowId));
      return;
    }
    WindowNodePrefetcher.prefetchInBackground(
        windowId, () -> rootOfWindow(windowId), getPackageName());
  }

  /**
   * The root of the window with {@code windowId}, or of the active window if that window is
   * already gone. Runs on the prefetcher's executor: {@link #getWindows()} and the base class's
   * root call are plain binder calls, unlike the cached root {@link #getRootInActiveWindow()}
   * hands out, whose state only the main thread may touch.
   */
  private @Nullable AccessibilityNodeInfoCompat rootOfWindow(int windowId) {
    AccessibilityNodeInfo root = null;
    for (AccessibilityWindowInfo window : getWindows()) {
      if (root == null && window.getId() == windowId) {
        root = window.getRoot();
      }
      window.recycle();
    }
    if (root == null) {
      root = super.getRootInActiveWindow();
    }
    return root == null ? null : AccessibilityNodeInfoCompat.wrap(root);
  }

  private void setServiceState(int newState) {
    if (serviceState == newState) {
      return;
    }

    serviceState = newState;
    com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.changed(this);
    if (newState == ServiceStateListener.SERVICE_STATE_ACTIVE) {
      com.google.android.accessibility.talkback.licensing.SupportNotifications.start(this);
    } else {
      com.google.android.accessibility.talkback.licensing.SupportNotifications.stop();
    }
    if (newState != ServiceStateListener.SERVICE_STATE_ACTIVE) {
      com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge.stop();
      com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService.stop(this);
      LiveRecognition.stop();
    }
    for (ServiceStateListener listener : serviceStateListeners) {
      listener.onServiceStateChanged(newState);
    }
  }

  public ListMenuManager getListMenuManager() {
    return menuManager;
  }

  /** Stops all delayed events in the service. */
  public void clearQueues() {
    interruptAllFeedback(/* stopTtsSpeechCompletely= */ false);
    clearPendingAccessibilityEvents();
  }

  public void finishCurrentSpeechOnLock() {
    interruptFullScreenReadActor();
    if (speechController != null) {
      speechController.discardQueuedSpeechOnLock();
    }
    clearPendingAccessibilityEvents();
  }

  private void clearPendingAccessibilityEvents() {
    processorEventQueue.clearQueue();
    if (earlyFocusSpeech != null) {
      // A focus spoken early whose event is thrown away must not hide a later focus of its node.
      earlyFocusSpeech.clear();
    }
    if (windowEventInterpreter != null) {
      windowEventInterpreter.clearQueue();
    }
    // TODO: Clear queues wherever there are message handlers that delay event processing.
  }

  private boolean shouldInterruptByAnyKeyEvent() {
    return !fullScreenReadActor.isActive();
  }

  // What a key press on a physical keyboard does to speech. A typed character stops speech without
  // dropping the announcement of a window change, such as a dialog that appears while typing.
  private static final int KEY_KEEPS_SPEECH = 0;
  private static final int KEY_STOPS_SPEECH = 1;
  private static final int TYPED_KEY_STOPS_SPEECH = 2;

  /** Whether Ctrl is held on a physical keyboard with no other key pressed since it went down. */
  private boolean ctrlTapPending = false;

  /** Whether the press of Ctrl now held was kept from apps, so its release is kept from them too. */
  private boolean ctrlKeptFromApps = false;

  /**
   * Returns whether a press or release of Ctrl on a physical keyboard is kept from apps, so that an
   * app such as YouTube doesn't act on Ctrl alone, which pauses speech. Ctrl shortcuts still reach
   * apps, since the other key's event says that Ctrl is held.
   */
  private boolean keepCtrlFromApps(KeyEvent keyEvent) {
    int keyCode = keyEvent.getKeyCode();
    if (keyCode != KeyEvent.KEYCODE_CTRL_LEFT && keyCode != KeyEvent.KEYCODE_CTRL_RIGHT) {
      return false;
    }
    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
      if (keyEvent.getRepeatCount() == 0) {
        ctrlKeptFromApps = isServiceActive() && isFromPhysicalKeyboard(keyEvent);
      }
      return ctrlKeptFromApps;
    }
    boolean kept = ctrlKeptFromApps;
    ctrlKeptFromApps = false;
    return kept;
  }

  /**
   * Pauses or resumes speech when Ctrl on a physical keyboard is pressed and released with no other
   * key, as a two-finger tap does. A shortcut with Ctrl doesn't.
   */
  private void handleCtrlTap(KeyEvent keyEvent, EventId eventId) {
    int keyCode = keyEvent.getKeyCode();
    boolean isCtrl =
        keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT;
    if (keyComboManager != null && keyComboManager.isFixedKeyboardScheme()) {
      ctrlTapPending = false;
      if (isCtrl && keyEvent.getAction() == KeyEvent.ACTION_DOWN
          && keyEvent.getRepeatCount() == 0 && isFromPhysicalKeyboard(keyEvent)) {
        interruptAllFeedback(true);
      }
      return;
    }
    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
      if (!isCtrl) {
        ctrlTapPending = false;
      } else if (keyEvent.getRepeatCount() == 0) {
        ctrlTapPending = isFromPhysicalKeyboard(keyEvent);
      }
      return;
    }
    if (!isCtrl || !ctrlTapPending) {
      return;
    }
    ctrlTapPending = false;
    if (!pipeline.getActorState().getContinuousRead().isActive()
        && speechController.readyToPause()) {
      // As the gesture does, clear the pause that read from top keeps for itself.
      interruptFullScreenReadActor();
    }
    pipeline
        .getFeedbackReturner()
        .returnFeedback(eventId, Feedback.speech(Feedback.Speech.Action.PAUSE_OR_RESUME));
  }

  /**
   * Returns what a key press on a physical keyboard does to speech. Every key that isn't a
   * modifier, lock or volume key stops it, except typed characters and Enter, which follow their
   * settings. Ctrl alone pauses speech instead, see {@link #handleCtrlTap}.
   */
  private int keyEffectOnSpeech(KeyEvent keyEvent) {
    int keyCode = keyEvent.getKeyCode();
    if (KeyEvent.isModifierKey(keyCode)
        || keyCode == KeyEvent.KEYCODE_CAPS_LOCK
        || keyCode == KeyEvent.KEYCODE_NUM_LOCK
        || keyCode == KeyEvent.KEYCODE_SCROLL_LOCK
        || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
      return KEY_KEEPS_SPEECH;
    }
    // Shortcuts. Right Alt is AltGr on many layouts, which types characters.
    if (keyEvent.isCtrlPressed()
        || keyEvent.isMetaPressed()
        || (keyEvent.getMetaState() & KeyEvent.META_ALT_LEFT_ON) != 0) {
      return KEY_STOPS_SPEECH;
    }
    if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
      return enterInterruptsSpeech ? KEY_STOPS_SPEECH : KEY_KEEPS_SPEECH;
    }
    int character = keyEvent.getUnicodeChar();
    if ((character & KeyCharacterMap.COMBINING_ACCENT) != 0) {
      // A dead key types nothing until the next key.
      return KEY_KEEPS_SPEECH;
    }
    if (character == 0 || Character.isISOControl(character)) {
      return KEY_STOPS_SPEECH;
    }
    boolean inEditField = inputFocusInterpreter.isInputFocusEditable();
    if (character == ' ' && !inEditField) {
      // Space activates controls and scrolls pages outside edit fields.
      return KEY_STOPS_SPEECH;
    }
    return typedCharacterInterruptsSpeech(character, inEditField)
        ? TYPED_KEY_STOPS_SPEECH
        : KEY_KEEPS_SPEECH;
  }

  /**
   * Returns whether the key comes from a physical keyboard, not a virtual device, headset or watch
   * buttons, or a game controller.
   */
  private static boolean isFromPhysicalKeyboard(KeyEvent keyEvent) {
    InputDevice inputDevice = InputDevice.getDevice(keyEvent.getDeviceId());
    return inputDevice != null
        && !inputDevice.isVirtual()
        && inputDevice.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
  }

  /** Returns whether typing {@code character} stops speech. */
  private boolean typedCharacterInterruptsSpeech(int character, boolean inEditField) {
    return switch (typingInterruptsSpeech) {
      case INTERRUPT_TYPING_ALWAYS -> true;
      case INTERRUPT_TYPING_EDIT_FIELDS -> inEditField;
      // On keyboard echo: only when it speaks the character, or the word it ends.
      default ->
          inEditField
              && switch (physicalKeyboardEcho) {
                case TextEventFilter.PREF_ECHO_CHARACTERS,
                    TextEventFilter.PREF_ECHO_CHARACTERS_AND_WORDS ->
                    true;
                case TextEventFilter.PREF_ECHO_WORDS ->
                    Character.isBmpCodePoint(character)
                        && TextEventInterpreter.endsWordForEcho((char) character);
                default -> false;
              };
    };
  }

  /**
   * Wrapper around {@link #onKeyEventInternal} that measures the latency.
   *
   * <p>Subclasses can override {@link #onKeyEventInternal} instead of this.
   */
  @Override
  protected final boolean onKeyEvent(KeyEvent keyEvent) {
    if (yieldingToOtherScreenReader) {
      return false;
    }
    if ((com.google.android.accessibility.luamemory.LuaMemory.INSTANCE.isAvailable()
            && com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(
                0x5E1C8A3F7204D961L) != 0x761E8AADB22F808CL)
        || com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.runtimeGateToken(
            this, 0x5E1C8A3F7204D961L) != 0x761E8AADB22F808CL) return false;
    if (backgroundEventGate != null) {
      backgroundEventGate.onUserInput();
    }
    boolean result = onKeyEventInternal(keyEvent);

    if (primesController != null) {
      // We use keyEvent.getEventTime() as starting point because we don't know how long the
      // message was enqueued before onKeyEvent() has started.
      primesController.recordDuration(
          TimerAction.KEY_EVENT, keyEvent.getEventTime(), SystemClock.uptimeMillis());
    }

    return result;
  }

  /** Handles a key event and returns whether it should be considered consumed. */
  protected boolean onKeyEventInternal(KeyEvent keyEvent) {
    if (keyComboManager != null && keyComboManager.isKeyboardBridgeInjection(keyEvent)) return false;
    if (com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.onKeyEvent(keyEvent)) {
      return true;
    }
    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN
        && (keyEvent.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
            || keyEvent.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN)) {
      if (volumeMonitor != null) volumeMonitor.noteUserVolumeKeyPress();
      com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService.interruptCurrentWork("volume_key");
    }
    if (keyComboManager != null && keyComboManager.isFixedKeyboardScheme()) {
      handleCtrlTap(keyEvent, Performance.EVENT_ID_UNTRACKED);
    }
    if (keyComboManager != null && keyComboManager.filterSchemeKeyboardEvent(keyEvent)) return true;
    if (keyComboManager != null && keyComboManager.handleSchemeCapsEvent(keyEvent)) return true;
    if (com.google.android.accessibility.talkback.taskassistant.TaskAssistant.onKeyEvent(keyEvent)) {
      return true;
    }
    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
      ScrollAhead.cancelAll("key event");
      RecentUserInput.mark();
        if (gestureController != null) {
        gestureController.onUserInputStarted();
      }
    }
    if (pauseController != null) {
      // While paused, keys pass to apps except the ones that resume Meridian.
      Boolean handled = pauseController.onKeyEvent(keyEvent);
      if (handled != null) {
        return handled;
      }
    }

    int keyCode = keyEvent.getKeyCode();
    int keyAction = keyEvent.getAction();

    if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
      // Tapping on fingerprint sensor somehow files KeyEvent with KEYCODE_UNKNOWN, which will
      // change input mode to keyboard, and cancel pending accessibility hints. It is OK to just
      // ignore these KeyEvents since they're unused in TalkBack.
      return false;
    }
    if (keyAction == KeyEvent.ACTION_DOWN
        && keyCode == KeyEvent.KEYCODE_BACK
        && gestureController != null) {
      gestureController.stopScreenRecognition();
    }
    boolean passThroughThisKey = false;
    boolean triggerModifierPressed =
        FeatureFlagReader.enableSpeechVolumeKeyboard(this)
            && keyComboManager != null
            && keyComboManager.isSandFlyKeyPressed(keyEvent);
    if (NotificationReader.onKeyEvent(keyEvent)) {
      VolumeKeyManager.reset();
      return true;
    }
    if (VolumeKeyManager.onKeyEvent(this, keyEvent, triggerModifierPressed)) {
      return true;
    }
    if (adjustSliderWithVolumeKey(keyEvent, triggerModifierPressed)) {
      return true;
    }
    if (keyAction == KeyEvent.ACTION_DOWN) {
      boolean handleVolumeKeyInTalkBack =
          isTouchInteracting()
              || triggerModifierPressed
              || (pipeline != null && pipeline.getActorState().getContinuousRead().isActive());
      switch (keyCode) {
        case KeyEvent.KEYCODE_VOLUME_DOWN -> {
          if (keyEvent.getRepeatCount() == 0) {
            volumeDownKeyPressedInPassThroughWindow = !handleVolumeKeyInTalkBack;
          }
          passThroughThisKey = volumeDownKeyPressedInPassThroughWindow;
        }
        case KeyEvent.KEYCODE_VOLUME_UP -> {
          if (keyEvent.getRepeatCount() == 0) {
            volumeUpKeyPressedInPassThroughWindow = !handleVolumeKeyInTalkBack;
          }
          passThroughThisKey = volumeUpKeyPressedInPassThroughWindow;
        }
        default -> {}
      }
    } else { // KeyEvent.ACTION_UP
      switch (keyCode) {
        case KeyEvent.KEYCODE_VOLUME_DOWN -> {
          passThroughThisKey = volumeDownKeyPressedInPassThroughWindow;
          volumeDownKeyPressedInPassThroughWindow = false;
        }
        case KeyEvent.KEYCODE_VOLUME_UP -> {
          passThroughThisKey = volumeUpKeyPressedInPassThroughWindow;
          volumeUpKeyPressedInPassThroughWindow = false;
        }
        default -> {}
      }
    }
    if (passThroughThisKey) {
      // When the key is passed to talkback, we are always adjusting the talkback volume and no
      // hints on how to adjust talkback volume is needed.
      if (volumeMonitor != null
          && FeatureSupport.hasAccessibilityAudioStream(this)
          && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
        volumeMonitor.onVolumeKeyPressed();
      }
      return false;
    }

    if (keyAction == KeyEvent.ACTION_DOWN) {
      if (textEventInterpreter != null) {
        if ((keyEvent.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == 0) {
          textEventInterpreter.setLastKeyEventTime(keyEvent.getEventTime());
        }
        textEventInterpreter.resetLastKeyDown();
      }
      InputFocusInterpreter.setLastKeyDownTime(keyEvent.getEventTime());
      if (processorScreen != null) {
        processorScreen.onKeyPressed(keyEvent);
      }
    }
    Performance perf = Performance.getInstance();
    EventId eventId = perf.onEventReceived(keyEvent);

    if (isServiceActive()) {
      if (keyComboManager == null || !keyComboManager.isFixedKeyboardScheme()) {
        handleCtrlTap(keyEvent, eventId);
      }
      if (keyAction == KeyEvent.ACTION_DOWN
          && shouldInterruptByAnyKeyEvent()
          && isFromPhysicalKeyboard(keyEvent)) {
        int effect = keyEffectOnSpeech(keyEvent);
        if (effect != KEY_KEEPS_SPEECH) {
          interruptAllFeedback(/* stopTtsSpeechCompletely= */ false);
        }
        if (effect == KEY_STOPS_SPEECH && processorScreen != null) {
          processorScreen.onSpeechStoppedByKey(keyEvent);
        }
      }
    }

    // Pass KeyEvents to Mappers, un-consumed.
    if (pipeline != null) {
      pipeline.getInterpretationReceiver().input(eventId, new Interpretation.Key(keyEvent));
    }

    for (ServiceKeyEventListener listener : keyEventListeners) {
      if (!isServiceActive() && !listener.processWhenServiceSuspended()) {
        continue;
      }

      if (!isTouchInteracting()
          && triggerModifierPressed
          && listener instanceof ProcessorVolumeStream) {
        // If either volume key is pressed with the modifier specified in the current keymap, we
        // bypass `ProcessorVolumeStream` so that `KeyComboManager` can handle them.
        continue;
      }

      if (listener.onKeyEvent(keyEvent, eventId)) {
        perf.onHandlerDone(eventId);
        return true;
      }
    }

    if (keyAction == KeyEvent.ACTION_DOWN && textEventInterpreter != null) {
      textEventInterpreter.setLastKeyDown(keyCode, keyEvent.getModifiers());
    }

    return keepCtrlFromApps(keyEvent);
  }

  private long lastKeyboardBridgeFailure;

  public boolean replayKeyboardSchemeEvent(KeyEvent event) {
    return isServiceActive() && onKeyEventInternal(event);
  }

  public void announceKeyboardScheme(String text) {
    if (pipeline != null) {
      pipeline.getFeedbackReturner().returnFeedback(
          Performance.EVENT_ID_UNTRACKED,
          Feedback.speech(text, SpeakOptions.create().setQueueMode(SpeechController.QUEUE_MODE_QUEUE)));
    }
  }

  public void announceKeyboardBridgeFailure() {
    long now = SystemClock.uptimeMillis();
    if (now - lastKeyboardBridgeFailure < 5000) return;
    lastKeyboardBridgeFailure = now;
    announceKeyboardScheme(getString(R.string.scheme_keyboard_permission_needed));
  }

  /**
   * Adjusts the focused slider, or moves the cursor a character in the focused text field, with
   * the volume keys, when the setting is on, and returns whether the key was consumed. Volume up
   * moves the cursor back and volume down moves it on. Volume keys pressed while touching the
   * screen, with the keyboard shortcut modifier, or during continuous reading keep adjusting speech
   * volume. The key up that ends a press which adjusted the slider or moved the cursor is consumed
   * too.
   */
  private boolean adjustSliderWithVolumeKey(KeyEvent keyEvent, boolean triggerModifierPressed) {
    int keyCode = keyEvent.getKeyCode();
    boolean isUp = keyCode == KeyEvent.KEYCODE_VOLUME_UP;
    if (!isUp && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
      return false;
    }
    if (keyEvent.getAction() != KeyEvent.ACTION_DOWN) {
      int use = isUp ? volumeUpKeyUse : volumeDownKeyUse;
      if (isUp) {
        volumeUpKeyUse = VOLUME_KEY_CHANGES_VOLUME;
      } else {
        volumeDownKeyUse = VOLUME_KEY_CHANGES_VOLUME;
      }
      return use != VOLUME_KEY_CHANGES_VOLUME;
    }
    // Holding the key repeats the adjustment, even if focus leaves the slider meanwhile.
    if (keyEvent.getRepeatCount() == 0) {
      int use = resolveVolumeKeyUse(triggerModifierPressed);
      if (isUp) {
        volumeUpKeyUse = use;
      } else {
        volumeDownKeyUse = use;
      }
    }
    int use = isUp ? volumeUpKeyUse : volumeDownKeyUse;
    if (use == VOLUME_KEY_CHANGES_VOLUME) {
      return false;
    }
    performVolumeKeyUse(use, isUp);
    return true;
  }

  public @Nullable Runnable lyricsVolumeTap(boolean up) {
    return LyricsSessionHost.tap(up);
  }

  /**
   * What a volume key press does with the focused control instead of changing the volume, if
   * anything: {@link #VOLUME_KEY_ADJUSTS_SLIDER} or {@link #VOLUME_KEY_MOVES_CURSOR} when the
   * matching setting is on and focus is on a slider or in a text field, and {@link
   * #VOLUME_KEY_CHANGES_VOLUME} otherwise. The volume key manager asks the same question for a
   * press it manages.
   */
  public int resolveVolumeKeyUse(boolean triggerModifierPressed) {
    int use = VOLUME_KEY_CHANGES_VOLUME;
    boolean baseCanUse =
        (volumeKeysAdjustSliders || volumeKeysMoveCursor)
            && isServiceActive()
            && !triggerModifierPressed
                && !pipeline.getActorState().getContinuousRead().isActive()
            && ringerModeAndScreenMonitor != null
            && ringerModeAndScreenMonitor.isInteractive();
    boolean canUse = baseCanUse && !isTouchInteracting();
    if (canUse
        && volumeKeysAdjustSliders
        && Role.getRole(accessibilityFocusMonitor.getSupportedAdjustableNode())
            == Role.ROLE_SEEK_CONTROL) {
      use = VOLUME_KEY_ADJUSTS_SLIDER;
    } else if (baseCanUse && volumeKeysMoveCursor) {
      AccessibilityNodeInfoCompat focus =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      if (focus != null && focus.isEditable()) {
        use = VOLUME_KEY_MOVES_CURSOR;
      }
    }
    return use;
  }

  /** Carries out a use {@link #resolveVolumeKeyUse} decided, for one press or one repeat of it. */
  public void performVolumeKeyUse(int use, boolean isUp) {
    if (use == VOLUME_KEY_MOVES_CURSOR) {
      CursorGranularity granularity =
          SelectorController.selectionGranularityOf(SelectorController.getCurrentSetting(this));
      if (granularity == null) {
        granularity = CursorGranularity.CHARACTER;
      }
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              Performance.EVENT_ID_UNTRACKED,
              Feedback.focusDirection(
                      isUp
                          ? TraversalStrategy.SEARCH_FOCUS_BACKWARD
                          : TraversalStrategy.SEARCH_FOCUS_FORWARD)
                  .setInputMode(InputModeTracker.INPUT_MODE_KEYBOARD)
                  .setGranularity(granularity));
      return;
    }
    if (use == VOLUME_KEY_ADJUSTS_SLIDER) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              Performance.EVENT_ID_UNTRACKED,
              Feedback.adjustValue(
                  isUp
                      ? Feedback.AdjustValue.Action.INCREASE_VALUE
                      : Feedback.AdjustValue.Action.DECREASE_VALUE));
    }
  }

  public void onRecordingStateChanged(boolean recording) {
    if (!recording) {
      recordingFocusGuard.stop();
      return;
    }
    AccessibilityNodeInfoCompat focus = accessibilityFocusMonitor == null ? null
        : accessibilityFocusMonitor.getAccessibilityFocus(false);
    if (focus != null) {
      recordingFocusGuard.start(focus.getWindowId());
    } else {
      AccessibilityNodeInfo root = getRootInActiveWindow();
      recordingFocusGuard.start(root == null ? -1 : root.getWindowId());
    }
  }

  public boolean shouldKeepRecordingFocus(int windowId, int sourceAction) {
    return recordingFocusGuard.blocks(windowId, sourceAction);
  }

  public void refreshCallStateMonitoring() {
    if (callStateMonitor != null) callStateMonitor.startMonitoring();
  }

  public boolean isTouchInteracting() {
    return touchVolumeState.isTouching();
  }

  public boolean wasTouchInteracting(long eventTime, boolean fallback) {
    return touchVolumeState.wasTouching(eventTime, fallback);
  }

  private void checkKeyboardCancellation(MotionEvent event) {
    if (event.getActionMasked() == MotionEvent.ACTION_CANCEL && accessibilityFocusInterpreter != null) {
      accessibilityFocusInterpreter.cancelDirectKeyboardTouch(event.getEventTime(), -1);
    }
  }

  public void onVolumeTouchMotion(MotionEvent event) {
    checkKeyboardCancellation(event);
    touchVolumeState.onMotion(event.getActionMasked(), event.getEventTime());
  }

  /**
   * Ends the touch interaction in progress, for when Android ends it without a {@link
   * AccessibilityEvent#TYPE_TOUCH_INTERACTION_END}: when touch exploration is set up again or the
   * touch is cancelled. Otherwise, until the next touch, the volume keys change speech volume only,
   * their commands and cursor movement stay off, and notifications held for the touch stay held.
   */
  private void forgetTouchInteraction(String reason) {
    forgetTouchInteraction(reason, true);
  }

  private void forgetTouchInteraction(String reason, boolean cancelKeyboard) {
    touchInteractionActive = false;
    if (cancelKeyboard && accessibilityFocusInterpreter != null) {
      accessibilityFocusInterpreter.cancelDirectKeyboardTouch(SystemClock.uptimeMillis(), -1);
    }
    if (!touchVolumeState.isTouching()) {
      flushPendingServiceFlags();
      return;
    }
    Log.i(TAG, "Touch interaction ended without its event: " + reason);
    touchVolumeState.reset();
    if (processorVolumeStream != null) {
      processorVolumeStream.forgetTouchInteraction();
    }
    NotificationReader.onTouchEnded();
    flushPendingServiceFlags();
  }

  /** Runs an action from the gesture catalog, as if it had been assigned to a gesture. */
  public void performCatalogAction(String action) {
    if (gestureController != null) {
      gestureController.performAction(action, EVENT_ID_UNTRACKED);
    }
  }

  /** Runs a command from the unified command list, including keyboard-only actions. */
  public void performUnifiedCommand(String action) {
    if (keyComboManager != null) {
      keyComboManager.performUnifiedCommand(action, EVENT_ID_UNTRACKED);
    } else {
      performCatalogAction(action);
    }
  }

  public void performCatalogAction(String action, EventId eventId) {
    if (gestureController != null) {
      gestureController.performAction(action, eventId);
    }
  }

  public boolean tryPerformCatalogAction(String action, EventId eventId) {
    return isServiceActive() && !PauseController.isPaused() && gestureController != null
        && gestureController.tryPerformAction(action, eventId);
  }

  public void performCatalogActionOnNode(
      String action, @Nullable AccessibilityNodeInfoCompat node) {
    if (gestureController != null) {
      gestureController.performMenuAction(action, EVENT_ID_UNTRACKED, node);
    }
  }

  public boolean performTwoFingerScroll(Path path, long duration) {
    return isServiceActive()
        && !PauseController.isPaused()
        && gestureController != null
        && gestureController.replayTwoFingerScroll(path, duration);
  }

  public boolean performTwoFingerScroll(Path firstPath, Path secondPath, long duration) {
    return isServiceActive()
        && !PauseController.isPaused()
        && gestureController != null
        && gestureController.replayTwoFingerScroll(firstPath, secondPath, duration);
  }

  public void performCatalogMenuAction(
      String action, @Nullable AccessibilityNodeInfoCompat originalFocus) {
    if (gestureController != null) {
      gestureController.performMenuAction(action, EVENT_ID_UNTRACKED, originalFocus);
    }
  }

  /**
   * Changes the volume a step and says the new volume as a percent, right away: the
   * accessibility volume while a finger is on the screen, the media volume otherwise. No system
   * volume panel is shown. Used for the contextual volume actions, from a gesture or from a
   * volume key Meridian manages.
   */
  public void adjustContextualVolume(boolean increase) {
    adjustContextualVolume(increase, isTouchInteracting());
  }

  public boolean isReadingContent() {
    return pipeline != null
        && (pipeline.getActorState().getContinuousRead().isActive()
            || pipeline.getActorState().getSpeechState()
                .isSpeakingOrQueuedAndNotSourceIsVolumeAnnouncement());
  }

  public boolean canAnnounceVolumeChange() {
    return VolumeFeedback.shouldAnnounce(this, isReadingContent());
  }

  public boolean shouldAdjustSpeechVolumeWhileSpeaking() {
    if (!isReadingContent()
        || !getBooleanPref(
            R.string.pref_volume_keys_adjust_speech_while_speaking_key,
            R.bool.pref_volume_keys_adjust_speech_while_speaking_default)
        || isEditingText()
        || isSliderFocused()) {
      return false;
    }
    return volumeKeyVolume().wouldAdjustSpeechVolume();
  }

  private VolumeKeyVolume volumeKeyVolume() {
    if (volumeKeyVolume == null) {
      volumeKeyVolume = new VolumeKeyVolume(this);
    }
    return volumeKeyVolume;
  }

  private boolean isEditingText() {
    AccessibilityNodeInfoCompat focus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    return focus != null
        && (focus.isEditable()
            || accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(focus) != null);
  }

  /**
   * Whether the accessibility focus is on a slider (SeekBar). Same check {@link
   * #resolveVolumeKeyUse(boolean)} uses to decide VOLUME_KEY_ADJUSTS_SLIDER, so the guard and the
   * resolution agree: on a slider the volume keys adjust the slider, never the volume — even
   * when the speech-volume option is on, and even on a quick second press while the slider's
   * spoken value is still playing. The gesture controller uses the same check to open the
   * set-value dialog instead of toggling playback when the play/pause gesture is performed
   * on a slider.
   */
  public boolean isSliderFocused() {
    return getFocusedSliderNode() != null;
  }

  /**
   * Returns the currently focused adjustable slider node, or {@code null} if accessibility focus
   * is not on a slider.
   */
  @Nullable
  public AccessibilityNodeInfoCompat getFocusedSliderNode() {
    AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getSupportedAdjustableNode();
    return (node != null && Role.getRole(node) == Role.ROLE_SEEK_CONTROL) ? node : null;
  }

  /**
   * Caches the current accessibility focus (or {@code fallbackNode} if focus is unavailable) so
   * TalkBack can restore focus to it after an overlay dialog dismisses.
   */
  public void cacheFocusForDialog(@Nullable AccessibilityNodeInfoCompat fallbackNode) {
    AccessibilityNodeInfoCompat target =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (target == null) {
      target = fallbackNode;
    }
    if (target != null && pipeline != null) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(EVENT_ID_UNTRACKED, Feedback.focus(CACHE).setTarget(target));
    }
  }

  /**
   * Instructs TalkBack to restore the cached accessibility focus on the next window transition
   * (such as when an overlay dialog closes).
   */
  /** Immediately stops full-screen monitor and cancels any pending read batches. */
  public void stopFullScreenMonitor() {
    if (fullScreenMonitor != null) {
      fullScreenMonitor.stop();
    }
  }

  public void restoreFocusOnNextWindow() {
    if (pipeline != null) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(EVENT_ID_UNTRACKED, Feedback.focus(RESTORE_ON_NEXT_WINDOW));
    }
  }

  /**
   * Sets the focused slider to the given percent of its range (0-100) and speaks the new
   * percent. Values outside the range are clamped. Used by the hold-to-edge volume-key jump.
   */
  public void setSliderToPercent(int percent) {
    setSliderToPercent(getFocusedSliderNode(), percent);
  }

  /**
   * Sets the specified slider {@code node} to the given percent of its range (0-100) and speaks
   * the new percent. Values outside the range are clamped. Used by the slider-value dialog (which
   * captures the slider node before opening so focus shifting to the dialog does not lose it) and
   * by {@link #setSliderToPercent(int)}.
   */
  public boolean setSliderToPercent(@Nullable AccessibilityNodeInfoCompat node, int percent) {
    if (node == null || !node.refresh()) {
      return false;
    }
    if (Role.getRole(node) != Role.ROLE_SEEK_CONTROL) {
      return false;
    }
    AccessibilityNodeInfoCompat.RangeInfoCompat range = node.getRangeInfo();
    if (range == null || !(range.getMax() > range.getMin())) {
      return false;
    }
    int clamped = Math.max(0, Math.min(100, percent));
    float target = range.getMin() + (range.getMax() - range.getMin()) * clamped / 100f;
    if (range.getType() == AccessibilityNodeInfoCompat.RangeInfoCompat.RANGE_TYPE_INT) {
      target = Math.round(target);
    }
    Bundle args = new Bundle();
    args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target);
    boolean volumeSlider = VolumeFeedback.isVolumeSlider(node);
    boolean announce = !volumeSlider || canAnnounceVolumeChange();
    boolean set =
        node.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args);
    if (set && announce && (!volumeSlider || canAnnounceVolumeChange())) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              EVENT_ID_UNTRACKED,
              Feedback.speech(
                  getString(R.string.template_seekbar_range, clamped),
                  volumeSlider ? VolumeFeedback.speakOptions() : SpeakOptions.create()));
    }
    return set;
  }

  /**
   * Sets the focused slider to its maximum (volume up held) or minimum (volume down held).
   * Only called by the volume-key manager, which arms it for a two-second hold while the
   * focus is on a slider.
   */
  public void jumpSliderToEdge(boolean isUp) {
    setSliderToPercent(isUp ? 100 : 0);
  }

  public void adjustSpeechVolumeWhileSpeaking(boolean increase) {
    AudioManager audioManager = getSystemService(AudioManager.class);
    if (audioManager == null) {
      return;
    }
    changeContextualVolume(audioManager, AudioManager.STREAM_ACCESSIBILITY, increase);
  }

  public void adjustUnmanagedVolumeKey(boolean increase, boolean touching, boolean repeating) {
    long nowMs = SystemClock.uptimeMillis();
    if (touching || volumeKeyVolume().isTouchAccessibilitySticky(nowMs)) {
      adjustContextualVolume(increase, true);
      return;
    }
    volumeKeyVolume().adjust(
        increase ? KeyEvent.KEYCODE_VOLUME_UP : KeyEvent.KEYCODE_VOLUME_DOWN,
        repeating,
        AudioManager.STREAM_MUSIC,
        /* showUi= */ true);
  }

  /** As {@link #adjustContextualVolume(boolean)}, with the touch state given by the caller. */
  public void adjustContextualVolume(boolean increase, boolean touching) {
    AudioManager audioManager = getSystemService(AudioManager.class);
    if (audioManager == null || pipeline == null) {
      return;
    }
    VolumeKeyVolume keyVolume = volumeKeyVolume();
    long nowMs = SystemClock.uptimeMillis();
    int stream;
    if (touching || keyVolume.isTouchAccessibilitySticky(nowMs)) {
      keyVolume.clearStickyStream();
      keyVolume.noteTouchAccessibilityAdjusted(nowMs);
      stream = AudioManager.STREAM_ACCESSIBILITY;
    } else {
      boolean accessibilitySpeaking = speechController != null && speechController.isSpeaking();
      stream =
          keyVolume.resolveContextualStreamSticky(
              AudioManager.STREAM_MUSIC,
              accessibilitySpeaking,
              nowMs);
    }
    if (stream == AudioManager.USE_DEFAULT_STREAM_TYPE) {
      audioManager.adjustSuggestedStreamVolume(
          increase ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, stream, 0);
      return;
    }
    boolean announce = canAnnounceVolumeChange();
    boolean adjusted = changeContextualVolume(audioManager, stream, increase);
    if (!adjusted) {
      if (announce && canAnnounceVolumeChange()) {
        pipeline
            .getFeedbackReturner()
            .returnFeedback(
                EVENT_ID_UNTRACKED,
                Feedback.speech(
                    getString(R.string.stream_volume_needs_access),
                    VolumeFeedback.speakOptions()));
      }
      return;
    }
    if (!announce || !canAnnounceVolumeChange()) {
      return;
    }
    int percent;
    try {
      percent = StreamVolumeControl.percent(this, stream);
    } catch (IllegalArgumentException e) {
      return;
    }
    pipeline.getFeedbackReturner().returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.speech(
            getString(R.string.template_volume_percent, percent),
            VolumeFeedback.speakOptions()));
  }

  private boolean changeContextualVolume(AudioManager audioManager, int stream, boolean increase) {
    LogUtils.d(TAG, "Contextual volume stream=%d increase=%b", stream, increase);
    prepareVolumeAdjustment(stream);
    ignoreSelfVolumeChange(stream);
    try {
      audioManager.adjustStreamVolume(
          stream,
          increase ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
          0);
    } catch (SecurityException e) {
      LogUtils.w(TAG, "Contextual volume adjustment blocked by DND for stream=%d", stream);
      return false;
    }
    if (stream == AudioManager.STREAM_ACCESSIBILITY && volumeMonitor != null) {
      volumeMonitor.storeAccessibilityStreamVolume();
    }
    return true;
  }

  @Override
  protected boolean onGesture(int gestureId) {
    return handleOnGestureById(Display.DEFAULT_DISPLAY, gestureId, -1, SystemClock.uptimeMillis());
  }

  @Override
  public boolean onGesture(AccessibilityGestureEvent accessibilityGestureEvent) {
    long callbackUptimeMs = SystemClock.uptimeMillis();
    int gestureId = accessibilityGestureEvent.getGestureId();
    if (!GestureReporter.ENABLED
        && (gestureId == GESTURE_UNKNOWN || gestureId == GestureShortcutMapping.GESTURE_PASSTHROUGH
            || gestureId == GestureShortcutMapping.GESTURE_TOUCH_EXPLORATION)) {
      return false;
    }
    long motionEnd = -1;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      var motionEvents = accessibilityGestureEvent.getMotionEvents();
      if (!motionEvents.isEmpty()) {
        motionEnd = motionEvents.get(motionEvents.size() - 1).getEventTime();
      }
    }
    if (handleOnGestureById(accessibilityGestureEvent.getDisplayId(), gestureId, motionEnd,
        callbackUptimeMs)) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              Performance.EVENT_ID_UNTRACKED, Feedback.saveGesture(accessibilityGestureEvent));
      return true;
    }
    return false;
  }

  public void onEdgeGesture(int gestureId, long motionEnd) {
    handleOnGestureById(Display.DEFAULT_DISPLAY, gestureId, motionEnd, SystemClock.uptimeMillis());
  }

  private boolean handleOnGestureById(
      int displayId, int gestureId, long motionEnd, long callbackUptimeMs) {
    if (com.google.android.accessibility.talkback.gesture.SyntheticTouches.isAssistantGesture(
        motionEnd, callbackUptimeMs)) {
      return true;
    }
    if (consumePredictiveSwipeDuplicate(gestureId, callbackUptimeMs)) {
      return true;
    }
    return handleOnGestureByIdInternal(displayId, gestureId, motionEnd, callbackUptimeMs);
  }

  private boolean handleOnGestureByIdInternal(
      int displayId, int gestureId, long motionEnd, long callbackUptimeMs) {
    if (yieldingToOtherScreenReader) {
      return false;
    }
    if (proximityFalseTouchGuard != null && proximityFalseTouchGuard.shouldBlockTouch()) {
      return true;
    }
    if ((com.google.android.accessibility.luamemory.LuaMemory.INSTANCE.isAvailable()
            && com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(
                0x0B74D2E9F136C85AL) != 0x2949C784146B2B65L)
        || com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.runtimeGateToken(
            this, 0x0B74D2E9F136C85AL) != 0x2949C784146B2B65L) return false;
    if (voiceCommandActor != null) voiceCommandActor.onUserInteraction();
    ScrollAhead.cancelAll("gesture");
    LatencyExperiments.onInput();
    if (backgroundEventGate != null) {
      backgroundEventGate.onUserInput();
    }
    if (gestureId == GESTURE_DOUBLE_TAP && isServiceActive() && !PauseController.isPaused()
        && SandflyDictation.stopTextRecording()) {
      return true;
    }
    com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.cancelPending(this);
    if (com.google.android.accessibility.talkback.taskassistant.TaskAssistant.onGesture()) {
      return true;
    }
    if (!isServiceActive() || PauseController.isPaused()) {
      return false;
    }
    if (com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.onRawGesture(gestureId)) {
      return true;
    }
    // Return before feedback, training, menus and gesture recording. Both callback overloads
    // use this entry point; ignoring an action in GestureController still reports it as handled.
    Performance perf = Performance.getInstance();
    EventId eventId = perf.onGestureEventReceived(gestureId, callbackUptimeMs);
    perf.onNavigationMotionEnd(eventId, motionEnd);
    primesController.startTimer(TimerAction.GESTURE_EVENT);

    analytics.onGesture(gestureId);

    gestureController.onGesture(gestureId, eventId);
    if (backgroundEventGate != null) backgroundEventGate.onUserInput();

    // Measure latency.
    // Preceding event handling frequently initiates a framework action, which in turn
    // cascades a focus event, which in turn generates feedback.
    perf.onHandlerDone(eventId);
    primesController.stopTimer(TimerAction.GESTURE_EVENT);
    return true;
  }

  /** The gesture settings, or null before the service has connected. */
  public @Nullable GestureShortcutMapping getGestureShortcutMapping() {
    return gestureShortcutMapping;
  }

  public void performRemoteAction(String action) {
    if (gestureController != null && action != null && !action.isEmpty()) {
      gestureController.performAction(action, Performance.EVENT_ID_UNTRACKED);
    }
  }

  public void performRemoteGesture(int gestureId) {
    if (gestureController != null && isServiceActive() && !PauseController.isPaused()) {
      gestureController.onGesture(gestureId, Performance.EVENT_ID_UNTRACKED);
    }
  }

  public void performRemoteKeyEvent(int action, int keyCode, int metaState, int unicodeChar) {
    if (!isServiceActive() || PauseController.isPaused()) {
      return;
    }
    long now = SystemClock.uptimeMillis();
    KeyEvent synthetic = new KeyEvent(now, now, action, keyCode, 0, metaState);
    if (pipeline != null) {
      pipeline.getInterpretationReceiver().input(
          Performance.EVENT_ID_UNTRACKED, new Interpretation.Key(synthetic));
    }
    for (ServiceKeyEventListener listener : keyEventListeners) {
      if (listener instanceof ProcessorVolumeStream) {
        continue;
      }
      if (listener.onKeyEvent(synthetic, Performance.EVENT_ID_UNTRACKED)) {
        return;
      }
    }
    if (action != KeyEvent.ACTION_DOWN) {
      return;
    }
    AccessibilityNodeInfo editable = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
    if (editable == null || !editable.isEditable()) {
      AccessibilityNodeInfo a11y = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
      if (a11y != null && a11y.isEditable()) {
        editable = a11y;
      } else {
        editable = null;
      }
    }
    if (editable != null) {
      CharSequence cur = editable.getText();
      String text = cur == null ? "" : cur.toString();
      if (keyCode == KeyEvent.KEYCODE_DEL) {
        if (!text.isEmpty()) {
          android.os.Bundle args = new android.os.Bundle();
          args.putCharSequence(
              AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
              text.substring(0, text.length() - 1));
          editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        }
        return;
      }
      if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          if (editable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
            return;
          }
        }
        android.os.Bundle args = new android.os.Bundle();
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text + "\n");
        editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        return;
      }
      if (unicodeChar > 0 && !Character.isISOControl(unicodeChar)) {
        android.os.Bundle args = new android.os.Bundle();
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            text + new String(Character.toChars(unicodeChar)));
        editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        return;
      }
    }
    if (gestureController == null) {
      return;
    }
    switch (keyCode) {
      case KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN ->
          gestureController.onGesture(GESTURE_SWIPE_RIGHT, Performance.EVENT_ID_UNTRACKED);
      case KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP ->
          gestureController.onGesture(GESTURE_SWIPE_LEFT, Performance.EVENT_ID_UNTRACKED);
      case KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE ->
          gestureController.performAction(getString(R.string.shortcut_value_perform_click_action), Performance.EVENT_ID_UNTRACKED);
      case KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK ->
          performGlobalAction(GLOBAL_ACTION_BACK);
      default -> {}
    }
  }

  public SpeechControllerImpl getSpeechController() {
    if (speechController == null) {
      throw new IllegalStateException("mSpeechController has not been initialized");
    }

    return speechController;
  }

  public boolean speakBrailleCell(String targetPackage, String cell) {
    TextEventFilter filter = textEventFilterForBraille;
    if (filter == null || speechController == null || TextUtils.isEmpty(targetPackage)
        || TextUtils.isEmpty(cell) || !isServiceActive()) {
      return false;
    }
    CharSequence spoken = InputTextFeedbackRules.typedTextSpeech(
        this, globalVariables, processorPhoneticLetters, cell,
        PackageManagerUtils.isTalkBackPackage(targetPackage));
    if (TextUtils.isEmpty(spoken)) {
      return false;
    }
    filter.recordSpokenBrailleCell(targetPackage, cell, SystemClock.uptimeMillis());
    speechController.speak(spoken, null, SpeakOptions.create()
        .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
        .setUtteranceGroup(SpeechController.UTTERANCE_GROUP_TEXT_SELECTION));
    return true;
  }

          public boolean isSpeaking() {
              return speechController != null && speechController.isSpeaking();
          }

  public TikTokFeedSpeech getFeedSpeech() {
    return feedSpeech;
  }

  public ProgressBarAnnouncer getProgressBarAnnouncer() {
    return progressBarAnnouncer;
  }

  public boolean setVietnameseKeyboardBounds(@Nullable Rect bounds) {
    if (directTouchController == null) return false;
    directTouchController.setVietnameseKeyboardBounds(bounds);
    return true;
  }

  public void onDirectKeyboardTouchDown() {
    if (accessibilityFocusInterpreter != null) {
      accessibilityFocusInterpreter.onDirectKeyboardTouchDown();
    }
  }

  public void onContinuedGestureTouchDown(long eventTime) {
    if (accessibilityFocusInterpreter != null
        && isServiceActive()
        && !PauseController.isPaused()
        && com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.verifyRuntimeIntegrity(this)) {
      accessibilityFocusInterpreter.onContinuedGestureTouchDown(eventTime);
    }
  }

  public void onGestureFingerReleased() {
    if (eventFilter != null) {
      eventFilter.onTouchInteractionEnded();
    }
  }

  public void cancelNavigationProbe() {
    navigationProbe.cancel();
    ScreenFeedbackManager.cancelHomeArrival();
    if (eventFilter != null) eventFilter.cancelWebAudio();
  }

  public void onWindowNavigation(long started, @Nullable EventId eventId) {
    if (!latencyExtrasEnabled || !LatencyExperiments.Feature.FAST_WINDOW_TRANSITIONS.enabled()
        || processorScreen == null || windowEventInterpreter == null || !canReadScreenMonitor()
        || yieldingToOtherScreenReader) return;
    processorScreen.onWindowCommand(started, eventId);
    if (Build.VERSION.SDK_INT >= 28) {
      navigationProbe.window(this, windowEventInterpreter.navigationWindow(), started, eventId);
    }
  }

  boolean probingWindow(int previous) {
    return windowEventInterpreter != null && windowEventInterpreter.navigationWindow() == previous
        && !yieldingToOtherScreenReader && canReadScreenMonitor();
  }

  boolean confirmWindow(int previous, int candidate, long started, EventId eventId) {
    setRootDirty(true);
    return windowEventInterpreter.confirmNavigationWindow(previous, candidate, started, eventId);
  }

  public static String navigationProbeSummary() {
    return NavigationProbe.summary();
  }

  void warmWebFocus(AccessibilityNodeInfoCompat pivot) {
    if (latencyExtrasEnabled && LatencyExperiments.Feature.ASYNC_ORDER.enabled()
        && !yieldingToOtherScreenReader && canReadScreenMonitor()
        && pivot.getWindowId() >= 0 && !pivot.isPassword() && !pivot.isEditable()) {
      navigationProbe.web(this, pivot);
    }
  }

  boolean speakWebFocusFromProbe(AccessibilityNodeInfoCompat node, long actionTime) {
    return eventFilter != null
        && isServiceActive()
        && !PauseController.isPaused()
        && !yieldingToOtherScreenReader
        && canReadScreenMonitor()
        && eventFilter.speakWebFocusFromProbe(node, actionTime);
  }

  public void playNavigationCue(@Nullable EventId eventId) {
    Performance performance = Performance.getInstance();
    if (feedbackController == null || !feedbackController.navigationFeedbackEnabled()
        || !performance.beginNavigationCue(eventId)) {
      return;
    }
    performance.onNavigationStage(eventId, "CUE_REQUEST");
    feedbackController.playCommandSound(R.raw.focus, eventId);
    feedbackController.playHaptic(R.array.view_hovered_pattern, eventId);
    performance.onNavigationStage(eventId, "CUE_DISPATCHED");
  }

  public void playScrollCue(@Nullable EventId eventId) {
    if (feedbackController == null || !feedbackController.navigationFeedbackEnabled()) {
      return;
    }
    feedbackController.playAuditoryWithoutHaptic(R.raw.scroll_tone, 1.0f, 1.0f, eventId);
  }

  public void playLongClickCue(@Nullable EventId eventId) {
    if (feedbackController == null || !feedbackController.navigationFeedbackEnabled()) {
      return;
    }
    EventTypeViewLongClickedFeedbackRule.markImmediateLongClickCue(SystemClock.uptimeMillis());
    feedbackController.playAuditory(R.raw.long_clicked, eventId);
    feedbackController.playHaptic(R.array.view_long_clicked_pattern, eventId);
  }

  public FeedbackController getFeedbackController() {
    if (feedbackController == null) {
      throw new IllegalStateException("mFeedbackController has not been initialized");
    }

    return feedbackController;
  }

  public RecentAppSwitcher getRecentAppSwitcher() {
    return recentAppSwitcher;
  }

  public VoiceActionMonitor getVoiceActionMonitor() {
    if (voiceActionMonitor == null) {
      throw new IllegalStateException("mVoiceActionMonitor has not been initialized");
    }

    return voiceActionMonitor;
  }

  public KeyComboManager getKeyComboManager() {
    return keyComboManager;
  }

  /** Returns the actor that sends AI requests, or null before initialization. */
  public @Nullable GeminiActor getGeminiActor() {
    return geminiActor;
  }

  /** Returns the controller that pauses and resumes Meridian, or null before initialization. */
  public @Nullable PauseController getPauseController() {
    return pauseController;
  }

  /** Returns the actor state. */
  public ActorState getActorState() {
    return pipeline.getActorState();
  }

  public TalkBackLabelManager getLabelManager() {
    if (labelManager == null) {
      throw new IllegalStateException("mLabelManager has not been initialized");
    }

    return labelManager;
  }

  public TalkBackAnalyticsImpl getAnalytics() {
    if (analytics == null) {
      throw new IllegalStateException("mAnalytics has not been initialized");
    }

    return analytics;
  }

  @VisibleForTesting
  public ImageCaptioner getImageCaptioner() {
    if (imageCaptioner == null) {
      throw new IllegalArgumentException("imageCaptioner has not been initialized");
    }
    return imageCaptioner;
  }

  /**
   * Obtains the shared instance of TalkBack's {@link TelevisionNavigationController} if the current
   * device is a television. Otherwise returns {@code null}.
   */
  public TelevisionNavigationController getTelevisionNavigationController() {
    return televisionNavigationController;
  }

  @VisibleForTesting
  public TextCursorTracker getTextCursorTracker() {
    return textCursorTracker;
  }

  @VisibleForTesting
  public RingerModeAndScreenMonitor getRingerModeAndScreenMonitor() {
    return ringerModeAndScreenMonitor;
  }

  @VisibleForTesting
  public GlobalVariables getGlobalVariables() {
    return globalVariables;
  }

  /**
   * Returns the mis-triggering recovery controller, or null before the service is connected.
   * Settings screens can resume in that time, such as when they are opened as Meridian restarts.
   */
  public @Nullable TalkBackExitController getTalkBackExitController() {
    if (talkBackExitController == null) {
      if (pipeline == null) {
        return null;
      }
      talkBackExitController = new TalkBackExitController(this, pipeline.getFeedbackReturner());
    }
    return talkBackExitController;
  }

  @VisibleForTesting
  IpcClientCallback getIpcClientCallback() {
    return ipcClientCallback;
  }

  /**
   * Registers the dialog to {@link RingerModeAndScreenMonitor} for screen monitor and {@link
   * DeviceConfigurationMonitor} for device orientation..
   */
  public void registerDialog(DialogInterface dialog, boolean hasEditText) {
    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.registerDialog(dialog);
    }
    if (deviceConfigurationMonitor != null
        && hasEditText
        && dialog instanceof A11yAlertDialogWrapper) {
      deviceConfigurationMonitor.setDialogWithEditText((A11yAlertDialogWrapper) dialog);
    }
  }

  /**
   * Unregisters the dialog from {@link RingerModeAndScreenMonitor} for screen monitor {@link
   * DeviceConfigurationMonitor} for device orientation.
   */
  public void unregisterDialog(DialogInterface dialog) {
    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.unregisterDialog(dialog);
    }
    if (deviceConfigurationMonitor != null) {
      deviceConfigurationMonitor.setDialogWithEditText(null);
    }
  }

  @Override
  public void onInterrupt() {
    cancelNavigationProbe();
    interruptAllFeedback(/* stopTtsSpeechCompletely= */ false);
  }

  @Override
  public boolean isAudioPlaybackActive() {
    return voiceActionMonitor.isAudioPlaybackActive();
  }

  @Override
  public boolean isMicrophoneActiveAndHeadphoneOff() {
    return voiceActionMonitor.isMicrophoneActiveAndHeadphoneOff();
  }

  @Override
  public boolean isHeldRecordingQuiet() {
    return voiceActionMonitor != null && voiceActionMonitor.isHeldRecordingQuiet();
  }

  @Override
  public boolean isRecordingQuiet() {
    return voiceActionMonitor != null && voiceActionMonitor.isRecordingQuiet();
  }

  @Override
  public boolean isSsbActive() {
    return voiceActionMonitor.isSsbActive();
  }

  @Override
  public boolean isPhoneCallActive() {
    return voiceActionMonitor.isPhoneCallActive();
  }

  @Override
  public void onSpeakingForcedFeedback() {
    voiceActionMonitor.onSpeakingForcedFeedback();
  }

  @VisibleForTesting
  public @Nullable Locale localeByName(String localeName) {
    // TODO - b/388600688: Once TTS configurations are submitted for TALKBACK, we will be able to
    // filter voices by id.
    // Prior to Q1 2025, Talkback and SelectToSpeak shared the same TTS voice policy due to both
    // being in the same package. Q1 2025 onwards, Talkback and SelectToSpeak will have separate
    // TTS voice policies so that the latter can have assistant voices without affecting the former.
    // The code below ensures that logic relying on getVoices is compatible before and after the TTS
    // configuration is submitted.
    @Nullable Set<Voice> talkbackVoices = getSpeechController().getVoices("TALKBACK");

    // Case: tts successfully calls getVoices(ttsid) and no voices found
    if (talkbackVoices != null && talkbackVoices.isEmpty()) {
      @Nullable Set<Voice> s2sVoices = getSpeechController().getVoices("SELECT_TO_SPEAK");
      // Case: tts successfully calls getVoices(ttsid) and no voices found, must not be configured
      // as a tts sub application yet, use original logic
      if (s2sVoices != null && s2sVoices.isEmpty()) {
        talkbackVoices = getSpeechController().getVoices();
      }
    }

    if (localeName == null || talkbackVoices == null) {
      return null;
    }
    Optional<Voice> result =
        talkbackVoices.stream()
            .filter(
                voice -> {
                  Set<String> features = voice.getFeatures();
                  return ((features != null)
                      && !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                      && !voice.isNetworkConnectionRequired()
                      && localeName.equals(voice.getLocale().getDisplayName()));
                })
            .findFirst();

    return result.map(Voice::getLocale).orElse(null);
  }

  @Override
  public void onTtsReady() {
    @Nullable String localeName =
        SharedPreferencesUtils.getStringPref(
            prefs, getResources(), R.string.pref_talkback_prefer_locale_key, 0);
    compositor.setUserPreferredLanguage(localeByName(localeName));
    voiceActionMonitor.onTtsReady();
  }

  // Interrupts all Talkback feedback. Stops speech from other apps if stopTtsSpeechCompletely
  // is true.
  public void interruptAllFeedback(boolean stopTtsSpeechCompletely) {
    ScreenFeedbackManager.cancelHomeArrival();
    CallAnnouncements.stopSpeech();
    if (fullScreenReadActor != null) {
      fullScreenReadActor.interrupt();
    }

    if (pipeline != null) {
      pipeline.interruptAllFeedback(stopTtsSpeechCompletely);
    }
  }

  public void interruptFullScreenReadActor() {
    if (fullScreenReadActor != null) {
      fullScreenReadActor.stopContinuousReadingMode();
    }
  }

  public void setLauncherMacroFeedbackSuppressed(boolean suppressed) {
    if (!suppressed && pipeline != null) {
      pipeline.cancelAllDelays();
    }
    if (speechController != null) {
      speechController.setFeedbackSuppressed(suppressed);
    }
    if (feedbackController != null) {
      feedbackController.setFeedbackSuppressed(suppressed);
    }
    if (suppressed) {
      interruptAllFeedback(false);
      if (feedbackController != null) {
        feedbackController.vibrateMacroStart();
      }
    }
  }

  /**
   * Resets transient and gesture-toggled modes to their safe defaults whenever Meridian starts or
   * restarts: Explore by Touch is always re-enabled, Auto-Translation is always turned off, and
   * transient gesture toggles (detailed focus mode, gesture-toggled full-screen monitor) default
   * to off, while screen curtain, arrow-key navigation, and settings-configured preferences keep
   * their saved state.
   */
  private static final String PREF_CLEANED_LEGACY_LOCALIZED_KEYS =
      "pref_cleaned_legacy_localized_keys_v1";

  private static final String[] LEGACY_LOCALIZED_BOOLEAN_PREF_KEYS = {
    "Bắt đầu hoặc kết thúc phương thức nhập bằng giọng nói",
    "Chỉnh sửa chi tiết",
    "Dịch câu vừa nói cuối cùng",
    "Dịch tự động",
    "In thống kê hiệu suất",
    "Màn hình chính",
    "Nhập bằng giọng nói",
    "Sao chép cụm từ được nói gần đây nhất",
    "Sao chép thêm",
    "Sao chép tiêu điểm hiện tại",
    "Đọc lại thông báo gần nhất",
    "Đọc từ mục được đặt tiêu điểm",
    "Ẩn hoặc hiện màn hình",
  };

  private static void cleanupLegacyLocalizedPrefKeys(SharedPreferences prefs) {
    if (prefs.getBoolean(PREF_CLEANED_LEGACY_LOCALIZED_KEYS, false)) {
      return;
    }
    java.util.Map<String, ?> all = prefs.getAll();
    SharedPreferences.Editor editor = prefs.edit();
    for (String legacyKey : LEGACY_LOCALIZED_BOOLEAN_PREF_KEYS) {
      if (all.get(legacyKey) instanceof Boolean) {
        editor.remove(legacyKey);
      }
    }
    editor.putBoolean(PREF_CLEANED_LEGACY_LOCALIZED_KEYS, true).apply();
  }

  private void resetTransientModesOnServiceStart() {
    if (prefs == null) {
      return;
    }
    prefs.edit().putBoolean(getString(R.string.pref_explore_by_touch_key), true).apply();
    com.google.android.accessibility.talkback.translation.TranslationSettings.INSTANCE.setAuto(
        prefs, false);
    FocusTextInsideItems.setOn(this, false);
    FullScreenMonitor.resetManualOnServiceStart(this);
  }

  @Override
  protected void onServiceConnected() {
    AccessibilityBindingDiagnostics.onServiceConnected();
    ExitAfterTurnOff.cancel();
    super.onServiceConnected();
    // Menus read the settings profiles on the main thread.
    SettingsProfiles.preload(this);
    AppGestures.setSystemUiActive(this::isSystemUiActive);
    EventId talkbackOnEventId =
        Performance.getInstance().onHintEventReceived(Performance.HINT_SUB_TYPE_TALKBACK_ON);

    LogUtils.v(TAG, "System bound to service.");
    primesController = new PrimesController();
    primesController.initialize(getApplication());
    primesController.startTimer(TimerAction.START_UP);

    prefs = SharedPreferencesUtils.getSharedPreferences(this);
    cleanupLegacyLocalizedPrefKeys(prefs);
    resetTransientModesOnServiceStart();
    GestureProfiles.load(prefs);
    VolumeKeyManager.migrate(this);

    if (FeatureFlagReader.usePeriodAsSeparator(getBaseContext())) {
      CompositorUtils.usePeriodAsSeparator();
    }

    initializeInfrastructure();

    // Configure logs.
    LogUtils.setTagPrefix("talkback: ");
    LogUtils.setParameterCustomizer(
        (object) -> {
          if (object instanceof AccessibilityNodeInfoCompat) {
            return AccessibilityNodeInfoUtils.toStringShort((AccessibilityNodeInfoCompat) object)
                + "    ";
          } else if (object instanceof AccessibilityNodeInfo) {
            return AccessibilityNodeInfoUtils.toStringShort((AccessibilityNodeInfo) object)
                + "    ";
          } else if (object instanceof AccessibilityEvent) {
            return AccessibilityEventUtils.toStringShort((AccessibilityEvent) object) + "    ";
          } else {
            return object;
          }
        });

    // The service must be connected before getFingerprintGestureController() is called, thus we
    // cannot initialize fingerprint gesture detection in onCreate().
    initializeFingerprintGestureCallback();

    if (otherScreenReaderMonitor != null) {
      otherScreenReaderMonitor.stop();
    }
    otherScreenReaderMonitor =
        new OtherScreenReaderMonitor(this, this::updateScreenReaderHandoff);
    otherScreenReaderMonitor.start();
    updateScreenReaderHandoff();
    resumeInfrastructure();

    updateTouchInteractionMonitor();

    // Handle any update actions.
    new TalkBackUpdateHelper(this).checkUpdate();
    Updater.startAutomaticChecks(this);
    ShizukuGrants.onServiceConnected(this);
    keyComboManager.prepareKeyboardScheme();
    ScreenElements.attach(this, () -> pipeline == null ? null : pipeline.getFeedbackReturner());
    if (SandflyAi.getFeatures() != null) {
      SandflyAi.getFeatures().onServiceConnected(this);
    }
    // Turns Meridian under its old app ID off, before this one says it is on.
    AppIdHandOver.onServiceConnected(this, () -> {});

    compositor.handleEvent(Compositor.EVENT_SPOKEN_FEEDBACK_ON, talkbackOnEventId);

    // Hides the screen after announcing that TalkBack is on, so "Screen hidden" is spoken second.
    dimScreenController.resume();

    // If the locked-boot-completed intent was fired before onServiceConnected, we queued it,
    // so now we need to run it.
    if (lockedBootCompletedPending) {
      onLockedBootCompletedInternal();
      lockedBootCompletedPending = false;
    }
    checkUnlockedBoot();

    if (startupUiGate.onServiceConnected(UserManagerCompat.isUserUnlocked(this))) {
      startStartupUi();
    }

    updateTalkBackEnabledCount();

    Intent intent = new Intent(INTENT_TALKBACK_ENABLED);
    intent.setPackage(getPackageName());
    sendBroadcast(intent);

    primesController.stopTimer(TimerAction.START_UP);
  }

  private void startStartupUi() {
    boolean shouldShowTutorial = shouldShowTutorial();

    if (shouldShowTutorial) {
      // Ignore Onboarding for the first-time user.
      if (isFirstTimeUser()) {
        OnboardingInitiator.markAllOnboardingAsShown(this);
      }
      if (skipShowingTutorialInLaunching()) {
        // Jump to training finished state if RRO overlays the skip tutorial in launching TalkBack
        // stage.
        ipcClientCallback.onTrainingFinish();
      } else {
        try {
          startActivity(
              new Intent(this, FirstRunActivity.class)
                  .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
          LogUtils.e(TAG, "Unable to start first-run tutorial: %s", e);
        }
      }
    } else {
      if (Settings.Secure.getInt(getContentResolver(), Settings.Global.DEVICE_PROVISIONED, 1)
          != 0) {
        // When the Tutorial is blocked, during the OOBE for instance, we should delay the
        // on-boarding to next TalkBack cycle.
        OnboardingInitiator.showOnboardingIfNecessary(this);
      }
    }

    if (shouldShowTutorial || FormFactorUtils.isAndroidTv()) {
      setFirstTimeUser(false);
    }
  }

  protected void setSupportClickableLinks(boolean supportClickableLinks) {
    globalVariables.setSupportClickableLinks(supportClickableLinks);
  }

  /**
   * ReturnsThe current state of the TalkBack service, or {@code INACTIVE} if the service is not
   * initialized.
   */
  public static int getServiceState() {
    final TalkBackService service = getInstance();
    if (service == null) {
      return ServiceStateListener.SERVICE_STATE_INACTIVE;
    }

    return service.serviceState;
  }

  /**
   * Whether the current TalkBackService instance is running and initialized. This method is useful
   * for testing because it can be overridden by mocks.
   */
  public boolean isInstanceActive() {
    return serviceState == ServiceStateListener.SERVICE_STATE_ACTIVE;
  }

  /** Returns{@code true} if TalkBack is running and initialized, {@code false} otherwise. */
  public static boolean isServiceActive() {
    return (getServiceState() == ServiceStateListener.SERVICE_STATE_ACTIVE);
  }

  /** Returns the active TalkBack instance, or {@code null} if not available. */
  public static @Nullable TalkBackService getInstance() {
    return instance;
  }

  /**
   * Moves accessibility focus to a node in Meridian's own active window through TalkBack's
   * pipeline so {@link AccessibilityFocusActionHistory} records the move and never triggers
   * unmatched-focus fallback speech.
   */
  public boolean focusOwnWindowTarget(
      @Nullable CharSequence targetTitle, @NonNull Rect targetBounds) {
    if (!isInstanceActive() || pipeline == null) {
      return false;
    }
    AccessibilityNodeInfo rootRaw = getRootInActiveWindow();
    if (rootRaw == null) {
      return false;
    }
    AccessibilityNodeInfoCompat root = AccessibilityNodeInfoCompat.wrap(rootRaw);
    if (!TextUtils.equals(getPackageName(), root.getPackageName())) {
      return false;
    }
    AccessibilityNodeInfoCompat match = findOwnWindowFocusTarget(root, targetTitle, targetBounds);
    if (match == null) {
      return false;
    }
    FocusActionInfo focusActionInfo =
        new FocusActionInfo.Builder()
            .setSourceAction(FocusActionInfo.SCREEN_STATE_CHANGE)
            .setInitialFocusType(FocusActionInfo.RESTORED_LAST_FOCUS)
            .build();
    return pipeline
        .getFeedbackReturner()
        .returnFeedback(
            EVENT_ID_UNTRACKED,
            Feedback.focus(match, focusActionInfo).setForceRefocus(true));
  }

  private static @Nullable AccessibilityNodeInfoCompat findOwnWindowFocusTarget(
      @NonNull AccessibilityNodeInfoCompat root,
      @Nullable CharSequence targetTitle,
      @NonNull Rect targetBounds) {
    String expectedTitle = targetTitle == null ? "" : targetTitle.toString().trim();
    boolean hasBounds = !targetBounds.isEmpty();
    if (!hasBounds && expectedTitle.isEmpty()) {
      return null;
    }
    java.util.ArrayDeque<AccessibilityNodeInfoCompat> queue = new java.util.ArrayDeque<>();
    queue.add(root);
    AccessibilityNodeInfoCompat titleFallback = null;
    Rect nodeBounds = new Rect();
    int visited = 0;
    while (!queue.isEmpty() && visited < 256) {
      AccessibilityNodeInfoCompat node = queue.poll();
      visited++;
      if (AccessibilityNodeInfoUtils.shouldFocusNode(node)) {
        if (hasBounds) {
          node.getBoundsInScreen(nodeBounds);
          if (Math.abs(nodeBounds.left - targetBounds.left) <= 8
              && Math.abs(nodeBounds.top - targetBounds.top) <= 8
              && Math.abs(nodeBounds.right - targetBounds.right) <= 8
              && Math.abs(nodeBounds.bottom - targetBounds.bottom) <= 8) {
            return node;
          }
        }
        if (titleFallback == null
            && !expectedTitle.isEmpty()
            && nodeMatchesTitle(node, expectedTitle)) {
          titleFallback = node;
        }
      }
      int childCount = node.getChildCount();
      for (int i = 0; i < childCount; i++) {
        AccessibilityNodeInfoCompat child = node.getChild(i);
        if (child != null) {
          queue.add(child);
        }
      }
    }
    return titleFallback;
  }

  private static boolean nodeMatchesTitle(
      @NonNull AccessibilityNodeInfoCompat node, @NonNull String expectedTitle) {
    CharSequence text = node.getText();
    if (text != null && expectedTitle.equals(text.toString().trim())) {
      return true;
    }
    CharSequence desc = node.getContentDescription();
    if (desc != null && expectedTitle.equals(desc.toString().trim())) {
      return true;
    }
    int childCount = node.getChildCount();
    for (int i = 0; i < childCount; i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child == null) {
        continue;
      }
      CharSequence childText = child.getText();
      if (childText != null && expectedTitle.equals(childText.toString().trim())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Keeps the volume monitor from announcing a volume change that Meridian made and has spoken
   * itself, such as in its quick settings panel.
   */
  public void ignoreSelfVolumeChange(int streamType) {
    if (volumeMonitor != null) {
      volumeMonitor.ignoreSelfAdjustment(streamType);
    }
  }

  /** Keep UI reads side-effect free even if media is temporarily attenuated. */
  public int volumeForControls(int stream, int observed) {
    return stream == AudioManager.STREAM_MUSIC && speechController != null
        ? speechController.mediaVolumeForControls(observed)
        : observed;
  }

  public void prepareVolumeAdjustment(int stream) {
    if (stream == AudioManager.STREAM_MUSIC && speechController != null) {
      speechController.prepareForMediaAdjustment();
    }
  }

  /** Initialize {@link FingerprintGestureCallback} for detecting fingerprint gestures. */
  private void initializeFingerprintGestureCallback() {
    if (fingerprintGestureCallback != null || !FeatureSupport.isFingerprintGestureSupported(this)) {
      return;
    }
    fingerprintGestureCallback =
        new FingerprintGestureCallback() {
          @Override
          public void onGestureDetected(int gesture) {
            if (isServiceActive() && !PauseController.isPaused()
                && !yieldingToOtherScreenReader && gestureController != null) {
              if (backgroundEventGate != null) backgroundEventGate.onUserInput();
              Performance perf = Performance.getInstance();
              EventId eventId = perf.onFingerprintGestureEventReceived(gesture);

              LogUtils.v(TAG, "Recognized fingerprint gesture %s", gesture);

              // TODO: Update analytics data.
              gestureController.onFingerprintGesture(gesture, eventId);

              // Measure latency.
              // Preceding event handling frequently initiates a framework action, which in turn
              // cascades a focus event, which in turn generates feedback.
              perf.onHandlerDone(eventId);
            }
          }

          @Override
          public void onGestureDetectionAvailabilityChanged(boolean available) {
            LogUtils.v(
                TAG,
                "Fingerprint gesture detection is now "
                    + (available ? "available" : "unavailable")
                    + ".");
          }
        };
  }

  /**
   * Initializes the controllers, managers, and processors. This should only be called once from
   * {@link #onServiceConnected()}.
   */
  @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
  protected void initializeInfrastructure() {
    ConcurrentNodeQueries.start();
    // TODO: we still need it keep true for TV until TouchExplore and Accessibility focus is
    // not unpaired
    // supportsTouchScreen = packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    displayMonitor = new DisplayMonitor(this);
    accessibilityEventProcessor = new AccessibilityEventProcessor(this, displayMonitor);
    feedbackController = new FeedbackController(this);
    feedbackController.setSoundHaptics(SoundVibrations.patternIds(this));
    audioDeviceRouter = new AudioDeviceRouter(this);
    audioDeviceRouter.startMonitoring();
    speechController =
        new SpeechControllerImpl(
            this,
            this,
            feedbackController,
            FeatureFlagReader.removeUnnecessarySpans(this),
            FeatureFlagReader.catchIndexOutOfBounds(this),
            "TALKBACK",
            FeatureFlagReader.hasLocalCacheCapability(this));
    com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager.INSTANCE.init(this);
    speechController.setSpeechMirrorListener(
        com.google.android.accessibility.talkback.remotecontrol.RemoteControlManager::onHostSpeech);

    bilingualParallelSpeaker = new BilingualParallelSpeaker(this);
    SpeechControllerImpl.setParallelBilingualVoice(bilingualParallelSpeaker);

    if (FeatureFlagReader.enableAggressiveChunking(this)) {
      FeedbackProcessingUtils.enableAggressiveChunking();
    }
    speechStateMonitor = new SpeechStateMonitor();
    diagnosticOverlayController = new DiagnosticOverlayControllerImpl(this);

    gestureShortcutMapping = new GestureShortcutMapping(this);

    collectionState = new CollectionState();
    earlyFocusSpeech = new EarlyFocusSpeech();
    globalVariables =
        new GlobalVariables(this, inputModeTracker, collectionState, gestureShortcutMapping);

    labelManager =
        FormFactorUtils.isAndroidTv()
            ? new StoragelessLabelManager()
            : new CustomLabelManager(this);
    addEventListener(labelManager);

    ImageCaptionStorage imageCaptionStorage = new ImageCaptionStorage();
    ImageContents imageContents =
        ImageCaptioner.supportsImageCaption(this)
            ? new ImageContents(labelManager, imageCaptionStorage)
            : new ImageContents(labelManager, /* imageCaptionStorage= */ null);

    processorPhoneticLetters = new ProcessorPhoneticLetters(this, globalVariables);
    speechController.setLetterSpeller(processorPhoneticLetters::getPhoneticForSpelling);

    compositor =
        new Compositor(
            this,
            /* speechController= */ null,
            imageContents,
            globalVariables,
            processorPhoneticLetters,
            getCompositorFlavor());
    // TODO: Make pipeline run Compositor, which returns speech feedback, no callback.

    analytics =
        new TalkBackAnalyticsImpl(
            this,
            new PeriodicDataProvider() {
              @Override
              public long getSpeechCacheSizeMb() {
                if (speechCacheController == null) {
                  return -1;
                }
                return speechCacheController.getCacheSizeMb();
              }

              @Override
              public long getSpeechCacheWindowCounts() {
                if (speechCacheController == null) {
                  return -1;
                }
                return speechCacheController.getCacheWindowCounts();
              }
            });

    focusFinder = new FocusFinder(this);

    // Construct system-monitors.
    batteryMonitor = new BatteryMonitor(this);
    statusReader = new StatusReader(this, batteryMonitor);
    callStateMonitor = new CallStateMonitor(this);
    inputMethodMonitor = new InputMethodMonitor(this);
    audioPlaybackMonitor = new AudioPlaybackMonitor(this);
    @NonNull TouchMonitor touchMonitor = new TouchMonitor();

    // Construct event-interpreters.
    screenStateMonitor = new ScreenStateMonitor(/* service= */ this, inputMethodMonitor);
    FullScreenReadInterpreter fullScreenReadInterpreter = new FullScreenReadInterpreter();
    scrollPositionInterpreter = new ScrollPositionInterpreter(feedSpeech);
    ScrollEventInterpreter scrollEventInterpreter =
        new ScrollEventInterpreter(
            audioPlaybackMonitor, touchMonitor, /* supportMultipleAutoScroll= */ true);
    scrollTicks =
        new ScrollTicks(
            feedbackController,
            getResources().getDisplayMetrics().density,
            touchMonitor::getTouchStartTime);
    scrollEventInterpreter.addListener(scrollTicks);
    ManualScrollInterpreter manualScrollInterpreter = new ManualScrollInterpreter();

    // Constructor output-actor-state.
    textCursorTracker = new TextCursorTracker();
    editTextActionHistory = new EditTextActionHistory();
    AccessibilityFocusActionHistory focusHistory = new AccessibilityFocusActionHistory(this);

    // Construct output-actors.
    AutoScrollActor scroller = new AutoScrollActor();
    accessibilityFocusMonitor =
        new AccessibilityFocusMonitor(this, focusFinder, focusHistory.reader);
    AutoScrollInterpreter autoScrollInterpreter = new AutoScrollInterpreter();

    imageCaptioner =
        new ImageCaptioner(
            this, imageCaptionStorage, accessibilityFocusMonitor, analytics, primesController);
    GeminiFunctionUtils.setImageCaptioner(imageCaptioner);
    GeminiFunctionUtils.clearSupportLocaleList();

    // TODO: ScreenState should be passed through pipeline.
    focuser =
        new FocusActor(
            this,
            focusFinder,
            screenStateMonitor.state,
            focusHistory,
            accessibilityFocusMonitor,
            globalVariables);

    userInterface = new UserInterface();
    userInterface.registerListener(focuser);

    inputDeviceMonitor = new InputDeviceMonitor(this);
    UniversalSearchActor universalSearchActor =
        new UniversalSearchActor(
            this, screenStateMonitor.state, focusFinder, labelManager, inputDeviceMonitor);

    autoScrollInterpreter.setUniversalSearchActor(universalSearchActor);

    DirectionNavigationActor directionNavigationActor =
        new DirectionNavigationActor(
            inputModeTracker,
            globalVariables,
            analytics,
            this,
            focusFinder,
            processorPhoneticLetters,
            accessibilityFocusMonitor,
            screenStateMonitor.state,
            universalSearchActor.state,
            compositor.getTextComposer());
    directionNavigationActorStateReader = directionNavigationActor.state;
    userInterface.registerListener(directionNavigationActor);
    TextEditActor editor =
        new TextEditActor(
            this,
            editTextActionHistory,
            textCursorTracker,
            directionNavigationActorStateReader,
            getSystemService(ClipboardManager.class),
            focusFinder,
            inputMethodMonitor);
    fullScreenReadActor =
        new FullScreenReadActor(
            accessibilityFocusMonitor, this, speechController, screenStateMonitor.state);
    dimScreenController =
        new DimScreenActor(this, universalSearchActor, gestureShortcutMapping, dimScreenNotifier);

    accessibilityFocusInterpreter =
        new AccessibilityFocusInterpreter(
            this, accessibilityFocusMonitor, screenStateMonitor.state, touchMonitor, analytics);

    inputFocusInterpreter =
        new InputFocusInterpreter(accessibilityFocusInterpreter, focusFinder, globalVariables);

    proximitySensorMonitor =
        new ProximitySensorMonitor(
            this,
            isClose -> {
              // Stop feedback if the user is close to proximity sensor.
              if (isClose) {
                interruptAllFeedback(/* stopTtsSpeechCompletely= */ false);
              }
            });
    proximityFalseTouchGuard = new ProximityFalseTouchGuard(this);
    proximityFalseTouchGuard.attachAsActive();

    speechLanguage = new SpeechLanguage();

    DirectionNavigationInterpreter directionNavigationInterpreter =
        new DirectionNavigationInterpreter(this);
    HintEventInterpreter hintEventInterpreter = new HintEventInterpreter(this);

    passThroughModeActor = new PassThroughModeActor(this);
    speechRateAndPitchActor = new SpeechRateAndPitchActor(this);
    ttsLogger = new TtsLogger(analytics, speechRateAndPitchActor.rateState);

    voiceCommandProcessor =
        new VoiceCommandProcessor(
            this, accessibilityFocusMonitor, selectorController, analytics, speechRateAndPitchActor);
    voiceCommandActor =
        new VoiceCommandActor(
            this,
            voiceCommandProcessor,
            analytics,
            new SpeechRecognizerPerformer(
                this, VoiceCommandActor.TURN_OFF_RECOGNITION_DELAY_MS, true));
    UiChangeEventInterpreter uiChangeEventInterpreter = new UiChangeEventInterpreter();
    addEventListener(uiChangeEventInterpreter);

    userInterface.registerListener(imageCaptioner);
    subtreeChangeEventInterpreter =
        new SubtreeChangeEventInterpreter(screenStateMonitor.state, displayMonitor);

    languageActor = new LanguageActor(this, speechLanguage);

    geminiActor =
        new GeminiActor(
            this,
            analytics,
            primesController,
            GeminiConfiguration.useAratea(this)
                ? new ArateaEndpoint(this, getApplication())
                : new GeminiRestEndpoint(
                    this,
                    BuildConfig.GEMINI_API_KEY,
                    new LocalGemmaRequestPerformer(this, this::speakOnDeviceAiProblem)),
            new AiCoreEndpoint(this));

    KeyboardActor keyboardActor = new KeyboardActor(this);

    // Construct pipeline.
    pipeline =
        new Pipeline(
            this,
            new Monitors(
                batteryMonitor,
                callStateMonitor,
                touchMonitor,
                speechStateMonitor,
                collectionState,
                earlyFocusSpeech),
            new Interpreters(
                inputFocusInterpreter,
                scrollEventInterpreter,
                manualScrollInterpreter,
                autoScrollInterpreter,
                scrollPositionInterpreter,
                new SelectionEventInterpreter(),
                accessibilityFocusInterpreter,
                fullScreenReadInterpreter,
                new StateChangeEventInterpreter(feedSpeech),
                directionNavigationInterpreter,
                hintEventInterpreter,
                voiceCommandProcessor,
                new PassThroughModeInterpreter(),
                subtreeChangeEventInterpreter,
                new AccessibilityEventIdleInterpreter(),
                uiChangeEventInterpreter,
                FeatureSupport.supportQuickNavigationToHeadsUpNotifications()
                        && FeatureFlagReader.enableQuickNavigationToHunGesture(this)
                    ? new HeadsUpNotificationEventInterpreter(this)
                    : null,
                FeatureFlagReader.enableQuickNavigationToNonmodalAlerts(this)
                    ? new NonmodalAlertEventInterpreter(this)
                    : null),
            new Mappers(this, compositor, focusFinder),
            new Actors(
                this,
                analytics,
                accessibilityFocusMonitor,
                dimScreenController,
                speechController,
                fullScreenReadActor,
                feedbackController,
                scroller,
                focuser,
                new FocusActorForScreenStateChange(
                    this, inputMethodMonitor, focusFinder, primesController),
                new FocusActorForTapAndTouchExploration(),
                directionNavigationActor,
                editor,
                labelManager,
                new NodeActionPerformer(compositor.clickFeedback()),
                new SystemActionPerformer(this),
                languageActor,
                passThroughModeActor,
                new TalkBackUIActor(this),
                speechRateAndPitchActor,
                new NumberAdjustor(this, accessibilityFocusMonitor),
                new TypoNavigator(this, editor, accessibilityFocusMonitor, textCursorTracker),
                new VolumeAdjustor(this),
                voiceCommandActor,
                new GestureReporter(this, new GestureHistory()),
                keyboardActor,
                imageCaptioner,
                universalSearchActor,
                geminiActor,
                this::requestServiceFlag,
                inputDeviceMonitor),
            proximitySensorMonitor,
            speechController,
            diagnosticOverlayController,
            compositor,
            userInterface);

    if (FeatureFlagReader.hasLocalCacheCapability(this)) {
      speechCacheController =
          new SpeechCacheController(
              this,
              speechController,
              pipeline.getInterpretationReceiver(),
              DEFAULT_MAX_CACHED_WINDOWS_SIZE,
              DEFAULT_CACHE_SUPPORT_TTS_ENGINE);
      addEventListener(speechCacheController);
    }

    accessibilityFocusInterpreter.setNavigationFeedback(pipeline.getFeedbackReturner());
    voiceCommandProcessor.setActorState(pipeline.getActorState());
    voiceCommandProcessor.setPipeline(pipeline.getFeedbackReturner());
    TutorialHooks.setFeedback(pipeline.getFeedbackReturner());

    accessibilityEventProcessor.setActorState(pipeline.getActorState());
    accessibilityEventProcessor.setAccessibilityEventIdleListener(pipeline);

    autoScrollInterpreter.setDirectionNavigationActor(directionNavigationActor);

    // TalkBack menu and Reading Controls.
    NodeMenuRuleCreator nodeMenuCreator =
        new NodeMenuRuleCreator(
            this,
            pipeline.getFeedbackReturner(),
            pipeline.getActorState(),
            accessibilityFocusMonitor,
            analytics);
    nodeMenuRuleProcessor = new NodeMenuRuleProcessor(this, nodeMenuCreator);
    globalVariables.setNodeMenuProvider(nodeMenuRuleProcessor);
    globalVariables.setAccessibilityFocusMonitor(accessibilityFocusMonitor);
    globalVariables.setNodeMenuRuleCreator(nodeMenuCreator);

    menuManager =
        new ListMenuManager(
            this,
            pipeline.getFeedbackReturner(),
            pipeline.getActorState(),
            accessibilityFocusMonitor,
            nodeMenuRuleProcessor,
            analytics);
    voiceCommandProcessor.setListMenuManager(menuManager);
    focuser.setMenuManager(menuManager);

    volumeMonitor =
        new VolumeMonitor(
            pipeline.getFeedbackReturner(), this, callStateMonitor, this::isReadingContent);
    speechController.setMediaWriteListener(volumeMonitor::noteMediaWrite);
    selectorController =
        new SelectorController(
            this,
            pipeline.getFeedbackReturner(),
            pipeline.getActorState(),
            accessibilityFocusMonitor,
            nodeMenuCreator,
            analytics,
            gestureShortcutMapping,
            compositor.getTextComposer(),
            selectorEventNotifier,
            volumeMonitor,
            collectionState);
    userInterface.registerListener(selectorController);
    voiceCommandProcessor.setSelectorController(selectorController);
    globalVariables.setSelectorController(selectorController);
    universalSearchActor.setSelectorController(selectorController);

    compositor.setSpeaker(pipeline.getSpeaker());

    touchExplorationInterpreter =
        new TouchExplorationInterpreter(inputModeTracker, this);

    if (FeatureSupport.supportMagnificationController()) {
      processorMagnification =
          new ProcessorMagnification(
              getMagnificationController(),
              globalVariables,
              compositor,
              analytics,
              FeatureSupport.supportWindowMagnification(this));
    }

    // Register AccessibilityEventListeners
    addEventListener(touchExplorationInterpreter);
    addEventListener(directionNavigationInterpreter);
    if (processorMagnification != null) {
      addEventListener(processorMagnification);
    }
    addEventListener(pipeline);

    touchExplorationInterpreter.addTouchExplorationActionListener(accessibilityFocusInterpreter);
    screenStateMonitor.addScreenStateChangeListener(accessibilityFocusInterpreter);

    screenStateMonitor.addScreenStateChangeListener(inputFocusInterpreter);

    voiceActionMonitor = new VoiceActionMonitor(this, callStateMonitor, speechStateMonitor);
    editor.setVoiceActionDelegate(voiceActionMonitor);
    accessibilityEventProcessor.setVoiceActionMonitor(voiceActionMonitor);

    keyEventListeners.add(inputModeTracker);

    keyComboManager =
        new KeyComboManager(
            this,
            pipeline.getFeedbackReturner(),
            pipeline.getActorState(),
            selectorController,
            speechRateAndPitchActor,
            menuManager,
            fullScreenReadActor,
            analytics,
            directionNavigationActorStateReader,
            batteryMonitor,
            screenStateMonitor.state,
            accessibilityFocusMonitor,
            processorPhoneticLetters,
            collectionState,
            gestureShortcutMapping);
    if (FeatureFlagReader.enableSmartBrowseMode(this)) {
      addEventListener(keyComboManager);
    }

    globalVariables.setKeyComboManager(keyComboManager);
    keyboardActor.setKeyComboManager(keyComboManager);

    ringerModeAndScreenMonitor =
        new RingerModeAndScreenMonitor(
            menuManager,
            pipeline.getFeedbackReturner(),
            callStateMonitor,
            displayMonitor,
            statusReader,
            this);
    if (speechCacheController != null) {
      ringerModeAndScreenMonitor.addScreenChangedListener(speechCacheController);
    }

    ringerModeAndScreenMonitor.addScreenChangedListener(proximitySensorMonitor);
    ringerModeAndScreenMonitor.addScreenChangedListener(proximityFalseTouchGuard);
    accessibilityEventProcessor.setRingerModeAndScreenMonitor(ringerModeAndScreenMonitor);

    headphoneStateMonitor = new HeadphoneStateMonitor(this);

    processorVolumeStream =
        new ProcessorVolumeStream(pipeline.getActorState(), this, touchInteractingIndicator);
    addEventListener(processorVolumeStream);
    keyEventListeners.add(processorVolumeStream);

    backTapCommands =
        new BackTapCommands(
            this,
            key -> {
              if (gestureController != null
                  && isServiceActive()
                  && !PauseController.isPaused()) {
                gestureController.onBackTap(key, EVENT_ID_UNTRACKED);
              }
              return Unit.INSTANCE;
            });
    addEventListener(backTapCommands);
    ringerModeAndScreenMonitor.addScreenChangedListener(
        (isInteractive, eventId) -> {
          if (!isInteractive) {
            // Android cancels the touch, which ends with no TYPE_TOUCH_INTERACTION_END.
            forgetTouchInteraction("screen off");
            com.google.android.accessibility.talkback.recognition.ScreenAssistant.stop();
            com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlService.stop(this);
          } else if (singleTapTypingController != null) {
            singleTapTypingController.onScreenInteractive();
          }
          if (backTapCommands != null) {
            backTapCommands.onScreenChanged(isInteractive);
          }
        });

    gestureController =
        new GestureController(
            this,
            pipeline.getFeedbackReturner(),
            pipeline.getActorState(),
            menuManager,
            selectorController,
            accessibilityFocusMonitor,
            accessibilityFocusInterpreter,
            gestureShortcutMapping,
            analytics,
            volumeMonitor,
            batteryMonitor,
            statusReader,
            speechRateAndPitchActor,
            speechController,
            screenStateMonitor.state,
            processorPhoneticLetters);
    selectorController.setCommandPerformer(
        (action, eventId) -> gestureController.performAction(action, eventId));

    pauseController =
        new PauseController(
            this,
            pipeline.getFeedbackReturner(),
            keyComboManager,
            new PauseController.Host() {
              @Override
              public void stopForPause() {
                if (menuManager != null) {
                  menuManager.dismissAll();
                }
                interruptFullScreenReadActor();
                clearQueues();
              }

              @Override
              public void onPausedChanged(boolean paused) {
                onPauseChanged(paused);
              }
            });

    startScripts();

    // Add event processors. These will process incoming AccessibilityEvents
    // in the order they are added.
    eventFilter =
        new EventFilter(this, compositor, touchMonitor, globalVariables, earlyFocusSpeech);
    focuser.setFocusSetListener(
        new FocusSetListener() {
          @Override
          public boolean beforeAccessibilityFocusSet(
              AccessibilityNodeInfoCompat node, FocusActionInfo info, @Nullable EventId eventId) {
            return eventFilter.speakBeforeFocusSet(
                node, info, eventId, fullScreenReadActor != null && fullScreenReadActor.isActive());
          }

          @Override
          public void onAccessibilityFocusSet(
              AccessibilityNodeInfoCompat node, FocusActionInfo info, @Nullable EventId eventId,
              long actionTime) {
            eventFilter.onAccessibilityFocusSet(
                node, info, eventId, actionTime,
                fullScreenReadActor != null && fullScreenReadActor.isActive());
          }

          @Override
          public void onAccessibilityFocusNotSet(AccessibilityNodeInfoCompat node) {
            eventFilter.onAccessibilityFocusNotSet(node);
          }
        });
    eventFilter.setTargetPredictor(directionNavigationActor);
    directionNavigationActor.setGranularityChangeListener(eventFilter::onGranularityChanged);
    eventFilter.setFingerDownSupplier(() -> touchMonitor.isUserTouchingScreen());
    eventFilter.setVoiceActionDelegate(voiceActionMonitor);
    eventFilter.setAccessibilityFocusEventInterpreter(accessibilityFocusInterpreter);
    ActorStateProvider actorStateProvider =
        new ActorStateProvider() {
          @Override
          public boolean resettingNodeCursor() {
            return globalVariables.resettingNodeCursor();
          }

          @Override
          public @Nullable ScrollActionRecord scrollState() {
            return pipeline.getActorState().getScrollerState().get();
          }

          @Override
          public @NonNull SelectionStateReader selectionState() {
            return directionNavigationActor.state;
          }

          @Override
          public EditTextActionHistory.@NonNull Provider editHistory() {
            return editTextActionHistory.provider;
          }
        };
    final TextEventHistory textEventHistory = new TextEventHistory();
    final TextEventFilter textEventFilter =
        new TextEventFilter(this, textCursorTracker, textEventHistory);
    textEventFilterForBraille = textEventFilter;
    textEventFilter.setSpokenMoveFilter(directionNavigationActor::isTextMoveSpokenFirst);
    directionNavigationActor.setTextMoveSpeaker(new FrameworkTextMoves.Speaker() {
      @Override
      public boolean canSpeak() {
        return !textEventFilter.isVoiceRecognitionActive();
      }

      @Override
      public void speak(AccessibilityEvent event, AccessibilityNodeInfoCompat node,
          TextEventInterpretation interpretation, @Nullable EventId eventId) {
        eventFilter.speakTextEvent(event, node, interpretation, eventId);
      }

      @Override
      public void stop() {
        if (speechController != null) {
          speechController.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_TEXT_SELECTION);
        }
      }
    });
    textEventInterpreter =
        new TextEventInterpreter(
            this,
            textCursorTracker,
            inputModeTracker,
            textEventHistory,
            actorStateProvider,
            voiceActionMonitor,
            editor,
            textEventFilter,
            FeatureFlagReader.cacheAndDropFrequentEvents(this),
            FeatureFlagReader.readLineWhenMoveToAdjacentLineByUpDownKey(this));
    // Event-interpreters are chained: textEventInterpreter -> hintEventInterpreter
    textEventInterpreter.addListener(hintEventInterpreter);
    processorEventQueue = new ProcessorEventQueue(eventFilter, textEventInterpreter);

    addEventListener(processorEventQueue);
    addEventListener(processorPhoneticLetters);
    addEventListener(new ProcessorEmojiTraversal(this, pipeline.getFeedbackReturner()));

    // Create window event interpreter and announcer.
    windowEventInterpreter = new WindowEventInterpreter(this, displayMonitor);
    processorScreen =
        new ScreenFeedbackManager(
            this,
            windowEventInterpreter,
            compositor.getTextComposer(),
            focusFinder,
            gestureShortcutMapping,
            pipeline.getFeedbackReturner());
    globalVariables.setWindowsDelegate(windowEventInterpreter);
    screenStateMonitor.setWindowsDelegate(windowEventInterpreter);
    addEventListener(processorScreen);

    // Monitor window transition status by registering listeners.
    if (windowEventInterpreter != null) {
      windowEventInterpreter.addListener(menuManager);
      windowEventInterpreter.addListener(screenStateMonitor);
      windowEventInterpreter.addListener(uiChangeEventInterpreter);
      windowEventInterpreter.addListener(imageCaptioner);
      directTouchController =
          new DirectTouchController(
              this, prefs, pipeline.getFeedbackReturner(), windowEventInterpreter);
      singleTapTypingController = new SingleTapTypingController(this);
      windowEventInterpreter.addListener(directTouchController);
      ringerModeAndScreenMonitor.addScreenChangedListener(directTouchController);
      displayMonitor.addDisplayStateChangedListener(directTouchController);
    }

    universalSearchManager =
        new UniversalSearchManager(
            pipeline.getFeedbackReturner(), ringerModeAndScreenMonitor, windowEventInterpreter);

    keyEventListeners.add(keyComboManager);
    serviceStateListeners.add(keyComboManager);

    deviceConfigurationMonitor = new DeviceConfigurationMonitor(compositor, this);
    deviceConfigurationMonitor.addConfigurationChangedListener(dimScreenController);
    deviceConfigurationMonitor.setMenuManager(menuManager);

    KeyboardLockMonitor keyboardLockMonitor = new KeyboardLockMonitor(compositor);
    keyEventListeners.add(keyEventListeners.indexOf(keyComboManager), keyboardLockMonitor);

    ipcClientCallback = new IpcClientCallbackImpl(this);

    talkBackExitController = new TalkBackExitController(this, pipeline.getFeedbackReturner());
    if (!hasTrainingFinishedByUser()
        || !OnboardingInitiator.hasOnboardingForNewFeaturesBeenShown(prefs, this)) {
      if (FeatureFlagReader.allowAutomaticTurnOff(this)) {
        talkBackExitController.setActorState(pipeline.getActorState());
        talkBackExitController.setTrainingState(ipcClientCallback);
        ringerModeAndScreenMonitor.addScreenChangedListener(talkBackExitController);
      }
    }

    SpellChecker.setEnabled(FeatureFlagReader.supportActiveSpellCheck(this));

    if (Build.VERSION.SDK_INT >= TelevisionNavigationController.MIN_API_LEVEL
        && FormFactorUtils.isAndroidTv()) {
      televisionNavigationController =
          new TelevisionNavigationController(
              /* service= */ this,
              accessibilityFocusMonitor,
              inputMethodMonitor,
              primesController,
              menuManager,
              pipeline.getFeedbackReturner(),
              TvNavigation.useHandlerThread(/* context= */ this));
      keyEventListeners.add(televisionNavigationController);
      televisionDPadManager = new TelevisionDPadManager(televisionNavigationController, this);
      addEventListener(televisionDPadManager);
      onTelevisionNavigationControllerInitialized(televisionNavigationController);
    }

    speechController.getFailoverTts().addListener(ttsLogger);
    analytics.onTalkBackServiceStarted();
    if (FeatureFlagReader.logEventBasedLatency(getBaseContext())) {
      eventLatencyLogger = new EventLatencyLogger(primesController, getApplicationContext(), prefs);
    }

    onTalkbackInitialized(pipeline);
    TalkbackServiceStateNotifier.getInstance().notifyTalkBackServiceStateChanged(true);
  }

  /** Called after the initialization is done. */
  protected void onTalkbackInitialized(Pipeline pipeline) {}

  @androidx.annotation.Keep
  public void setRecorderAudioTarget(String target) {
    if (audioDeviceRouter != null && target != null) {
      audioDeviceRouter.setPreferredDevice(target);
    }
  }

  @androidx.annotation.Keep
  public boolean checkSpellingActiveEditor() {
    if (pipeline == null || accessibilityFocusMonitor == null) {
      return false;
    }
    AccessibilityNodeInfoCompat focus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
    AccessibilityNodeInfoCompat editing =
        accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(focus);
    AccessibilityNodeInfoCompat target = editing != null ? editing : focus;
    if (target == null && getRootInActiveWindow() != null) {
      target = AccessibilityNodeInfoCompat.wrap(getRootInActiveWindow());
    }
    return KeyboardIntegration.checkSpellingFullField(this, target, pipeline.getFeedbackReturner());
  }

  @androidx.annotation.Keep
  public boolean navigateSpellingErrorActiveEditor(boolean next) {
    if (pipeline == null || accessibilityFocusMonitor == null) {
      return false;
    }
    AccessibilityNodeInfoCompat focus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
    AccessibilityNodeInfoCompat editing =
        accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(focus);
    AccessibilityNodeInfoCompat target = editing != null ? editing : focus;
    if (target == null && getRootInActiveWindow() != null) {
      target = AccessibilityNodeInfoCompat.wrap(getRootInActiveWindow());
    }
    return target != null
        && KeyboardIntegration.navigateToSpellingError(
            this, target, pipeline.getFeedbackReturner(), next);
  }

  /** Callback that is invoked after a {@link TelevisionNavigationController} has been set up. */
  protected void onTelevisionNavigationControllerInitialized(
      TelevisionNavigationController televisionNavigationController) {}

  @VisibleForTesting
  public WindowEventInterpreter getWindowEventInterpreter() {
    return windowEventInterpreter;
  }

  private final TouchInteractingIndicator touchInteractingIndicator =
      new TouchInteractingIndicator() {
        @Override
        public boolean isTouchInteracting() {
          return TalkBackService.this.isTouchInteracting();
        }
      };

  private final SelectorController.SelectorEventNotifier selectorEventNotifier =
      new SelectorEventNotifier() {
        @Override
        public void onSelectorSettingAnnounced(CharSequence message) {}

        @Override
        public void onSelectorGranularityAdjusted() {}
      };

  private final DimScreenNotifier dimScreenNotifier =
      new DimScreenNotifier() {
        @Override
        public void onScreenDim() {}

        @Override
        public void onScreenBright() {}
      };

  @Compositor.Flavor
  public int getCompositorFlavor() {
    if (FormFactorUtils.isAndroidTv()) {
      return Compositor.FLAVOR_TV;
    } else {
      return Compositor.FLAVOR_NONE;
    }
  }

  public UniversalSearchManager getUniversalSearchManager() {
    return universalSearchManager;
  }

  @VisibleForTesting
  public SpeechLanguage getSpeechLanguage() {
    return speechLanguage;
  }

  // Gets the user preferred locale changed using language switcher.
  public Locale getUserPreferredLocale() {
    return compositor.getUserPreferredLanguage();
  }

  // Sets the user preferred locale changed using language switcher.
  private void setUserPreferredLocale(Locale locale) {
    if (locale == null) {
      prefs.edit().remove(getString(R.string.pref_talkback_prefer_locale_key)).apply();
    } else {
      prefs
          .edit()
          .putString(getString(R.string.pref_talkback_prefer_locale_key), locale.getDisplayName())
          .apply();
    }
    compositor.setUserPreferredLanguage(locale);
  }

  public ListMenuManager getMenuManager() {
    return menuManager;
  }

  private void applyServiceInfo() {
    AccessibilityServiceInfo info = getServiceInfo();
    if (info == null) {
      LogUtils.e(TAG, "Fail to get service flag!");
      return;
    }
    if (FeatureSupport.isMultiFingerGestureSupported() && !yieldingToOtherScreenReader) {
      resetTouchExplorePassThrough();
    }
    info.flags =
        computeServiceFlags(
            info.flags,
            ExperimentalUtils.getAdditionalTalkBackServiceFlags(),
            FeatureSupport.isMultiFingerGestureSupported(),
            shouldSendGestureMotionEvents(),
            supportsTouchScreen,
            !PauseController.isPaused()
                && com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.verifyRuntimeIntegrity(this)
                && getBooleanPref(
                    R.string.pref_explore_by_touch_key, R.bool.pref_explore_by_touch_default),
            yieldingToOtherScreenReader,
            FeatureFlagReader.enableReadCurrentUrl(this)
                || com.google.android.accessibility.talkback.gesture.SmartContextGestures.isBuiltinEnabled(
                    this, "dialog"));
    if ((info.flags & AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0
        && shouldHandleDoubleTap()) {
      info.flags |= FLAG_SERVICE_HANDLES_DOUBLE_TAP;
    }
    if (includeNotImportantViewsForPackage) {
      info.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
    } else {
      info.flags &= ~AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
    }
    info.notificationTimeout = 0;
    if (BuildVersionUtils.isAtLeastQ()) {
      info.setInteractiveUiTimeoutMillis(DEFAULT_INTERACTIVE_UI_TIMEOUT_MILLIS);
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      info.setMotionEventSources(
          (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0
              ? InputDevice.SOURCE_TOUCHSCREEN
              : 0);
    }
    LogUtils.v(TAG, "Accessibility Service flag set: 0x%X", info.flags);
    setServiceInfo(info);
    forgetTouchInteraction("service flags set");
  }

  private static boolean shouldSendGestureMotionEvents() {
    return GestureReporter.ENABLED
        || (BuildVersionUtils.isAtLeastS() && Performance.getInstance().isMeasuringNavigation());
  }

  private boolean includeNotImportantViewsForPackage = false;

  /**
   * Bật động {@link AccessibilityServiceInfo#FLAG_INCLUDE_NOT_IMPORTANT_VIEWS} chỉ khi người dùng
   * đang ở trong Shopee để các thành phần đầu trang bị đánh dấu không quan trọng (thanh Tìm kiếm,
   * Giỏ hàng, Tin nhắn) xuất hiện lại trong thứ tự vuốt trái/phải bình thường mà không làm nặng
   * cây trợ năng của các ứng dụng khác.
   */
  private void updatePackageSpecificServiceFlags(@Nullable AccessibilityEvent event) {
    if (event == null) {
      return;
    }
    if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
      AccessibilityNodeInfo source = event.getSource();
      if (source != null) {
        try {
          AccessibilityWindowInfo win = source.getWindow();
          if (win != null && win.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            return;
          }
        } finally {
          source.recycle();
        }
      }
    }
    updatePackageSpecificServiceFlags(event.getPackageName());
  }

  private void updatePackageSpecificServiceFlags(@Nullable CharSequence packageName) {
    if (packageName == null
        || packageName.length() == 0
        || !isServiceActive()
        || yieldingToOtherScreenReader) {
      return;
    }
    String pkg = packageName.toString();
    if ("com.android.systemui".equals(pkg)
        || "miui.systemui.plugin".equals(pkg)
        || getPackageName().equals(pkg)) {
      return;
    }
    boolean wantIncludeNotImportant =
        com.google.android.accessibility.utils.ShopeeAccessibilityHelper.isShopeePackage(pkg)
            || com.google.android.accessibility.utils.ZaloAccessibilityHelper.isZaloPackage(pkg);
    if (touchInteractionActive) {
      // The last eligible window wins, even if it returns to the current setting.
      pendingPackageFlagsPackage = pkg;
      return;
    }
    if (wantIncludeNotImportant == includeNotImportantViewsForPackage) {
      return;
    }
    AccessibilityServiceInfo info = getServiceInfo();
    if (info == null) {
      return;
    }
    includeNotImportantViewsForPackage = wantIncludeNotImportant;
    int flag = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
    int updatedFlags = wantIncludeNotImportant ? (info.flags | flag) : (info.flags & ~flag);
    if (updatedFlags != info.flags) {
      info.flags = updatedFlags;
      setServiceInfo(info);
      LogUtils.d(
          TAG,
          "Updated FLAG_INCLUDE_NOT_IMPORTANT_VIEWS=%s for %s",
          wantIncludeNotImportant,
          pkg);
    }
  }

  public void updateNavigationMotionReporting() {
    if (!BuildVersionUtils.isAtLeastS() || !isServiceActive() || yieldingToOtherScreenReader) {
      return;
    }
    AccessibilityServiceInfo info = getServiceInfo();
    if (info == null) {
      return;
    }
    int motionFlag = AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS;
    int updatedFlags = shouldSendGestureMotionEvents() ? info.flags | motionFlag : info.flags & ~motionFlag;
    if (updatedFlags != info.flags) {
      info.flags = updatedFlags;
      setServiceInfo(info);
      forgetTouchInteraction("touch exploration set up again");
    }
  }

  @VisibleForTesting
  static int computeServiceFlags(
      int flags,
      int additionalFlags,
      boolean multiFingerGestureSupported,
      boolean sendMotionEvents,
      boolean supportsTouchScreen,
      boolean exploreByTouch,
      boolean competingScreenReaderEnabled,
      boolean readCurrentUrlEnabled) {
    flags |= additionalFlags;
    if (competingScreenReaderEnabled) {
      flags &= ~COMPETING_READER_INPUT_FLAGS;
    }
    boolean touchExplorationActive =
        supportsTouchScreen && exploreByTouch && !competingScreenReaderEnabled;
    if (multiFingerGestureSupported && touchExplorationActive) {
      flags |=
          AccessibilityServiceInfo.FLAG_REQUEST_MULTI_FINGER_GESTURES
              | AccessibilityServiceInfo.FLAG_REQUEST_2_FINGER_PASSTHROUGH;
    } else {
      flags &=
          ~(AccessibilityServiceInfo.FLAG_REQUEST_MULTI_FINGER_GESTURES
              | AccessibilityServiceInfo.FLAG_REQUEST_2_FINGER_PASSTHROUGH);
    }
    if (sendMotionEvents && touchExplorationActive) {
      flags |= AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS;
    } else {
      flags &= ~AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS;
    }
    // Ensure the initial touch exploration request mode is correct.
    if (touchExplorationActive) {
      flags |= AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
    } else {
      flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
    }
    // Required for the "read current URL" keyboard shortcut. It uses getViewIdResourceName() in
    // its implementation, which requires this flag to be set.
    if (readCurrentUrlEnabled) {
      flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
    }
    flags &= ~FLAG_SERVICE_HANDLES_DOUBLE_TAP;
    return flags;
  }

  private void applyServiceInfoWithTouchExplorationToggle() {
    AccessibilityServiceInfo info = getServiceInfo();
    if (info == null
        || (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) == 0) {
      applyServiceInfo();
      return;
    }
    info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
    setServiceInfo(info);
    applyServiceInfo();
  }

  /**
   * Registers listeners, sets service info, loads preferences. This should be called from {@link
   * #onServiceConnected} and when TalkBack resumes from a suspended state.
   */
  private void resumeInfrastructure() {
    com.google.android.accessibility.talkback.aitts.AiVoiceModels.openVoicePack(this);

    LogUtils.setLogFile(LogUtils.defaultLogFile(this));
    // Load debug-log preference early, so that we can log it and use it during startup.
    reloadDebugLog();
    // Log meta-data about service, disregarding debug-log pref, in 1 line for easy log filtering.
    if (Log.isLoggable(TAG, Log.INFO)) {
      Log.i(
          TAG,
          "resumeInfrastructure() android Build.VERSION.SDK_INT="
              + Build.VERSION.SDK_INT
              + " talkback getVersionName="
              + PackageManagerUtils.getVersionName(this)
              + " debugLog="
              + getBooleanPref(R.string.pref_debug_log_key, R.bool.pref_debug_log_default)
              + " System preload="
              + com.google.android.accessibility.utils.BuildConfig.IS_SYSTEM_PRELOAD
              + " utils.BuildConfig.DEBUG="
              + com.google.android.accessibility.utils.BuildConfig.DEBUG);
    }

    LogUtils.i(
        TAG,
        "System preload=%s",
        com.google.android.accessibility.utils.BuildConfig.IS_SYSTEM_PRELOAD);

    if (isServiceActive()) {
      LogUtils.e(TAG, "Attempted to resume while not suspended");
      return;
    }

    setServiceState(ServiceStateListener.SERVICE_STATE_ACTIVE);
    stopForeground(true);

    applyServiceInfo();
    updateExtendedGestures();

    if (windowEventInterpreter != null) {
      // The windows open before the service started don't appear at the next window event.
      windowEventInterpreter.initializeRoles();
    }

    if (callStateMonitor != null) {
      callStateMonitor.startMonitoring();
    }

    // If we need to show the tutorial, we will ask permission after completing it.
    if (!shouldShowTutorial()) {
      NotificationUtils.requestPostNotificationPermissionIfNeeded(this);
    }

    if (voiceActionMonitor != null) {
      voiceActionMonitor.onResumeInfrastructure();
    }

    if (inputMethodMonitor != null) {
      inputMethodMonitor.onResumeInfrastructure();
    }

    if (audioPlaybackMonitor != null) {
      audioPlaybackMonitor.onResumeInfrastructure();
    }

    if (displayMonitor != null) {
      displayMonitor.startMonitoring();
    }

    if (accessibilityEventProcessor != null) {
      accessibilityEventProcessor.onResumeInfrastructure();
    }

    if (subtreeChangeEventInterpreter != null) {
      subtreeChangeEventInterpreter.onResumeInfrastructure();
    }

    if (windowEventInterpreter != null) {
      windowEventInterpreter.onResumeInfrastructure();
    }

    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.startMonitoring(this);
    }

    if (headphoneStateMonitor != null) {
      headphoneStateMonitor.startMonitoring();
    }

    if (volumeMonitor != null) {
      ContextCompat.registerReceiver(
          this, volumeMonitor, volumeMonitor.getFilter(), RECEIVER_EXPORTED);
      if (FeatureSupport.hasAccessibilityAudioStream(this)) {
        // Cache the initial volume in case that the volume is never changed during runtime.
        volumeMonitor.cacheAccessibilityStreamVolume();
      }
    }

    if (batteryMonitor != null) {
      ContextCompat.registerReceiver(
          this, batteryMonitor, batteryMonitor.getFilter(), RECEIVER_EXPORTED);
    }

    if (statusReader != null) {
      statusReader.start();
    }

    if (labelManager != null) {
      labelManager.onResume(/* context= */ this);
    }

    prefs.registerOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    prefs.registerOnSharedPreferenceChangeListener(analytics);

    if (processorMagnification != null) {
      processorMagnification.onResumeInfrastructure();
    }

    if ((fingerprintGestureCallback != null) && (getFingerprintGestureController() != null)) {
      getFingerprintGestureController()
          .registerFingerprintGestureCallback(fingerprintGestureCallback, null);
    }

    // Gives a name of its own to any voice profile that a damaged setting left without one, before
    // anything says it.
    VoiceProfileNames.saveNames(this, prefs);
    // Moves the keyboard echo out of the verbosity presets.
    KeyboardEchoSettings.migrate(this, prefs);
    // Combines the two window name switches into the Window names setting.
    WindowNamesSetting.migrate(prefs, getResources());
    migrateAutoImageCaptioningOff(prefs);
    com.google.android.accessibility.talkback.assistantvoice.AssistantAudioChannelMigration.ensureMigrated(prefs);
    // Verbosity's switch for notifications with the screen off became the Notifications one.
    NotificationSettings.migrateScreenOff(
        prefs,
        VerbosityPreferences.getPreferenceValueBool(
            prefs,
            getResources(),
            getString(R.string.pref_screenoff_key),
            getResources().getBoolean(R.bool.pref_screenoff_default)));
    VoiceProfiles.moveReadingControl(
        prefs,
        getString(R.string.pref_selector_voice_profile_moved_key),
        getString(R.string.pref_selector_switch_tts_engine_key),
        getString(R.string.pref_selector_voice_profile_key),
        getString(R.string.pref_current_selector_setting_key),
        getString(R.string.selector_switch_tts_engine),
        getString(R.string.selector_voice_profile));
    armPendingLiveReapply();
    reloadPreferences();
    if (backTapCommands != null) {
      backTapCommands.setAllowed(!PauseController.isPaused() && !yieldingToOtherScreenReader);
    }

    inputFocusInterpreter.initLastEditableFocusForGlobalVariables();

    if (eventLatencyLogger != null) {
      Performance.getInstance().addLatencyTracker(eventLatencyLogger);
      speechController.getFailoverTts().addListener(eventLatencyLogger);
    }
    IpcService.setClientCallback(ipcClientCallback);
  }

  @Override
  public void unregisterReceiver(BroadcastReceiver receiver) {
    try {
      if (receiver != null) {
        super.unregisterReceiver(receiver);
      }
    } catch (IllegalArgumentException e) {
      LogUtils.e(
          TAG,
          "Do not unregister receiver as it was never registered: "
              + receiver.getClass().getSimpleName());
    }
  }

  private void unregisterReceivers(BroadcastReceiver... receivers) {
    if (receivers == null) {
      return;
    }
    for (BroadcastReceiver receiver : receivers) {
      unregisterReceiver(receiver);
    }
  }

  /**
   * Suspends components, unloads preferences, and unregisters listeners. This should be called from
   * {@link #onDestroy}.
   */
  private void suspendInfrastructure() {
    if (menuManager != null) {
      menuManager.dismissAll();
    }
    if (extendedGesturesController != null) extendedGesturesController.stop();
    stopTouchInteractionMonitor();
    if (floatingKeysController != null) floatingKeysController.stop();
    if (!isServiceActive()) {
      LogUtils.e(TAG, "Attempted to suspend while already suspended");
      return;
    }

    setServiceState(ServiceStateListener.SERVICE_STATE_SHUTTING_DOWN);

    if (backTapCommands != null) {
      backTapCommands.setAllowed(false);
    }

    if (displayMonitor != null) {
      displayMonitor.stopMonitoring();
    }

    if (accessibilityEventProcessor != null) {
      accessibilityEventProcessor.onSuspendInfrastructure();
    }

    if (subtreeChangeEventInterpreter != null) {
      subtreeChangeEventInterpreter.onSuspendInfrastructure();
    }

    FocusProcessorForLogicalNavigation.clearNativeScrollPosition();
    systemUiActiveForGestures = null;
    if (accessibilityFocusInterpreter != null) {
      accessibilityFocusInterpreter.onSuspendInfrastructure();
    }

    if (windowEventInterpreter != null) {
      windowEventInterpreter.onSuspendInfrastructure();
    }

    if (callStateMonitor != null) {
      callStateMonitor.stopMonitoring();
    }

    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.stopMonitoring(this);
    }

    if (voiceActionMonitor != null) {
      voiceActionMonitor.onSuspendInfrastructure();
    }

    if (audioPlaybackMonitor != null) {
      audioPlaybackMonitor.onSuspendInfrastructure();
    }

    if (inputMethodMonitor != null) {
      inputMethodMonitor.onSuspendInfrastructure();
    }

    dimScreenController.suspend();

    interruptAllFeedback(/* stopTtsSpeechCompletely */ false);

    // Some apps depend on these being set to false when TalkBack is disabled.
    if (supportsTouchScreen) {
      requestTouchExploration(false);
    }

    prefs.unregisterOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    prefs.unregisterOnSharedPreferenceChangeListener(analytics);
    // Profiles used in apps and contexts don't apply while Meridian is off.
    SettingsProfiles.onServiceStopped(this);

    unregisterReceivers(batteryMonitor, volumeMonitor);

    if (statusReader != null) {
      statusReader.stop();
    }

    if (labelManager != null) {
      labelManager.onSuspend(/* context= */ this);
    }

    if (volumeMonitor != null) {
      volumeMonitor.releaseControl();
      volumeMonitor.clearVolumeChangedListener();
    }

    if (headphoneStateMonitor != null) {
      headphoneStateMonitor.stopMonitoring();
    }

    // Remove any pending notifications that shouldn't persist.
    final NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    nm.cancelAll();

    if (processorMagnification != null) {
      processorMagnification.onSuspendInfrastructure();
    }

    if ((fingerprintGestureCallback != null) && (getFingerprintGestureController() != null)) {
      getFingerprintGestureController()
          .unregisterFingerprintGestureCallback(fingerprintGestureCallback);
    }

    if (FeatureSupport.isFingerprintGestureSupported(this)) {
      requestServiceFlag(AccessibilityServiceInfo.FLAG_REQUEST_FINGERPRINT_GESTURES, false);
    }

    TalkbackServiceStateNotifier.getInstance().notifyTalkBackServiceStateChanged(false);

    if (eventLatencyLogger != null) {
      Performance.getInstance().removeLatencyTracker(eventLatencyLogger);
      speechController.getFailoverTts().removeListener(eventLatencyLogger);
    }

    IpcService.setClientCallback(null);
  }

  /** Shuts down the infrastructure in case it has been initialized. */
  protected void shutdownInfrastructure() {
    if (backgroundEventGate != null) {
      backgroundEventGate.clear();
    }
    setServiceState(ServiceStateListener.SERVICE_STATE_SHUTTING_DOWN);
    // we put it first to be sure that screen dimming would be removed even if code below
    // will crash by any reason. Because leaving user with dimmed screen is super bad
    // We check the instance against null to prevent the premature service destroy (aka destroy
    // before connected).
    if (dimScreenController != null) {
      dimScreenController.shutdown();
    }

    // The saved reading order holds nodes, which would outlive the service and could be reused,
    // stale, when Meridian is turned on again.
    ConcurrentNodeQueries.shutdown();
    AsyncTraversalOrder.cancel();
    TraversalTreeCache.setOrderClearedListener(null);
    TraversalTreeCache.clear("shutdown");
    ClickFeedback.clear();
    if (selectorController != null) {
      selectorController.shutdown();
    }

    if (fullScreenReadActor != null) {
      fullScreenReadActor.shutdown();
    }

    if (labelManager != null) {
      labelManager.shutdown();
    }

    if (imageCaptioner != null) {
      imageCaptioner.shutdown();
    }

    if (proximitySensorMonitor != null) {
      proximitySensorMonitor.shutdown();
    }
    if (proximityFalseTouchGuard != null) {
      proximityFalseTouchGuard.shutdown();
    }
    if (ringerModeAndScreenMonitor != null) {
      ringerModeAndScreenMonitor.shutdown();
    }
    if (backTapCommands != null) {
      backTapCommands.shutdown();
    }
    if (feedbackController != null) {
      feedbackController.shutdown();
    }
    EmojiSpeech.release();
    if (audioDeviceRouter != null) {
      audioDeviceRouter.shutdown();
      audioDeviceRouter = null;
    }
    if (keyComboManager != null) {
      keyComboManager.shutdown();
    }
    if (pipeline != null) {
      pipeline.shutdown();
    }
    if (shouldLogAliveTime()) {
      analytics.sendAliveTimeLog();
    }
    if (speechController != null) {
      speechController.getFailoverTts().removeListener(ttsLogger);
    }
    if (analytics != null) {
      analytics.onTalkBackServiceStopped();
    }
  }

  /** Called on any thread when a two-finger drag is passed to the app. */
  public void onDragStarted() {
    if (scrollTicks != null) {
      scrollTicks.onDragStarted();
    }
  }

  /** Returns the windows on the display, from top to bottom. */
  @RequiresApi(Build.VERSION_CODES.R)
  public List<AccessibilityWindowInfo> getWindowsOnDisplay(int displayId) {
    List<AccessibilityWindowInfo> windows = getWindowsOnAllDisplays().get(displayId);
    return windows == null ? ImmutableList.of() : windows;
  }

  /**
   * Adds an event listener.
   *
   * @param listener The listener to add.
   */
  public void addEventListener(AccessibilityEventListener listener) {
    accessibilityEventProcessor.addAccessibilityEventListener(listener);
  }

  /**
   * Posts a {@link Runnable} to removes an event listener. This is safe to call from inside {@link
   * AccessibilityEventListener#onAccessibilityEvent(AccessibilityEvent, EventId)}.
   *
   * @param listener The listener to remove.
   */
  public void postRemoveEventListener(final AccessibilityEventListener listener) {
    accessibilityEventProcessor.postRemoveAccessibilityEventListener(listener);
  }

  /** Returns a boolean preference by resource id. */
  private boolean getBooleanPref(int prefKeyResId, int prefDefaultResId) {
    return SharedPreferencesUtils.getBooleanPref(
        prefs, getResources(), prefKeyResId, prefDefaultResId);
  }

  /**
   * When the device supports {@link AccessibilityService#setAnimationScale(float)}, system will
   * determine to disable animation feature when TalkBack is on, and resume it after TalkBack is
   * off.
   *
   * @param enable {@code false} to request the disable of animation, and {@code true} to resume the
   *     animation.
   */
  private void enableAnimation(boolean enable) {
    if (!FeatureSupport.supportsServiceControlOfGlobalAnimations()) {
      return;
    }
    if (enable) {
      if (prefs.contains(getString(R.string.pref_previous_global_window_animation_scale_key))) {
        float scale =
            SharedPreferencesUtils.getFloatFromStringPref(
                prefs,
                getResources(),
                R.string.pref_previous_global_window_animation_scale_key,
                R.string.pref_window_animation_scale_default);
        if (scale > ANIMATION_OFF && SettingsUtils.isAnimationDisabled(this)) {
          // Resume animation when the record value is meaningful (greater than zero);
          setAnimationScale(scale);
        }
        prefs
            .edit()
            .remove(getString(R.string.pref_previous_global_window_animation_scale_key))
            .apply();
      }
    } else {
      if (!SettingsUtils.isAnimationDisabled(this)) {
        prefs
            .edit()
            .putString(
                getString(R.string.pref_previous_global_window_animation_scale_key),
                Float.toString(
                    Settings.Global.getFloat(
                        getContentResolver(), Settings.Global.WINDOW_ANIMATION_SCALE, 1)))
            .apply();
      }
      // Disable animation;
      setAnimationScale(ANIMATION_OFF);
    }
  }

  /** Reloads service preferences. */
  protected void reloadPreferences() {
    reloadPreferences(null);
  }

  // TODO: handle the needed preference changes for the specified keys.
  /**
   * Reloads service preferences by the specified key change. If the key is null, it would reload
   * all the preferences.
   */
  protected void reloadPreferences(@Nullable String key) {
    if (key != null
        && ("pref_current_selector_setting_key".equals(key)
            || "pref_selector_navigation_last_items".equals(key)
            || "update_last_check_time".equals(key)
            || key.startsWith("pref_selector_navigation_last_"))) {
      return;
    }
    LatencyExperiments.load(prefs);
    if (LatencyExperiments.Feature.TRACE.key.equals(key)) {
      com.google.android.accessibility.talkback.report.LatencyMeasurementSession.reset();
    }
    if (!LatencyExperiments.Feature.ASYNC_ORDER.enabled()) AsyncTraversalOrder.cancel();
    if (key != null && key.startsWith("pref_latency_")) PreparedFocusSpeech.clear();
    final Resources res = getResources();

    LogUtils.v(
        TAG,
        "TalkBackService.reloadPreferences() debugLog=%s, key=%s",
        getBooleanPref(R.string.pref_debug_log_key, R.bool.pref_debug_log_default),
        key);

    String windowNames = MeridianNavigationPreferencesRouter.apply(
        this,
        prefs,
        res,
        windowEventInterpreter != null ? this::enableAnimation : null);
    latencyExtrasEnabled =
        !getBooleanPref(
            R.string.pref_disable_latency_extras_key,
            R.bool.pref_disable_latency_extras_default);
    EventFilter.setLatencyExtrasEnabled(latencyExtrasEnabled);
    LatencyExperiments.setPreparationAllowed(latencyExtrasEnabled);
    WindowNodePrefetcher.setEnabled(latencyExtrasEnabled);
    if (speechController != null) speechController.getFailoverTts().refreshNavigationCache(key);
    EventFilter.setPreparedSpeechOptions(
        prefs.getBoolean("pref_prepare_adjacent_speech", /* defValue= */ true),
        prefs.getBoolean("pref_prepare_second_ahead_speech", /* defValue= */ true));
    boolean pinnedLatencyEnabled =
        !getBooleanPref(
            R.string.pref_disable_latency_pinned_key,
            R.bool.pref_disable_latency_pinned_default);
    SpeechControllerImpl.setPinnedLatencyEnabled(pinnedLatencyEnabled);
    boolean splitControlSpeech = prefs.getBoolean("pref_split_control_speech", false);
    if (FailoverTextToSpeech.splitAtFirstSeparatorEnabled != splitControlSpeech) {
      PreparedFocusSpeech.clear();
    }
    FailoverTextToSpeech.splitAtFirstSeparatorEnabled = splitControlSpeech;
    RoleDescriptionExtractor.setSplitControlSpeechEnabled(splitControlSpeech);
    ProcessorEventQueue.setFocusPriorityEnabled(pinnedLatencyEnabled);
    ProcessorEventQueue.setProcessingLevel(
        prefs.getString("pref_event_processing_level", "low"));
    if (backgroundEventGate != null) {
      backgroundEventGate.setProcessingLevel(ProcessorEventQueue.getProcessingLevel());
      backgroundEventGate.setInteractionPriorityEnabled(pinnedLatencyEnabled);
      updateAccessibilityEventSubscriptions(backgroundEventGate.subscribedEventTypes());
    }
    LowLatencyAudio.setSmallBufferEnabled(
        prefs.getBoolean(LowLatencyAudio.PREF_SMALL_AUDIO_BUFFER, false));
    AccessibilityFocusMonitor.setFocusFetchReuseEnabled(pinnedLatencyEnabled);
    boolean orderCacheEnabled = prefs.getBoolean("pref_order_cache", true);
    TraversalTreeCache.setEnabled(orderCacheEnabled);
    TraversalTreeCache.setRegionGraceEnabled(orderCacheEnabled && pinnedLatencyEnabled);
    TraversalTreeCache.setBurstLiveAnswerEnabled(orderCacheEnabled && pinnedLatencyEnabled);
    TraversalStrategyUtils.setSpeakingNodesCacheFilterEnabled(pinnedLatencyEnabled);

    // If performance statistics changing enabled setting... clear collected stats.
    boolean performanceEnabled =
        getBooleanPref(R.string.pref_debug_log_key, R.bool.pref_debug_log_default);
    Performance performance = Performance.getInstance();
    if (performance.getComputeStatsEnabled() != performanceEnabled) {
      performance.clearRecentEvents();
      performance.clearAllStats();
      TraversalTreeCache.resetOrderCacheStats();
      EventProcessingStats.reset();
      performance.setComputeStatsEnabled(performanceEnabled);
    }

    diagnosticOverlayController.setLogOverlayEnabled(false);

    accessibilityEventProcessor.setSpeakWhenScreenOff(NotificationSettings.readsWhenScreenOff(prefs));
    if (speechController != null) {
      speechController.setKeepScreenOnWhileSpeaking(
          prefs.getBoolean(getString(R.string.pref_keep_screen_on_while_speaking_key), true));
    }

    accessibilityEventProcessor.setDumpEventMask(
        getBooleanPref(R.string.pref_debug_log_key, R.bool.pref_debug_log_default)
            ? AccessibilityEvent.TYPES_ALL_MASK
            : 0);

    proximitySensorMonitor.reloadSilenceOnProximity();
    if (proximityFalseTouchGuard != null) {
      proximityFalseTouchGuard.reloadPreferences(prefs);
    }
    com.google.android.accessibility.utils.RedundantElementFilter.configure(
        getBooleanPref(
            R.string.pref_filter_small_unlabeled_nodes_key,
            R.bool.pref_filter_small_unlabeled_nodes_default),
        getBooleanPref(
            R.string.pref_filter_web_decorative_images_key,
            R.bool.pref_filter_web_decorative_images_default),
        getBooleanPref(
            R.string.pref_filter_web_strict_key,
            R.bool.pref_filter_web_strict_default),
        res.getDisplayMetrics().density);
    if (key == null
        || getString(R.string.pref_debug_log_key).equals(key)
        || getString(R.string.pref_log_level_key).equals(key)) {
      reloadDebugLog();
    }

    globalVariables.setIsDndEnabled(SettingsUtils.getDoNotDisturbState(this) > 0);
    globalVariables.setSpeakNotifications(
        getBooleanPref(
            R.string.pref_speak_notifications_key, R.bool.pref_speak_notifications_default));

    final boolean useSingleTap =
        getBooleanPref(R.string.pref_single_tap_key, R.bool.pref_single_tap_default);
    globalVariables.setUseSingleTap(useSingleTap);
    accessibilityFocusInterpreter.setSingleTapEnabled(useSingleTap);
    int typingMethod =
        SharedPreferencesUtils.getIntFromStringPref(
            prefs,
            res,
            R.string.pref_typing_confirmation_key,
            R.string.pref_typing_confirmation_default);
    if (typingMethod == FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING
        && !FeatureSupport.supportPassthrough()) {
      typingMethod = FocusProcessorForTapAndTouchExploration.LIFT_TO_TYPE;
    }
    accessibilityFocusInterpreter.setTypingMethod(typingMethod);
    boolean isSingleTapToType =
        typingMethod == FocusProcessorForTapAndTouchExploration.SINGLE_TAP_TO_TYPE;
    if (passThroughModeActor != null) {
      passThroughModeActor.setGesturePassthroughOwnedExternally(isSingleTapToType);
    }
    if (singleTapTypingController != null) {
      singleTapTypingController.setEnabled(isSingleTapToType);
    }
    accessibilityFocusInterpreter.setTypingLongPressDurationMs(
        SharedPreferencesUtils.getIntFromStringPref(
            prefs,
            res,
            R.string.pref_typing_long_press_duration_key,
            R.string.pref_typing_long_press_duration_default));
    globalVariables.setTypingMethod(accessibilityFocusInterpreter.getTypingMethod());

    applyTouchExplorationPreference();

    if (FeatureSupport.isMultiFingerGestureSupported() && !yieldingToOtherScreenReader) {
      resetTouchExplorePassThrough();
    }

    updateExtendedGestures();

    voiceCommandProcessor.setEchoRecognizedTextEnabled(
        getBooleanPref(
            R.string.pref_echo_recognized_text_speech_key,
            R.bool.pref_echo_recognized_text_default));

    // Reload speech preferences.
    pipeline.setOverlayEnabled(
        getBooleanPref(R.string.pref_tts_overlay_key, R.bool.pref_tts_overlay_default));

    pipeline.setUseIntonation(
        VerbosityPreferences.getPreferenceValueBool(
            prefs,
            res,
            res.getString(R.string.pref_intonation_key),
            res.getBoolean(R.bool.pref_intonation_default)));
    pipeline.setUsePunctuation(
        getBooleanPref(R.string.pref_punctuation_key, R.bool.pref_punctuation_default));
    pipeline.setPunctuationVerbosity(
        Integer.parseInt(
            SharedPreferencesUtils.getStringPref(
                prefs,
                res,
                R.string.pref_punctuation_verbosity,
                R.string.pref_punctuation_verbosity_default)));
    EmojiSpeech.setMode(
        this,
        SharedPreferencesUtils.getStringPref(
            prefs, res, R.string.pref_emoji_speech_key, R.string.pref_emoji_speech_default));
    EmojiSpeech.setRepeatCount(
        Integer.parseInt(
            SharedPreferencesUtils.getStringPref(
                prefs,
                res,
                R.string.pref_emoji_repeat_count_key,
                R.string.pref_emoji_repeat_count_default)));

    int formattingOptions = TextFormattingUtils.OPTION_NONE;
    int formattingFeedbackMode = TextFormattingUtils.FEEDBACK_MODE_NONE;
    boolean enableInlineSettings = false;
    if (FeatureFlagReader.enableTextFormattingInline(getApplicationContext())
        && enableInlineSettings) {
      if (getBooleanPref(
          R.string.pref_text_formatting_option_bold_key,
          R.bool.pref_text_formatting_option_bold_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_BOLD;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_italic_key,
          R.bool.pref_text_formatting_option_italic_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_ITALIC;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_underline_key,
          R.bool.pref_text_formatting_option_underline_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_UNDERLINE;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_strikethrough_key,
          R.bool.pref_text_formatting_option_strikethrough_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_STRIKETHROUGH;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_text_color_name_key,
          R.bool.pref_text_formatting_option_text_color_name_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_FONT_COLOR_NAME;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_text_color_hex_key,
          R.bool.pref_text_formatting_option_text_color_hex_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_FONT_COLOR_HEX;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_text_size_key,
          R.bool.pref_text_formatting_option_text_size_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_FONT_SIZE;
      }
      if (getBooleanPref(
          R.string.pref_text_formatting_option_font_family_key,
          R.bool.pref_text_formatting_option_font_family_default)) {
        formattingOptions |= TextFormattingUtils.OPTION_FONT_FAMILY;
      }
      String mode =
          SharedPreferencesUtils.getStringPref(
              prefs,
              res,
              R.string.pref_text_formatting_announcement_mode_key,
              R.string.pref_text_formatting_announcement_mode_value_default);
      if (mode.equals(
          res.getString(R.string.pref_text_formatting_announcement_mode_value_speech_sound))) {
        formattingFeedbackMode = TextFormattingUtils.FEEDBACK_MODE_SPEECH_SOUND;
      } else if (mode.equals(
          res.getString(R.string.pref_text_formatting_announcement_mode_value_speech))) {
        formattingFeedbackMode = TextFormattingUtils.FEEDBACK_MODE_SPEECH;
      } else if (mode.equals(
          res.getString(R.string.pref_text_formatting_announcement_mode_value_sound))) {
        formattingFeedbackMode = TextFormattingUtils.FEEDBACK_MODE_SOUND;
      }
    }
    pipeline.setFormattingOptions(formattingOptions);
    pipeline.setFormattingFeedbackMode(formattingFeedbackMode);

    @CapitalLetterHandlingMethod
    int capLetterFeedback =
        Integer.parseInt(
            VerbosityPreferences.getPreferenceValueString(
                prefs,
                res,
                res.getString(R.string.pref_capital_letters_key),
                res.getString(R.string.pref_capital_letters_default)));
    speechController.setCapLetterFeedback(capLetterFeedback);
    globalVariables.setGlobalSayCapital(capLetterFeedback == CAPITAL_LETTERS_TYPE_SPEAK_CAP);
    globalVariables.setCapitalLetterFeedback(capLetterFeedback);
    @Nullable VoiceProfile voiceProfile = VoiceProfiles.readActive(prefs);
    pipeline.setSpeechPitch(
        (voiceProfile != null)
            ? voiceProfile.pitch()
            : SharedPreferencesUtils.getFloatFromStringPref(
                prefs, res, R.string.pref_speech_pitch_key, R.string.pref_speech_pitch_default));
    float speechRate =
        (voiceProfile != null)
            ? voiceProfile.rate()
            : SharedPreferencesUtils.getFloatFromStringPref(
                prefs, res, R.string.pref_speech_rate_key, R.string.pref_speech_rate_default);
    pipeline.setSpeechRate(speechRate);
    for (TypingInput input : TypingInput.values()) {
      int echo = input == TypingInput.ON_SCREEN_KEYBOARD
              && typingMethod == FocusProcessorForTapAndTouchExploration.DIRECT_SILENT_TYPING
          ? TextEventFilter.PREF_ECHO_SILENT_TYPING
          : KeyboardEchoSettings.read(prefs, res, input);
      textEventInterpreter.setKeyboardEcho(input, echo);
    }
    textEventInterpreter.setBrailleKeyboardEcho(
        com.google.android.accessibility.talkback.keyboardecho.BrailleKeyboardEchoSettings.read(this));
    physicalKeyboardEcho = KeyboardEchoSettings.read(prefs, res, TypingInput.PHYSICAL_KEYBOARD);
    String typingValue =
        SharedPreferencesUtils.getStringPref(
            prefs, res, R.string.pref_interrupt_typing_key, R.string.pref_interrupt_typing_default);
    if (typingValue.equals(res.getString(R.string.value_interrupt_typing_edit_fields))) {
      typingInterruptsSpeech = INTERRUPT_TYPING_EDIT_FIELDS;
    } else if (typingValue.equals(res.getString(R.string.value_interrupt_typing_keyboard_echo))) {
      typingInterruptsSpeech = INTERRUPT_TYPING_KEYBOARD_ECHO;
    } else {
      typingInterruptsSpeech = INTERRUPT_TYPING_ALWAYS;
    }
    enterInterruptsSpeech =
        getBooleanPref(R.string.pref_interrupt_enter_key, R.bool.pref_interrupt_enter_default);
    volumeKeysAdjustSliders =
        getBooleanPref(
            R.string.pref_volume_keys_adjust_sliders_key,
            R.bool.pref_volume_keys_adjust_sliders_default);
    volumeKeysMoveCursor =
        getBooleanPref(
            R.string.pref_volume_keys_move_cursor_key, R.bool.pref_volume_keys_move_cursor_default);
    if (backTapCommands != null) {
      backTapCommands.reload(prefs);
    }

    boolean isAccessibilityStream =
        FailoverTextToSpeech.getSpeechAudioStream(this) == AudioManager.STREAM_ACCESSIBILITY;
    boolean useAudioFocus =
        isAccessibilityStream
            && getBooleanPref(
                R.string.pref_use_audio_focus_key, R.bool.pref_use_audio_focus_default);
    pipeline.setUseAudioFocus(useAudioFocus);

    pipeline.setSpeechVolume(userSpeechVolume());

    // Reload feedback preferences.
    int adjustment =
        SharedPreferencesUtils.getIntFromStringPref(
            prefs, res, R.string.pref_soundback_volume_key, R.string.pref_soundback_volume_default);
    feedbackController.setVolumeAdjustment(adjustment / 100.0f);

    boolean hapticEnabled =
        FeatureSupport.isVibratorSupported(getApplicationContext())
            && getBooleanPref(R.string.pref_vibration_key, R.bool.pref_vibration_default);
    feedbackController.setHapticEnabled(hapticEnabled);
    feedbackController.setHapticStrength(
        prefs.getInt(
                getString(R.string.pref_vibration_strength_key),
                getResources().getInteger(R.integer.pref_vibration_strength_default))
            / 100f);

    boolean auditoryEnabled =
        getBooleanPref(R.string.pref_soundback_key, R.bool.pref_soundback_default);
    feedbackController.setAuditoryEnabled(auditoryEnabled);
    // Before the theme's sounds are loaded below, so that they load with the new volume.
    feedbackController.setSpeechUsage(FailoverTextToSpeech.speechUsage(this));
    feedbackController.setLowLatencyAudio(
        prefs.getBoolean(
            FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
            FailoverTextToSpeech.lowLatencyAudioDefault(this)));
    IndividualFeedbackSettings.INSTANCE.migrate(prefs);
    Set<String> mutedSounds = IndividualFeedbackSettings.INSTANCE.mutedSoundResources(prefs);
    feedbackController.setMutedAuditory(mutedSounds);
    Set<String> mutedVibrations =
        IndividualFeedbackSettings.INSTANCE.mutedVibrationResources(prefs);
    feedbackController.setMutedHaptic(mutedVibrations);
    ThemeFeedback soundTheme = SoundThemes.feedback(this, prefs);
    Map<String, String> customSounds = soundTheme.getSoundPaths();
    feedbackController.setCustomSounds(customSounds);
    Map<String, int[]> themeVibrations = soundTheme.vibrationsPlaying(mutedVibrations);
    feedbackController.setThemeVibrations(themeVibrations);
    feedbackController.preloadNavigationSounds(
        R.raw.focus,
        R.raw.focus_actionable,
        R.raw.scroll_tone,
        R.raw.lib_new_focus1,
        R.raw.lib_new_focus4,
        R.raw.lib_new_focus0,
        com.google.android.accessibility.utils.R.raw.window_state,
        com.google.android.accessibility.utils.R.raw.hyperlink,
        com.google.android.accessibility.utils.R.raw.formatting,
        R.raw.tick,
        R.raw.long_clicked,
        R.raw.view_entered,
        R.raw.complete,
        R.raw.action_failed,
        R.raw.navigation_boundary,
        R.raw.vietnamese_key,
        R.raw.vietnamese_space,
        R.raw.vietnamese_delete,
        R.raw.vietnamese_enter,
        R.raw.braille_key,
        R.raw.braille_capital,
        R.raw.braille_space,
        R.raw.typo,
        R.raw.screen_on,
        R.raw.screen_off,
        R.raw.device_unlocked,
        R.raw.volume_beep,
        R.raw.notification_before,
        R.raw.dictation_start,
        R.raw.dictation_end,
        R.raw.reader_paused,
        R.raw.reader_resumed,
        R.raw.touch_passthrough_on,
        R.raw.touch_passthrough_off,
        R.raw.keyboard_passthrough_on,
        R.raw.keyboard_passthrough_off,
        R.raw.browse_mode_on_v4_2,
        R.raw.browse_mode_off_v4_2,
        R.raw.clock_announcement);
    // For direct touch, which plays its own sounds and vibrations.
    ThemeVibrations.set(themeVibrations);
    feedbackController.setSpatialMode(ControlSoundsSettings.spatialMode(prefs));
    // A control's sound is asked for if it can be heard or felt, so with sound feedback off its
    // vibration still tells what kind of control it is.
    Set<Integer> heardControls =
        ControlSoundsSettings.playingSounds(
            prefs, auditoryEnabled, mutedSounds, soundTheme.audibleSoundNames());
    Set<Integer> controlFeedback = new HashSet<>(heardControls);
    controlFeedback.addAll(
        ControlSoundsSettings.vibratingSounds(
            prefs, hapticEnabled, mutedVibrations, soundTheme.felt()));
    globalVariables.setControlSounds(
        auditoryEnabled && ControlSoundsSettings.isOn(prefs),
        controlFeedback,
        heardControls,
        ControlSoundsSettings.speakRoles(prefs));

    if (audioDeviceRouter != null) {
      String audioOutputPref =
          SharedPreferencesUtils.getStringPref(
              prefs,
              res,
              R.string.pref_audio_output_device_key,
              R.string.pref_audio_output_device_default);
      audioDeviceRouter.setPreferredDevice(audioOutputPref);
    }

    // Update preference: time feedback format.
    String timeFeedbackFormat =
        SharedPreferencesUtils.getStringPref(
            prefs,
            res,
            R.string.pref_time_feedback_format_key,
            R.string.pref_time_feedback_format_default);
    ringerModeAndScreenMonitor.setTimeFeedbackFormat(
        RingerModeAndScreenMonitor.prefValueToTimeFeedbackFormat(res, timeFeedbackFormat));

    if (scrollPositionInterpreter != null) {
      scrollPositionInterpreter.setVerboseAnnouncement(
          VerbosityPreferences.getPreferenceValueBool(
              prefs,
              res,
              res.getString(R.string.pref_verbose_scroll_announcement_key),
              res.getBoolean(R.bool.pref_verbose_scroll_announcement_default)));
    }

    boolean isFingerprintGestureAssigned =
        FeatureSupport.isFingerprintGestureSupported(this)
            && (gestureController.isFingerprintGestureAssigned(
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_UP)
                || gestureController.isFingerprintGestureAssigned(
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN)
                || gestureController.isFingerprintGestureAssigned(
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_LEFT)
                || gestureController.isFingerprintGestureAssigned(
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_RIGHT));
    requestServiceFlag(
        AccessibilityServiceInfo.FLAG_REQUEST_FINGERPRINT_GESTURES, isFingerprintGestureAssigned);

    // Update compositor preferences.
    if (compositor != null) {
      // Update preference: speak collection info.
      boolean speakCollectionInfo =
          VerbosityPreferences.getPreferenceValueBool(
              prefs,
              res,
              res.getString(R.string.pref_speak_container_element_positions_key),
              res.getBoolean(R.bool.pref_speak_container_element_positions_default));
      globalVariables.setSpeakCollectionInfo(speakCollectionInfo);

      // Update preference: table column headers order/visibility.
      String tableColumnHeaders =
          SharedPreferencesUtils.getStringPref(
              prefs,
              res,
              R.string.pref_table_column_headers_key,
              R.string.pref_table_column_headers_default);
      globalVariables.setTableColumnHeaders(tableColumnHeaders);

      // Update preference: speak table row and column numbers.
      boolean speakTableRowColNumbers =
          VerbosityPreferences.getPreferenceValueBool(
              prefs,
              res,
              res.getString(R.string.pref_table_speak_row_column_numbers_key),
              res.getBoolean(R.bool.pref_table_speak_row_column_numbers_default));
      globalVariables.setSpeakTableRowColumnNumbers(speakTableRowColNumbers);

      // Update preference: speak roles.
      boolean speakRoles =
          VerbosityPreferences.getPreferenceValueBool(
              prefs,
              res,
              res.getString(R.string.pref_speak_roles_key),
              res.getBoolean(R.bool.pref_speak_roles_default));
      globalVariables.setSpeakRoles(speakRoles);

      // Update preference: speak the window's name when focus moves into another window.
      globalVariables.setSpeakWindowNamesOnFocusMove(
          windowNames.equals(WindowNamesSetting.ALWAYS)
              || windowNames.equals(WindowNamesSetting.UNTIL_FIRST_ITEM));

      // Update preference: limit frequent content change announcement.
      boolean rateLimitTextChange =
          SharedPreferencesUtils.getBooleanPref(
              prefs,
              res,
              R.string.pref_allow_frequent_content_change_announcement_key,
              R.bool.pref_allow_frequent_content_change_announcement_default);
      globalVariables.setTextChangeRateUnlimited(rateLimitTextChange);

      // Update preference: description order.
      String descriptionOrder =
          SharedPreferencesUtils.getStringPref(
              prefs, res, R.string.pref_node_desc_order_key, R.string.pref_node_desc_order_default);
      globalVariables.setDescriptionOrder(prefValueToDescriptionOrder(res, descriptionOrder));

      // Update preference: speak element IDs.
      boolean speakElementIds =
          getBooleanPref(
              R.string.pref_speak_element_ids_key, R.bool.pref_speak_element_ids_default);
      globalVariables.setSpeakElementIds(speakElementIds);

      // Update preference: speak usage hints.
      globalVariables.setUsageHintMode(UsageHintMode.read(prefs, res));

      // Update preference: speak phonetic letters.
      globalVariables.setPhoneticLetterMode(PhoneticLetterMode.OFF);

      // Update preference: count repeated symbols.
      boolean countrepeatedSymbols =
          getBooleanPref(
              R.string.pref_count_repeated_symbols_key, R.bool.pref_count_repeated_symbols_default);
      globalVariables.setCountRepeatedSymbols(countrepeatedSymbols);
    }

    boolean enabledTellTime =
        SharedPreferencesUtils.getBooleanPref(
            prefs, res, R.string.pref_speak_time_key, R.bool.pref_tell_time_default);
    ringerModeAndScreenMonitor.enableTellingTime(enabledTellTime);

    enableCacheTextEntryKeyIfNeeded(key);
  }

  private void enableCacheTextEntryKeyIfNeeded(@Nullable String key) {
    // Reload cache settings if the key is null (all preferences) or if the preference for caching
    // keyboard keys has changed.
    if (key != null && !TextUtils.equals(key, getString(R.string.pref_cache_keyboard_keys))) {
      return;
    }
    boolean cacheEnabled =
        SharedPreferencesUtils.getBooleanPref(
            prefs,
            getResources(),
            R.string.pref_cache_keyboard_keys,
            R.bool.pref_cache_keyboard_keys_default);
    LogUtils.d(TAG, "enableCacheTextEntryKeyIfNeeded enabled=" + cacheEnabled);
    if (speechCacheController != null) {
      speechCacheController.setEnabled(cacheEnabled);
    }
  }

  private void reloadDebugLog() {
    boolean debugLog =
        getBooleanPref(R.string.pref_debug_log_key, R.bool.pref_debug_log_default);
    LogUtils.setEnabled(debugLog);
    if (!debugLog) {
      com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace.clear();
    }
    MainThreadStallLogger.setEnabled(
        LatencyExperiments.Feature.STALL_CAPTURE.enabled() || debugLog);
    // While the debug log is on, the log itself carries the diagnostics snapshot and the
    // performance statistics; while it is off, this stops again.
    VerboseDiagnosticsLogger.syncWithDebugLog(this);
  }

  @DescriptionOrder
  private static int prefValueToDescriptionOrder(Resources resources, String value) {
    if (TextUtils.equals(
        value, resources.getString(R.string.pref_node_desc_order_value_role_name_state_pos))) {
      return DESC_ORDER_ROLE_NAME_STATE_POSITION;
    } else if (TextUtils.equals(
        value, resources.getString(R.string.pref_node_desc_order_value_state_name_role_pos))) {
      return DESC_ORDER_STATE_NAME_ROLE_POSITION;
    } else if (TextUtils.equals(
        value, resources.getString(R.string.pref_node_desc_order_value_name_role_state_pos))) {
      return DESC_ORDER_NAME_ROLE_STATE_POSITION;
    } else if (TextUtils.equals(
        value, resources.getString(R.string.pref_node_desc_order_value_name_state_role_pos))) {
      return DESC_ORDER_NAME_STATE_ROLE_POSITION;
    } else if (TextUtils.equals(
        value, resources.getString(R.string.pref_node_desc_order_value_role_state_name_pos))) {
      return DESC_ORDER_ROLE_STATE_NAME_POSITION;
    } else if (TextUtils.equals(
        value, resources.getString(R.string.pref_node_desc_order_value_state_role_name_pos))) {
      return DESC_ORDER_STATE_ROLE_NAME_POSITION;
    } else {
      LogUtils.e(TAG, "Unhandled description order preference value \"%s\"", value);
      return DESC_ORDER_STATE_NAME_ROLE_POSITION;
    }
  }

  /**
   * Attempts to return the state of touch exploration.
   *
   * <p>Should only be called if {@link #supportsTouchScreen} is true.
   *
   * <p>Returns{@code true} if touch exploration is enabled, {@code false} if touch exploration is
   * disabled or {@code null} if we couldn't get the state of touch exploration.
   */
  private @Nullable Boolean isTouchExplorationEnabled() {
    final AccessibilityServiceInfo info = getServiceInfo();
    if (info == null) {
      LogUtils.e(TAG, "Failed to read touch exploration request state, service info was null");
      return null;
    }

    return ((info.flags & AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0);
  }

  /**
   * Attempts to change the state of touch exploration.
   *
   * <p>Should only be called if {@link #supportsTouchScreen} is true.
   *
   * @param requestedState {@code true} to request exploration.
   * @return {@code true} if touch exploration is now enabled, {@code false} if touch exploration is
   *     now disabled or {@code null} if we couldn't get the state of touch exploration which means
   *     no change to touch exploration state occurred.
   */
  private @Nullable Boolean requestTouchExploration(boolean requestedState) {
    if (requestedState
        && (PauseController.isPaused()
            || yieldingToOtherScreenReader
            || remoteTouchCaptureActive
            || !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.verifyRuntimeIntegrity(this))) {
      requestedState = false;
    }
    if (!requestedState && singleTapTypingController != null) {
      singleTapTypingController.setExplorationEnabled(false);
    }
    boolean cancelKeyboard = !requestedState;
    int touchFlags = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
    if (FeatureSupport.isMultiFingerGestureSupported()) {
      touchFlags |=
          AccessibilityServiceInfo.FLAG_REQUEST_MULTI_FINGER_GESTURES
              | AccessibilityServiceInfo.FLAG_REQUEST_2_FINGER_PASSTHROUGH;
    }
    final AccessibilityServiceInfo info = getServiceInfo();
    if (info != null) {
      int updatedFlags = info.flags;
      if (requestedState) {
        updatedFlags |= touchFlags;
        if (shouldHandleDoubleTap()) {
          updatedFlags |= FLAG_SERVICE_HANDLES_DOUBLE_TAP;
        }
      } else {
        updatedFlags &= ~(touchFlags | FLAG_SERVICE_HANDLES_DOUBLE_TAP);
      }
      boolean sourcesChanged = false;
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        int desiredSources = requestedState ? InputDevice.SOURCE_TOUCHSCREEN : 0;
        if (info.getMotionEventSources() != desiredSources) {
          info.setMotionEventSources(desiredSources);
          sourcesChanged = true;
        }
      }
      cancelKeyboard = shouldCancelDirectKeyboardTouch(
          requestedState, info.flags, updatedFlags, sourcesChanged);
      if (updatedFlags != info.flags || sourcesChanged) {
        info.flags = updatedFlags;
        LogUtils.v(TAG, "Accessibility Service flag changed: 0x%X", info.flags);
        setServiceInfo(info);
      }
    }
    forgetTouchInteraction("touch exploration toggled", cancelKeyboard);
    if (requestedState && info != null && singleTapTypingController != null) {
      singleTapTypingController.setExplorationEnabled(true);
    }
    VolumeKeyManager.reset();
    updateTouchInteractionMonitor();
    updateExtendedGestures();
    return isTouchExplorationEnabled();
  }

  @VisibleForTesting
  static boolean shouldCancelDirectKeyboardTouch(
      boolean requested, int previousFlags, int updatedFlags, boolean sourcesChanged) {
    return !requested
        || sourcesChanged
        || ((previousFlags ^ updatedFlags) & TOUCH_EXPLORATION_SETUP_FLAGS) != 0;
  }

  private final TouchExplorationResumePolicy touchExplorationResumePolicy =
      new TouchExplorationResumePolicy();

  public void onTouchExplorationScreenChanged(boolean interactive) {
    if (prefs == null || !touchExplorationResumePolicy.isSuspended()) return;
    KeyguardManager keyguard = getSystemService(KeyguardManager.class);
    String mode = prefs.getString(
        getString(R.string.pref_resume_backtalk_key), getString(R.string.pref_resume_backtalk_default));
    if (touchExplorationResumePolicy.update(
        mode == null ? "KEYGUARD" : mode, interactive,
        keyguard != null && keyguard.isKeyguardLocked())) {
      prefs.edit().putBoolean(getString(R.string.pref_explore_by_touch_key), true).apply();
      applyTouchExplorationPreference();
    }
  }

  public @Nullable Boolean toggleTouchExploration() {
    Boolean current = isTouchExplorationEnabled();
    if (current == null) {
      return null;
    }
    PowerManager power = getSystemService(PowerManager.class);
    KeyguardManager keyguard = getSystemService(KeyguardManager.class);
    touchExplorationResumePolicy.setSuspended(
        current, power != null && power.isInteractive(),
        keyguard != null && keyguard.isKeyguardLocked());
    prefs.edit().putBoolean(getString(R.string.pref_explore_by_touch_key), !current).apply();
    return requestTouchExploration(!current);
  }

  /** Turns explore by touch on or off as the preference says. */
  private void applyTouchExplorationPreference() {
    if (supportsTouchScreen) {
      // Touch exploration *must* be enabled on TVs for TalkBack to function.
      final boolean touchExploration =
          (FormFactorUtils.isAndroidTv()
              || getBooleanPref(
                  R.string.pref_explore_by_touch_key, R.bool.pref_explore_by_touch_default));
      if (touchExplorationResumePolicy.isSuspended() == touchExploration) {
        PowerManager power = getSystemService(PowerManager.class);
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        touchExplorationResumePolicy.setSuspended(
            !touchExploration, power != null && power.isInteractive(),
            keyguard != null && keyguard.isKeyguardLocked());
      }
      requestTouchExploration(touchExploration);
    }
  }

  public boolean isYieldingToOtherScreenReader() {
    return yieldingToOtherScreenReader;
  }

  public void setRemoteTouchCaptureActive(boolean active) {
    if (remoteTouchCaptureActive == active) {
      return;
    }
    remoteTouchCaptureActive = active;
    if (!supportsTouchScreen) {
      return;
    }
    if (active) {
      requestTouchExploration(false);
      if (VERSION.SDK_INT >= Build.VERSION_CODES.R && getServiceInfo() != null) {
        try {
          android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
          if (wm != null) {
            Region full = new Region(wm.getCurrentWindowMetrics().getBounds());
            setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, full);
            setGestureDetectionPassthroughRegion(Display.DEFAULT_DISPLAY, full);
          }
        } catch (Throwable ignored) {
        }
      }
    } else {
      if (passThroughModeActor != null && FeatureSupport.supportPassthrough()) {
        resetTouchExplorePassThrough();
      } else if (VERSION.SDK_INT >= Build.VERSION_CODES.R && getServiceInfo() != null) {
        try {
          setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, new Region());
          setGestureDetectionPassthroughRegion(Display.DEFAULT_DISPLAY, new Region());
        } catch (Throwable ignored) {
        }
      }
      applyTouchExplorationPreference();
    }
  }

  public @Nullable String getCompetingScreenReaderName() {
    return competingScreenReaderName;
  }

  public @Nullable Boolean isTouchExplorationFlagSet() {
    return isTouchExplorationEnabled();
  }

  private void updateScreenReaderHandoff() {
    String competing = OtherScreenReaderMonitor.findCompetingScreenReader(this);
    boolean otherReader = competing != null;
    competingScreenReaderName = competing;
    if (yieldingToOtherScreenReader == otherReader) {
      return;
    }
    AccessibilityServiceInfo info = getServiceInfo();
    if (otherReader) {
      yieldedInputFlags = info == null ? 0 : info.flags & COMPETING_READER_INPUT_FLAGS;
      if (extendedGesturesController != null) {
        extendedGesturesController.stop();
      }
      if (floatingKeysController != null) {
        floatingKeysController.stop();
      }
      stopTouchInteractionMonitor();
      if (FeatureSupport.supportPassthrough() && passThroughModeActor != null) {
        passThroughModeActor.resetForScreenReaderHandoff();
      }
      yieldingToOtherScreenReader = true;
      interruptAllFeedback(false);
        onPauseChanged(true);
      if (info != null) {
        info.flags &= ~COMPETING_READER_INPUT_FLAGS;
        setServiceInfo(info);
      }
      forgetTouchInteraction("screen reader handoff");
    } else {
      yieldingToOtherScreenReader = false;
      if (info != null) {
        info.flags |= yieldedInputFlags & ~TOUCH_EXPLORATION_SETUP_FLAGS;
        setServiceInfo(info);
      }
      yieldedInputFlags = 0;
      applyServiceInfo();
      onPauseChanged(PauseController.isPaused());
      setRootDirty(true);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clearCache();
      }
    }
    LogUtils.i(TAG, "Screen reader input handoff: %s (%s)", otherReader, competing);
  }

  public void updateTouchInteractionMonitor() {
    boolean extendedActive =
        extendedGesturesController != null && extendedGesturesController.isActive();
    if (extendedActive
        && isServiceActive()
        && !yieldingToOtherScreenReader
        && !PauseController.isPaused()
        && Boolean.TRUE.equals(isTouchExplorationEnabled())) {
      startTouchInteractionMonitor();
    } else {
      stopTouchInteractionMonitor();
    }
  }

  public boolean rebindTouchInteractionController() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        || !isServiceActive()
        || yieldingToOtherScreenReader
        || PauseController.isPaused()
        || !Boolean.TRUE.equals(isTouchExplorationEnabled())) {
      return false;
    }
    if (extendedGesturesController == null || !extendedGesturesController.isActive()) {
      return false;
    }
    stopTouchInteractionMonitor();
    boolean rebound = extendedGesturesController.rebind(true);
    updateTouchInteractionMonitor();
    return rebound && TouchInteractionMonitor.isActive();
  }

  /** Turns off, or back on, what pausing Meridian turns off besides events and feedback. */
  private void onPauseChanged(boolean paused) {
    com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.changed(this);
    paused = paused || yieldingToOtherScreenReader;
    if (paused) {
      LyricsSessionHost.clear();
      NotificationReader.stop();
      CallAnnouncements.stopSpeech();
      progressBarAnnouncer.stop();
      if (gestureController != null) {
        gestureController.stopScreenRecognitionForPause();
        gestureController.onEditBoxAccessibilityFocusChanged(null);
      }
      if (directTouchController != null) {
        directTouchController.setPaused(true);
      }
      if (supportsTouchScreen) {
        requestTouchExploration(false);
      }
    } else {
      applyTouchExplorationPreference();
    }
    if (!paused && directTouchController != null) {
      directTouchController.setPaused(false);
    }
    if (singleTapTypingController != null) {
      singleTapTypingController.setPaused(paused);
    }
    if (backTapCommands != null) {
      backTapCommands.setAllowed(!paused && isServiceActive());
    }
    if (scriptHost != null) {
      scriptHost.onPausedChanged(paused);
    }
  }

  private void updateEditBoxDoubleTap(AccessibilityEvent event) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || PauseController.isPaused()) return;
    int type = event.getEventType();
    if (editBoxHandlesDoubleTap && type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        && (event.getWindowChanges()
            & (AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_REMOVED))
            != 0) {
      boolean showing = AccessibilityServiceCompatUtils.isInputWindowOnScreen(this);
      AccessibilityNodeInfoCompat node = accessibilityFocusMonitor.getAccessibilityFocus(false);
      gestureController.onEditBoxAccessibilityFocusChanged(
          editBoxKeyboardVisible && !showing ? null : node);
      editBoxKeyboardVisible = showing;
      updateEditBoxDoubleTapFlag(EditBoxDoubleTap.handles(node));
      return;
    }
    if (type != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
        && (type != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED
            || !editBoxHandlesDoubleTap)) return;
    AccessibilityNodeInfoCompat focused =
        type == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
            ? AccessibilityEventUtils.sourceCompat(event)
            : accessibilityFocusMonitor.getAccessibilityFocus(false);
    try {
      gestureController.onEditBoxAccessibilityFocusChanged(focused);
      updateEditBoxDoubleTapFlag(EditBoxDoubleTap.handles(focused));
    } finally {
      if (type == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && focused != null) {
        focused.recycle();
      }
    }
  }

  private void updateEditBoxDoubleTapFlag(boolean enabled) {
    if (editBoxHandlesDoubleTap == enabled) return;
    editBoxHandlesDoubleTap = enabled;
    editBoxKeyboardVisible = enabled && AccessibilityServiceCompatUtils.isInputWindowOnScreen(this);
    updateDoubleTapFlag();
  }

  private boolean shouldHandleDoubleTap() {
    return editBoxHandlesDoubleTap || selectorHandlesDoubleTap
        || SandflyDictation.isTextRecording() || LauncherRuntimeBridge.isRecording()
        || com.google.android.accessibility.talkback.gesture.TapTextSequenceRunner.isRecording();
  }

  public void updateDoubleTapFlag() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isServiceActive()
        && !PauseController.isPaused()) {
      applyRequestedServiceFlag(FLAG_SERVICE_HANDLES_DOUBLE_TAP, shouldHandleDoubleTap());
    }
  }

  public void focusDictationEditor(AccessibilityNodeInfoCompat target) {
    if (pipeline == null || !isServiceActive() || PauseController.isPaused()
        || !target.refresh() || !target.isVisibleToUser() || target.isAccessibilityFocused()) {
      return;
    }
    pipeline.getFeedbackReturner().returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.focus(target, FocusActionInfo.builder().setForceMuteFeedback(true).build()));
  }

  private void requestServiceFlag(int flags, boolean newValue) {
    if (flags == FLAG_SERVICE_HANDLES_DOUBLE_TAP) {
      selectorHandlesDoubleTap = newValue;
      newValue = shouldHandleDoubleTap();
    }
    applyRequestedServiceFlag(flags, newValue);
  }

  private void applyRequestedServiceFlag(int flags, boolean newValue) {
    if (yieldingToOtherScreenReader) {
      if (newValue) {
        yieldedInputFlags |= flags & ~TOUCH_EXPLORATION_SETUP_FLAGS & COMPETING_READER_INPUT_FLAGS;
      } else {
        yieldedInputFlags &= ~(flags & ~TOUCH_EXPLORATION_SETUP_FLAGS);
      }
      flags &= ~COMPETING_READER_INPUT_FLAGS;
      if (flags == 0) {
        return;
      }
    }
    final AccessibilityServiceInfo info = getServiceInfo();
    if (info == null) {
      return;
    }

    // No need to make changes if
    // 1. newValue is true and current value of the requested flags are all set, or
    // 2. newValue is false and current value of the requested flags are all clear.
    boolean noChange = newValue ? ((info.flags & flags) == flags) : ((info.flags & flags) == 0);
    if (noChange) {
      // A later request can undo a pending change before the finger lifts.
      pendingServiceFlagsMask &= ~flags;
      pendingServiceFlagsValue &= ~flags;
      return;
    }

    // Never call setServiceInfo with TOUCH_EXPLORATION_SETUP_FLAGS while a finger is down:
    // Android tears down TouchExplorer mid-touch and drops TYPE_TOUCH_INTERACTION_END, which
    // cancels Mode 5 (SINGLE_TAP_TO_TYPE) on the first touch into the keyboard.
    if (touchInteractionActive && (flags & TOUCH_EXPLORATION_SETUP_FLAGS) != 0) {
      pendingServiceFlagsMask |= flags;
      if (newValue) {
        pendingServiceFlagsValue |= flags;
      } else {
        pendingServiceFlagsValue &= ~flags;
      }
      LogUtils.v(TAG, "Deferred service flag change 0x%X=%s until touch ends", flags, newValue);
      return;
    }

    if (newValue) {
      info.flags |= flags;
    } else {
      info.flags &= ~flags;
    }

    LogUtils.v(TAG, "Accessibility Service flag changed: 0x%X", info.flags);
    setServiceInfo(info);
    if ((flags & TOUCH_EXPLORATION_SETUP_FLAGS) != 0) {
      forgetTouchInteraction("touch exploration set up again");
    }
    updateExtendedGestures();
  }

  private void flushPendingServiceFlags() {
    if (touchInteractionActive) {
      return;
    }
    int mask = pendingServiceFlagsMask;
    int value = pendingServiceFlagsValue;
    pendingServiceFlagsMask = 0;
    pendingServiceFlagsValue = 0;
    if (mask != 0) {
      int enableFlags = mask & value;
      int disableFlags = mask & ~value;
      if (enableFlags != 0) {
        applyRequestedServiceFlag(enableFlags, true);
      }
      if (disableFlags != 0) {
        applyRequestedServiceFlag(disableFlags, false);
      }
    }
    CharSequence pendingPkg = pendingPackageFlagsPackage;
    pendingPackageFlagsPackage = null;
    if (pendingPkg != null) {
      updatePackageSpecificServiceFlags(pendingPkg);
    }
  }

  public boolean openSystemNotificationShade() {
    return isServiceActive()
        && !PauseController.isPaused()
        && !yieldingToOtherScreenReader
        && performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
  }

  public boolean performTouchClick(int displayId) {
    return isServiceActive() && !PauseController.isPaused() && !yieldingToOtherScreenReader
        && extendedGesturesController != null
        && extendedGesturesController.performClick(displayId);
  }

  public boolean isInDirectTouchRegion(float x, float y) {
    return isServiceActive()
        && !PauseController.isPaused()
        && !yieldingToOtherScreenReader
        && passThroughModeActor != null
        && passThroughModeActor.isInDirectTouchRegion(Math.round(x), Math.round(y));
  }

  public boolean tryStartVirtualOverlayExploration(int rawX, int rawY) {
    if (!isServiceActive()
        || PauseController.isPaused()
        || yieldingToOtherScreenReader
        || touchExplorationInterpreter == null) {
      return false;
    }
    CharSequence activeApp = lastAppWindowPackage;
    if (activeApp != null && !TikTokAccessibilityHelper.isTikTokPackage(activeApp)) {
      return false;
    }
    List<AccessibilityWindowInfo> windows = getWindows();
    if (hasInputMethodWindow(windows)) {
      return false;
    }
    AccessibilityNodeInfoCompat root =
        AccessibilityServiceCompatUtils.getRootInActiveWindow(this);
    AccessibilityNodeInfoCompat overlay =
        touchExplorationInterpreter.findVisibleObscuringOverlay(root);
    if (overlay == null || root == null) {
      return false;
    }
    List<AccessibilityNodeInfoCompat> systemRoots = new ArrayList<>();
    if (windows != null) {
      Rect winBounds = new Rect();
      for (int i = 0; i < windows.size(); i++) {
        AccessibilityWindowInfo win = windows.get(i);
        if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) {
          continue;
        }
        win.getBoundsInScreen(winBounds);
        // Never swallow initial touches inside system bars (status bar battery/Wi-Fi or nav bar).
        if (!winBounds.isEmpty() && winBounds.contains(rawX, rawY)) {
          return false;
        }
        AccessibilityNodeInfo winRoot = win.getRoot();
        if (winRoot != null) {
          systemRoots.add(AccessibilityNodeInfoCompat.wrap(winRoot));
        }
      }
    }
    return touchExplorationInterpreter.tryStartVirtualOverlayExploration(
        root, overlay, systemRoots, rawX, rawY);
  }

  @VisibleForTesting
  static boolean hasInputMethodWindow(@Nullable List<AccessibilityWindowInfo> windows) {
    if (windows == null) {
      return false;
    }
    for (AccessibilityWindowInfo window : windows) {
      if (window != null && window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
        return true;
      }
    }
    return false;
  }

  public void onVirtualOverlayExplorationMove(int rawX, int rawY) {
    if (touchExplorationInterpreter != null) {
      touchExplorationInterpreter.onVirtualOverlayTouchMove(rawX, rawY);
    }
  }

  public void onVirtualOverlayExplorationEnd() {
    if (touchExplorationInterpreter != null) {
      touchExplorationInterpreter.endVirtualOverlayExploration();
    }
  }

  private void migrateAutoImageCaptioningOff(SharedPreferences prefs) {
    final String marker = "pref_auto_image_caption_off_v1_migrated";
    if (prefs.getBoolean(marker, false)) {
      return;
    }
    prefs
        .edit()
        .putBoolean(getString(R.string.pref_auto_icon_detection_key), false)
        .putBoolean(getString(R.string.pref_auto_image_description_key), false)
        .putBoolean(getString(R.string.pref_auto_text_recognition_key), false)
        .putBoolean(getString(R.string.pref_auto_on_devices_image_description_key), false)
        .putBoolean(marker, true)
        .apply();
  }

  private void updateExtendedGestures() {
    updateFloatingKeys();
    if (prefs == null || gestureController == null) {
      updateTouchInteractionMonitor();
      return;
    }
    if (extendedGesturesController == null) {
      if (!com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.isAnyEnabled(prefs)
          && !TwoFingerRotationSettings.isEnabled(prefs)
          && !LatencyExperiments.Feature.FAST_DOUBLE_TAP.enabled()
          && !EdgeGesture.hasAssignments(this, prefs)) {
        updateTouchInteractionMonitor();
        return;
      }
      extendedGesturesController =
          new com.google.android.accessibility.talkback.gesture.extended.ExtendedGesturesController(this);
    }
    extendedGesturesController.update(
        isServiceActive() && !PauseController.isPaused() && !yieldingToOtherScreenReader);
    updateTouchInteractionMonitor();
  }

  public void updateFloatingKeys() {
    if (prefs == null) return;
    boolean shouldBeActive =
        isServiceActive()
            && !PauseController.isPaused()
            && !yieldingToOtherScreenReader
            && !com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge
                .hasLegacyFloatingKeys(this);
    if (floatingKeysController == null) {
      if (!shouldBeActive
          || !com.google.android.accessibility.talkback.floatingkeys.FloatingKeySettings.isEnabled(
              prefs)) {
        return;
      }
      floatingKeysController =
          new com.google.android.accessibility.talkback.floatingkeys.FloatingKeysController(
              this, prefs);
    }
    floatingKeysController.update(shouldBeActive);
  }

  public void speakFloatingKeyFeedback(String text) {
    if (pipeline != null && text != null && !text.isEmpty()) {
      pipeline.getFeedbackReturner().returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text));
    }
  }

  /**
   * Speaks a short user-facing action confirmation (save, export, copy, delete, reset) directly
   * through Meridian's speech pipeline so async tool completions are never silently dropped by
   * Android Toast throttling or background event gating.
   */
  public boolean announceActionFeedback(@Nullable CharSequence text) {
    if (text == null || text.length() == 0 || pipeline == null) {
      return false;
    }
    Runnable speak =
        () -> {
          if (pipeline == null) {
            return;
          }
          SpeakOptions options =
              SpeakOptions.create()
                  .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
                  .setFlags(
                      FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE
                          | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_MICROPHONE_ACTIVE
                          | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_PHONE_CALL_ACTIVE);
          pipeline
              .getFeedbackReturner()
              .returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, options));
        };
    if (Looper.myLooper() == Looper.getMainLooper()) {
      speak.run();
    } else {
      new Handler(Looper.getMainLooper()).post(speak);
    }
    return true;
  }

  @Override
  public void onMotionEvent(@NonNull MotionEvent event) {
    super.onMotionEvent(event);
    checkKeyboardCancellation(event);
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN && voiceCommandActor != null) {
      voiceCommandActor.onUserInteraction();
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      TouchInteractionMonitor.recordObservedMotionEvent(event);
    }
  }

  /**
   * Starts tracking whether a touch is passed to the app, so focus restoration can leave focus
   * alone while the user holds a control. Only on Android 13 and later, where the framework
   * exposes the touch-interaction state; without it the touch half of the guard simply never
   * blocks. A missing controller is not fatal: the microphone half still applies.
   */
  private void startTouchInteractionMonitor() {
    if (touchInteractionMonitor != null
        || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
      return;
    }
    try {
      final Handler predictiveHandler = new Handler(Looper.getMainLooper());
      touchInteractionMonitor = new TouchInteractionMonitor(this, this::onVolumeTouchMotion);
      touchInteractionMonitor.setPredictiveSwipeListener(
          new TouchInteractionMonitor.PredictiveSwipeListener() {
            @Override
            public void onSwipeDirectionPredicted(int searchDirection) {
              Runnable task =
                  () -> {
                    if (eventFilter != null && isServiceActive() && !PauseController.isPaused()) {
                      eventFilter.preparePredictedDirection(searchDirection);
                    }
                  };
              if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
              } else {
                predictiveHandler.post(task);
              }
            }

            @Override
            public void onPredictiveSwipeDetected(int gestureId, long uptimeMs) {
              Runnable task =
                  () -> {
                    if (!isServiceActive() || PauseController.isPaused()) {
                      return;
                    }
                    if (handleOnGestureByIdInternal(
                        Display.DEFAULT_DISPLAY, gestureId, uptimeMs, uptimeMs)) {
                      lastPredictiveSwipeGestureId = gestureId;
                      lastPredictiveSwipeUptimeMs = uptimeMs;
                    }
                  };
              if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
              } else {
                predictiveHandler.post(task);
              }
            }
          });
      touchInteractionMonitor.start();
    } catch (RuntimeException error) {
      LogUtils.w(TAG, "Could not start touch interaction monitor: %s", error);
      touchInteractionMonitor = null;
    }
  }

  /** Stops tracking whether a touch is passed to the app, if it was started. */
  private boolean consumePredictiveSwipeDuplicate(int gestureId, long nowMs) {
    if (lastPredictiveSwipeGestureId != GESTURE_UNKNOWN
        && gestureId == lastPredictiveSwipeGestureId
        && nowMs - lastPredictiveSwipeUptimeMs <= PREDICTIVE_SWIPE_DEDUP_MS) {
      lastPredictiveSwipeGestureId = GESTURE_UNKNOWN;
      return true;
    }
    if (nowMs - lastPredictiveSwipeUptimeMs > PREDICTIVE_SWIPE_DEDUP_MS) {
      lastPredictiveSwipeGestureId = GESTURE_UNKNOWN;
    }
    return false;
  }

  private void stopTouchInteractionMonitor() {
    if (touchInteractionMonitor != null) {
      touchInteractionMonitor.setPredictiveSwipeListener(null);
      touchInteractionMonitor.stop();
      touchInteractionMonitor = null;
    }
    lastPredictiveSwipeGestureId = GESTURE_UNKNOWN;
  }

  /**
   * Checks the condition for showing tutorial.
   *
   * @return {@code true} if the tutorial should be shown
   */
  public boolean shouldShowTutorial() {
    if (FormFactorUtils.isAndroidTv()) {
      return false;
    }

    boolean hasPerformedRestore =
        SharedPreferencesUtils.getBooleanPref(
            prefs,
            getResources(),
            R.string.pref_has_performed_restore_key,
            R.bool.pref_has_performed_restore_default);

    // Training should show not again if the user has finished training or performed restore.
    if (hasPerformedRestore || (!isFirstTimeUser() && hasTrainingFinishedByUser())) {
      return false;
    }

    final int touchscreenState = getResources().getConfiguration().touchscreen;

    return touchscreenState != Configuration.TOUCHSCREEN_NOTOUCH && supportsTouchScreen;
  }

  public void onTutorialClosed() {
    if (ipcClientCallback != null && !hasTrainingFinishedByUser()) {
      ipcClientCallback.onTrainingFinish();
    }
  }

  public void showTutorial() {
    startActivity(TutorialInitiator.createFirstRunTutorialIntent(getApplicationContext()));
  }

  private void setFirstTimeUser(boolean newValue) {
    prefs.edit().putBoolean(PREF_FIRST_TIME_USER, newValue).apply();
  }

  private boolean isFirstTimeUser() {
    return prefs.getBoolean(PREF_FIRST_TIME_USER, true);
  }

  void setTrainingFinished(boolean newValue) {
    prefs
        .edit()
        .putBoolean(PREF_HAS_TRAINING_FINISHED, newValue)
        .putBoolean(PREF_HAS_ONBOARDING_FINISHED, newValue)
        .apply();
  }

  boolean hasTrainingFinishedByUser() {
    return prefs.getBoolean(PREF_HAS_TRAINING_FINISHED, false);
  }

  private void updateTalkBackEnabledCount() {
    String enabledCountKey = getString(R.string.talkback_enabled_count);
    int enabledCount = prefs.getInt(enabledCountKey, 0) + 1;
    prefs.edit().putInt(enabledCountKey, enabledCount).apply();
  }

  /** Stores TalkBack user usage when service is on unbind. */
  private void storeTalkBackUserUsage() {
    if (ipcClientCallback == null) {
      return;
    }
    // Log if TalkBack is off during training by accessibility shortcut.
    if (ipcClientCallback.isTrainingRecentActive()
        && !ipcClientCallback.hasRequestDisableTalkBackFromMistrigger) {
      analytics.sendMistriggerAndAliveTimeLog(TYPE_ACCESSIBILITY_SHORTCUT.getIndex());
    }

    if (ipcClientCallback.hasTrainingPageSwitched) {
      prefs.edit().putBoolean(getString(R.string.has_training_page_switched), true).apply();
    }
    prefs
        .edit()
        .putLong(getString(R.string.talkback_off_timestamp), System.currentTimeMillis())
        .apply();
  }

  /**
   * User requests to disable TalkBack by two-finger press and long hold for 5 secs. When TalkBack
   * restarts next time, it will show tutorial again.
   */
  public void requestDisableTalkBackByTalkBackExitBanner() {
    requestDisableTalkBack(TYPE_TALKBACK_EXIT_WATERMARK.getIndex());
  }

  public void showDisableTalkBackDialog() {
    disableTalkbackDialog.setOnTalkBackDisableListener(this::turnOff);
    disableTalkbackDialog.showDialog();
  }

  /**
   * User requests to disable TalkBack. And it will enter tutorial when TalkBack restarts.
   *
   * @param type that turns off TalkBack
   */
  void requestDisableTalkBack(int type) {
    LogUtils.d(TAG, "mis-triggering: requestDisableTalkBack  type=%d", type);
    ipcClientCallback.hasRequestDisableTalkBackFromMistrigger = true;
    analytics.sendMistriggerAndAliveTimeLog(type);
    setTrainingFinished(false);
    turnOff();
  }

  public void turnOff() {
    releaseTouchHandling();
    disableSelf();
  }

  private void releaseTouchHandling() {
    remoteTouchCaptureActive = false;
    com.google.android.accessibility.talkback.remotecontrol.RemoteTouchOverlay.INSTANCE.hideNow();
    if (extendedGesturesController != null) {
      extendedGesturesController.stop();
    }
    stopTouchInteractionMonitor();
    if (floatingKeysController != null) {
      floatingKeysController.stop();
    }
    if (VERSION.SDK_INT >= Build.VERSION_CODES.R && getServiceInfo() != null) {
      for (Display display : WindowUtils.getAllDisplays(getApplicationContext())) {
        setTouchExplorationPassthroughRegion(display.getDisplayId(), new Region());
        setGestureDetectionPassthroughRegion(display.getDisplayId(), new Region());
      }
    }
  }

  private boolean skipShowingTutorialInLaunching() {
    return getResources().getBoolean(R.bool.skip_tutorial_in_launching);
  }

  /**
   * The first-start preferences rewrite (see {@link PrefsSelfHeal}) runs before this service
   * exists, when re-applying the typing preferences cannot take effect: there is no keyboard
   * window yet, so the passthrough region sync is a no-op, and the state an update leaves
   * drifted sits on the framework side. When the rewrite reports a live re-apply still owed
   * for this version, arm it here: it runs once, the first time the passthrough region is
   * armed for the keyboard window.
   */
  private void armPendingLiveReapply() {
    try {
      long pending = PrefsSelfHeal.pendingLiveReapplyVersion(prefs);
      if (pending == 0L || singleTapTypingController == null) {
        return;
      }
      pendingLiveReapplyVersionCode = pending;
      singleTapTypingController.setKeyboardWindowPresentCallback(
          this::consumePendingLiveReapply);
      schedulePostUpdateTouchExplorationReset();
    } catch (Throwable t) {
      LogUtils.w(TAG, "Could not arm the live re-apply of the typing preferences: %s", t);
    }
  }

  private void schedulePostUpdateTouchExplorationReset() {
    cancelPostUpdateTouchExplorationReset();
    if (!supportsTouchScreen
        || PauseController.isPaused()
        || yieldingToOtherScreenReader
        || !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.verifyRuntimeIntegrity(this)
        || !getBooleanPref(
            R.string.pref_explore_by_touch_key, R.bool.pref_explore_by_touch_default)) {
      return;
    }
    Runnable restoreStep =
        () -> {
          postUpdateTouchResetRunnable = null;
          if (!isServiceActive()) {
            return;
          }
          applyTouchExplorationPreference();
          if (FeatureSupport.isMultiFingerGestureSupported() && !yieldingToOtherScreenReader) {
            resetTouchExplorePassThrough();
          }
        };
    Runnable dropStep =
        () -> {
          if (!isServiceActive()) {
            postUpdateTouchResetRunnable = null;
            return;
          }
          if (FeatureSupport.isMultiFingerGestureSupported() && !yieldingToOtherScreenReader) {
            resetTouchExplorePassThrough();
          }
          requestTouchExploration(false);
          postUpdateTouchResetRunnable = restoreStep;
          postUpdateTouchResetHandler.postDelayed(restoreStep, POST_UPDATE_TOUCH_RESET_RESTORE_DELAY_MS);
        };
    postUpdateTouchResetRunnable = dropStep;
    postUpdateTouchResetHandler.postDelayed(dropStep, POST_UPDATE_TOUCH_RESET_START_DELAY_MS);
  }

  private void cancelPostUpdateTouchExplorationReset() {
    if (postUpdateTouchResetRunnable != null) {
      postUpdateTouchResetHandler.removeCallbacks(postUpdateTouchResetRunnable);
      postUpdateTouchResetRunnable = null;
    }
  }

  /** Performs the owed live re-apply, through the same reload a typing change would run. */
  private void consumePendingLiveReapply() {
    if (pendingLiveReapplyVersionCode == 0L) {
      return;
    }
    long version = pendingLiveReapplyVersionCode;
    pendingLiveReapplyVersionCode = 0L;
    try {
      LogUtils.i(
          TAG,
          "Re-applying the typing preferences in the live service after the update to"
              + " version %d",
          version);
      reloadPreferences(getString(R.string.pref_typing_confirmation_key));
      // The stored marker is cleared only once the re-apply has run: clearing it first
      // would lose the re-apply for good if the reload failed.
      PrefsSelfHeal.clearPendingLiveReapply(prefs);
    } catch (Throwable t) {
      // The re-apply is still owed; a later keyboard window retries it.
      pendingLiveReapplyVersionCode = version;
      LogUtils.w(TAG, "The live re-apply of the typing preferences failed: %s", t);
    }
  }

  /** Reloads preferences whenever their values change. */
  private final OnSharedPreferenceChangeListener sharedPreferenceChangeListener =
      (prefs, key) -> {
        LogUtils.d(TAG, "A shared preference changed: %s", key);
        if (ProgressBarAnnouncer.KEY.equals(key)) {
          progressBarAnnouncer.onModeChanged();
          return;
        }
        if (LatencyExperiments.STATIONARY_TOUCH_DELAY_KEY.equals(key)) {
          LatencyExperiments.loadStationaryTouchDelay(prefs);
          return;
        }
        if (LatencyExperiments.PREDICTIVE_SWIPE_DP_KEY.equals(key)) {
          LatencyExperiments.loadPredictiveSwipeDistanceDp(prefs);
          return;
        }
        if (LatencyExperiments.Feature.FAST_DOUBLE_TAP.key.equals(key)) {
          LatencyExperiments.setEnabled(
              LatencyExperiments.Feature.FAST_DOUBLE_TAP, prefs.getBoolean(key, false));
          updateExtendedGestures();
          return;
        }
        if (EdgeGesture.isPreference(key)) {
          if (extendedGesturesController == null) {
            updateExtendedGestures();
          } else {
            extendedGesturesController.refreshEdges(
                isServiceActive() && !PauseController.isPaused() && !yieldingToOtherScreenReader);
            updateTouchInteractionMonitor();
          }
          return;
        }
        if (com.google.android.accessibility.talkback.floatingkeys.FloatingKeySettings.isPreferenceKey(
            key)) {
          if (floatingKeysController == null) {
            updateFloatingKeys();
          } else {
            floatingKeysController.onPreferenceChanged(key);
          }
          return;
        }
        // The prepared announcements may have been worked out with the setting as it was, such as
        // a verbosity setting changed from the reading controls.
        PreparedFocusSpeech.clear();
        // Skip reloadPreferences to avoid the additional of Talkback re-configuration for some
        // settings changes.
        if (getString(R.string.pref_previous_global_window_animation_scale_key).equals(key)
            || getString(R.string.talkback_enabled_count).equals(key)
            || getString(R.string.talkback_off_timestamp).equals(key)
            || PREF_HAS_TRAINING_FINISHED.equals(key)
            || PREF_HAS_ONBOARDING_FINISHED.equals(key)
            || DirectTouchSettings.PREF_SEEN.equals(key)) {
          return;
        }
        if (SettingsProfiles.isWriting()
            || com.google.android.accessibility.talkback.notifications.PerformanceProfile.isWriting()) {
          return;
        }
        reloadPreferences(key);
      };

  /**
   * Reloads the settings after settings profiles changed them, and the keyboard shortcuts when
   * [keyboard] ones changed.
   */
  public void onSettingsProfilesApplied(boolean keyboard) {
    if (serviceState == ServiceStateListener.SERVICE_STATE_INACTIVE) {
      return;
    }
    PreparedFocusSpeech.clear();
    reloadPreferences();
    if (keyboard && keyComboManager != null) {
      keyComboManager.refreshKeyComboModel();
    }
  }

  public void onPerformanceProfileApplied() {
    if (serviceState == ServiceStateListener.SERVICE_STATE_INACTIVE) {
      return;
    }
    PreparedFocusSpeech.clear();
    reloadPreferences();
  }

  public void onLockedBootCompleted(EventId eventId) {
    if (serviceState == ServiceStateListener.SERVICE_STATE_INACTIVE) {
      // onServiceConnected has not completed yet. We need to defer the boot completion
      // callback until after onServiceConnected has run.
      lockedBootCompletedPending = true;
    } else {
      // onServiceConnected has already completed, so we should run the callback now.
      onLockedBootCompletedInternal();
    }
  }

  private void onLockedBootCompletedInternal() {
    applyServiceInfoWithTouchExplorationToggle();
    // Update TTS quietly.
    // If the TTS changes here, it is probably a non-FBE TTS that didn't appear in the TTS
    // engine list when TalkBack initialized during system boot, so we want the change to be
    // invisible to the user.
    pipeline.onBoot(/* quiet= */ true);
    startNotificationReader();
    checkUnlockedBoot();
  }

  /**
   * Runs onUnlockedBootCompleted() as soon as the user is unlocked. BOOT_COMPLETED comes after the
   * rest of the boot's broadcasts, many seconds later on a slow device, and until then Meridian
   * speaks with the engine it could use while locked instead of the user's own.
   */
  private void checkUnlockedBoot() {
    if (unlockedBootCompleted) {
      return;
    }
    if (UserManagerCompat.isUserUnlocked(this)) {
      onUnlockedBootCompleted();
    } else {
      unlockedBootHandler.postDelayed(checkUnlockedBoot, 1000);
    }
  }

  public void onUnlockedBootCompleted() {
    if (unlockedBootCompleted
        || !UserManagerCompat.isUserUnlocked(this)
        || !isServiceActive()
        || pipeline == null) {
      return;
    }
    unlockedBootCompleted = true;
    unlockedBootHandler.removeCallbacks(checkUnlockedBoot);
    final Context appContext = getApplicationContext();
    TalkBackApplication.runPluginSyncAsync(
        "unlockedBootPluginSync",
        () -> {
          TalkBackApplication.runOptionalStep(
              "syncComponents",
              () -> com.google.android.accessibility.talkback.appstore.KeyboardModule.syncComponents(appContext));
          TalkBackApplication.runOptionalStep(
              "syncService",
              () -> com.google.android.accessibility.talkback.appstore.VnspeakIntegration.syncService(appContext));
          TalkBackApplication.runOptionalStep(
              "syncLauncher",
              () -> com.google.android.accessibility.talkback.appstore.MeridianLauncherIntegration.syncLauncher(appContext));
          TalkBackApplication.runOptionalStep(
              "syncSms",
              () -> com.google.android.accessibility.talkback.appstore.MeridianSmsIntegration.syncSms(appContext));
          TalkBackApplication.runOptionalStep(
              "syncRecorder",
              () -> com.google.android.accessibility.talkback.appstore.RecorderIntegration.syncRecorder(appContext));
          TalkBackApplication.runOptionalStep(
              "syncPhone",
              () -> com.google.android.accessibility.talkback.appstore.PhoneIntegration.syncPhone(appContext));
          TalkBackApplication.runOptionalStep(
              "syncAppEnhancements",
              () -> com.google.android.accessibility.talkback.appstore.AppEnhancementIntegration.sync(appContext));
          TalkBackApplication.runOptionalStep(
              "syncAssistant",
              () -> com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.syncAssistant(appContext));
        });
    com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.prepareDirectBoot(this);
    com.google.android.accessibility.talkback.actor.gemini.VpsLiveWebSocket.init(this);
    com.google.android.accessibility.talkback.licensing.ActivationReminder.startService(this);
    com.google.android.accessibility.talkback.licensing.AdminAnnouncement.startService(this);
    initializeClipboardHistory();
    // Update TTS and allow announcement.
    // If the TTS changes here, it is probably a non-FBE TTS that is available after the user
    // unlocks their phone. In this case, the user heard Google TTS at the lock screen, so we
    // should let them know that we're using their preferred TTS now.
    if (pipeline != null) {
      // pipeline can be null if a Boot Complete event arrives in between invocations of onCreated
      // and onServiceConnected.
      pipeline.onBoot(/* quiet= */ false);
    }

    if (labelManager != null) {
      labelManager.onUnlockedBoot();
    }

    if (imageCaptioner != null) {
      imageCaptioner.onUnlockedBoot();
    }

    updateFloatingKeys();
    startScripts();
    if (startupUiGate.onUserUnlocked()) {
      startStartupUi();
    }
  }

  private void initializeClipboardHistory() {
    try {
      ClipboardHistory.restoreLegacyHistory(this);
      com.google.android.accessibility.talkback.clipboard.FavoriteTexts.init(getFilesDir());
      com.google.android.accessibility.talkback.texteditor.EditorDocuments.init(getFilesDir());
      clipboardHistoryCapture = new ClipboardHistoryCapture(this);
      clipboardHistoryCapture.start();
      com.google.android.accessibility.talkback.backup.DataSyncManager.start(this);
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Could not initialize clipboard history after unlock: %s", e);
    }
  }

  private SpeechController.@Nullable Observer notificationSpeechObserver;

  private void detachNotificationSpeechObserver() {
    if (speechController != null && notificationSpeechObserver != null) {
      speechController.removeObserver(notificationSpeechObserver);
    }
    notificationSpeechObserver = null;
  }

  private void startNotificationReader() {
    if (pipeline == null || speechController == null) {
      return;
    }
    detachNotificationSpeechObserver();
    notificationSpeechObserver =
        new SpeechController.Observer() {
          @Override
          public void onSpeechStarting() {}

          @Override
          public void onSpeechCompleted() {
            NotificationReader.onSandFlySpeechIdle();
          }

          @Override
          public void onSpeechPaused() {
            NotificationReader.onSandFlySpeechIdle();
          }
        };
    speechController.addObserver(notificationSpeechObserver);
    NotificationReader.attach(
        this,
        pipeline.getFeedbackReturner(),
        () -> speechController.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_NOTIFICATIONS),
        completedAction -> {
          speechController.stopItem(completedAction);
          return kotlin.Unit.INSTANCE;
        },
        () -> speechController.isSpeaking(),
        // What silences Meridian's own speech silences the notification voice too, and nothing is
        // said while Meridian is paused.
        (overMedia, duringCalls) ->
            !isServiceActive()
                || yieldingToOtherScreenReader
                || speechController.isMute()
                || speechController.getShouldSilentSpeech()
                || PauseController.isPaused()
                || (!duringCalls && isPhoneCallActive())
                || isRecordingQuiet()
                || isMicrophoneActiveAndHeadphoneOff()
                || isSsbActive()
                || (!overMedia && isAudioPlaybackActive()),
        this::isTouchInteracting);
  }

  private void startScripts() {
    if (pipeline != null && speechController != null) {
      startNotificationReader();
      CallLimitController.attach(this, () -> {
        CallAnnouncements.stopSpeech();
        pipeline.getFeedbackReturner().returnFeedback(
            EVENT_ID_UNTRACKED,
            Feedback.speech(
                getString(R.string.call_limit_one_minute_warning),
                SpeakOptions.create()
                    .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
                    .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL
                        | FeedbackItem.FLAG_EXEMPT_FROM_SPEECH_WAIT_CAP)));
      });
      CallAnnouncements.attach(
          this,
          (text, completion) -> {
            boolean accepted = pipeline.getFeedbackReturner().returnFeedback(
                EVENT_ID_UNTRACKED,
                Feedback.speech(
                    text,
                    SpeechController.SpeakOptions.create()
                        .setQueueMode(SpeechController.QUEUE_MODE_QUEUE)
                        .setFlags(
                            FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_PHONE_CALL_ACTIVE
                                | FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE)
                        .setCompletedAction(completion)
                        .setSpeechParams(com.google.android.accessibility.talkback.calls.CallSettings.speechParams(this))));
            if (!accepted) completion.run(SpeechController.STATUS_ERROR);
            return kotlin.Unit.INSTANCE;
          },
          completion -> {
            speechController.stopItem(completion);
            return kotlin.Unit.INSTANCE;
          },
          () -> isServiceActive()
              && !yieldingToOtherScreenReader
              && !speechController.isMute()
              && !speechController.getShouldSilentSpeech()
              && !PauseController.isPaused()
              && !isMicrophoneActiveAndHeadphoneOff()
              && !isSsbActive(),
          () -> speechController.isSpeaking());
      NotificationListService.onSandFlyStarted(this);
      com.google.android.accessibility.talkback.recognition.LotteryCheckReceiver.rescheduleAllPending(this);
    }
    // Scripts have been removed in favor of the App Store.
    Scripts.setHost(null);
  }

  /** What scripts reach in Meridian beyond feedback. */
  private class ScriptServicesImpl implements ScriptServices {
    @Override
    public boolean runCommand(String value) {
      if (gestureController == null) {
        return false;
      }
      gestureController.performAction(value, EVENT_ID_UNTRACKED);
      return true;
    }

    @Override
    public void stopSpeech() {
      if (speechController != null) {
        speechController.interrupt(/* stopTtsSpeechCompletely= */ true);
      }
    }

    @Override
    public boolean isSpeaking() {
      return speechController != null && speechController.isSpeaking();
    }

    @Override
    public boolean isPassThroughActive() {
      return pipeline != null
          && pipeline.getActorState().getPassThroughModeState().isPassThroughModeActive();
    }

    @Override
    public @Nullable String lastSpeech() {
      FeedbackItem last = speechController == null ? null : speechController.getLastUtterance();
      if (last == null) {
        return null;
      }
      CharSequence text =
          EmojiSpeech.restoreOriginalText(SpannableUtils.getCopyableText(last.getAggregateText()));
      return text == null ? null : text.toString().trim();
    }

  }


  @androidx.annotation.Keep
  public boolean isSpeechActive() {
    return speechController != null && speechController.isSpeaking();
  }

  @androidx.annotation.Keep
  public boolean performScreenReaderAction(@Nullable String actionKey) {
    if (gestureController == null || actionKey == null || actionKey.isEmpty()) {
      return false;
    }
    gestureController.performAction(actionKey, com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED);
    return true;
  }

  @androidx.annotation.Keep
  public boolean performScreenReaderGesture(int gestureId) {
    if (gestureController == null) {
      return false;
    }
    gestureController.onGesture(gestureId, com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED);
    return true;
  }

  @androidx.annotation.Keep
  public boolean processVoiceCommand(@Nullable String spokenText) {
    if (voiceCommandProcessor == null || spokenText == null || spokenText.trim().isEmpty()) {
      return false;
    }
    return voiceCommandProcessor.handleSpeechCommand(spokenText, false);
  }

  @androidx.annotation.Keep
  public boolean playEarcon(int soundResId) {
    if (pipeline == null) {
      return false;
    }
    return pipeline.getFeedbackReturner().returnFeedback(
        com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED,
        Feedback.sound(soundResId));
  }

  @androidx.annotation.Keep
  public boolean playOriginalEarcon(int soundResId, float volume) {
    if (pipeline == null || feedbackController == null) {
      return false;
    }
    feedbackController.playAuditoryWithOriginalDefault(
        soundResId, soundResId, 1.0f, volume, true,
        com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED);
    return true;
  }

  @androidx.annotation.Keep
  public boolean vibratePattern(int vibrationResId) {
    if (pipeline == null) {
      return false;
    }
    return pipeline.getFeedbackReturner().returnFeedback(
        com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED,
        Feedback.vibration(vibrationResId));
  }

  @androidx.annotation.Keep
  public boolean setScreenCurtain(boolean enabled) {
    if (pipeline == null) {
      return false;
    }
    return pipeline.getFeedbackReturner().returnFeedback(
        com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED,
        Feedback.dimScreen(
            enabled
                ? Feedback.DimScreen.Action.DIM
                : Feedback.DimScreen.Action.BRIGHTEN));
  }


  public boolean processVoiceCommandFromAssistant(@Nullable String spokenText) {
    if (!com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.available(this)
        || voiceCommandProcessor == null || spokenText == null || spokenText.trim().isEmpty()) {
      return false;
    }
    return voiceCommandProcessor.handleDirectFromAssistant(spokenText);
  }

  public boolean processVoiceCommandFromAssistant(
      @Nullable String spokenText, java.util.function.Consumer<Boolean> completion) {
    if (!com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.available(this)
        || voiceCommandProcessor == null || spokenText == null || spokenText.trim().isEmpty()) {
      completion.accept(false);
      return false;
    }
    return voiceCommandProcessor.handleDirectFromAssistant(spokenText, completion);
  }

  public void cancelVoiceCommandFromAssistant() {
    if (voiceCommandProcessor != null) voiceCommandProcessor.cancelDirectFromAssistant();
  }

  public boolean requestVoiceConfirmation(@Nullable String question, @Nullable Runnable onYes) {
    return requestVoiceConfirmation(question, onYes, () -> {});
  }

  public boolean requestVoiceConfirmation(
      @Nullable String question, @Nullable Runnable onYes, Runnable onNo) {
    if (!com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.available(this)
        || voiceCommandProcessor == null
        || question == null
        || question.trim().isEmpty()
        || onYes == null) {
      return false;
    }
    return voiceCommandProcessor.requestConfirmationFromAssistant(question, onYes, onNo);
  }

  public boolean startAssistantVoiceListening() {
    if (pipeline == null || !com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.available(this)) {
      return false;
    }
    return pipeline.getFeedbackReturner().returnFeedback(
        com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED,
        Feedback.voiceRecognition(
            Feedback.VoiceRecognition.Action.START_LISTENING, /* checkDialog= */ false));
  }

  public boolean requestVoiceAnswer(String question, java.util.function.Consumer<String> answer) {
    return com.google.android.accessibility.talkback.taskassistant.AssistantAvailability.available(this)
        && voiceCommandProcessor != null && answer != null && question != null && !question.trim().isEmpty()
        && voiceCommandProcessor.requestAnswerFromAssistant(question, answer);
  }

  public void cancelAssistantVoiceQuestion() {
    if (voiceCommandProcessor != null) voiceCommandProcessor.cancelPendingConfirmation();
  }

  public void onShutDown() {
    if (shouldLogAliveTime()) {
      analytics.sendAliveTimeLog();
    }
    if (talkBackExitController != null) {
      talkBackExitController.onShutDown();
    }
  }

  private boolean shouldLogAliveTime() {
    // Mis-trigger log also record the alive time as well. This method is for only log alive time
    // individually so ignore the case mis-trigger has logged.
    return ipcClientCallback != null
        && !ipcClientCallback.isTrainingRecentActive()
        && !ipcClientCallback.hasRequestDisableTalkBackFromMistrigger;
  }

  @Override
  public void uncaughtException(Thread thread, Throwable ex) {
    try {
      if (dimScreenController != null) {
        dimScreenController.shutdown();
      }

      if (menuManager != null && menuManager.isMenuShowing()) {
        menuManager.dismissAll();
      }
    } catch (Exception e) {
      // Do nothing.
    } finally {
      if (systemUeh != null
          && getServiceState() != ServiceStateListener.SERVICE_STATE_SHUTTING_DOWN) {
        systemUeh.uncaughtException(thread, ex);
      } else {
        // There is either no default exception handler available, or the service is in the middle
        // of shutting down.
        // If the service is in the middle of shutting down exceptions would cause the service to
        // crash.
        LogUtils.e(TAG, "Received exception while shutting down.", ex);
      }
    }
  }

  public void setTestingListener(TalkBackListener testingListener) {
    accessibilityEventProcessor.setTestingListener(testingListener);
  }

  public InputModeTracker getInputModeTracker() {
    return inputModeTracker;
  }

  public void registerTalkBackExitEventListener() {
    if (talkBackExitController != null) {
      addEventListener(talkBackExitController);
    }
  }

  public void unregisterTalkBackExitEventListener() {
    if (talkBackExitController != null) {
      postRemoveEventListener(talkBackExitController);
    }
  }

  /** Returns the collection state. */
  public CollectionState getCollectionState() {
    return collectionState;
  }

  /** Runnable to run after announcing "TalkBack off". */
  private static final class DisableTalkBackCompleteAction implements UtteranceCompleteRunnable {
    boolean isDone = false;

    @Override
    public void run(int status) {
      synchronized (DisableTalkBackCompleteAction.this) {
        isDone = true;
        DisableTalkBackCompleteAction.this.notifyAll();
      }
    }
  }

  /** Notifier notifies when TalkBack state changed. */
  public static class TalkbackServiceStateNotifier {
    private final Set<TalkBackServiceStateChangeListener> serviceStateChangeListeners;
    private static TalkbackServiceStateNotifier serviceStateChangeNotifier;

    public static TalkbackServiceStateNotifier getInstance() {
      if (serviceStateChangeNotifier == null) {
        serviceStateChangeNotifier = new TalkbackServiceStateNotifier();
      }
      return serviceStateChangeNotifier;
    }

    private TalkbackServiceStateNotifier() {
      serviceStateChangeListeners = ConcurrentHashMap.newKeySet();
    }

    private void notifyTalkBackServiceStateChanged(boolean enabled) {
      for (TalkBackServiceStateChangeListener serviceStateChangeListener :
          serviceStateChangeListeners) {
        serviceStateChangeListener.onServiceStateChange(enabled);
      }
    }

    public void registerTalkBackServiceStateChangeListener(
        TalkBackServiceStateChangeListener listener) {
      serviceStateChangeListeners.add(listener);
    }

    public void unregisterTalkBackServiceStateChangeListener(
        TalkBackServiceStateChangeListener listener) {
      serviceStateChangeListeners.remove(listener);
    }

    /** Notifies TalkBackService state changed events. */
    public interface TalkBackServiceStateChangeListener {
      /** Callbacks when TalkBackService state changed. */
      void onServiceStateChange(boolean isServiceActive);
    }
  }

  private void resetTouchExplorePassThrough() {
    if (pipeline != null && FeatureSupport.supportPassthrough()) {
      pipeline
          .getFeedbackReturner()
          .returnFeedback(
              Performance.EVENT_ID_UNTRACKED, Feedback.passThroughMode(DISABLE_PASSTHROUGH));
    }
  }

  protected Pipeline.@Nullable FeedbackReturner getFeedbackReturner() {
    if (pipeline != null) {
      return pipeline.getFeedbackReturner();
    }
    return null;
  }

  public @Nullable Statistics getPerformanceStatisticsByLabelAndStageId(
      String label, @StageId int stageId) {
    return Performance.getInstance().getStatisticsByLabelAndStageId(label, stageId);
  }

  final DumpComponent componentNodeHierarchy =
      new DumpComponent(
          "node_hierarchy",
          "dump the node hierarchy of the current layout as TalkBack perceives them (DEBUG mode"
              + " only)",
          getConditionDefaultVerboseOnly(),
          dumpLogger -> {
            if (!IS_DEBUG_BUILD) {
              dumpLogger.log("Can not dump information for node_hierarchy in a non-debug type.");
              return Unit.INSTANCE;
            }
            dumpLogger.log("Current Node Hierarchy:");
            TreeDebug.logNodeTreesOnAllDisplays(this, dumpLogger);
            dumpLogger.log("");
            return Unit.INSTANCE;
          });
  final DumpComponent componentBasicInfo =
      new DumpComponent(
          "basic_info",
          "dump the basic information of the TalkBackService",
          dumpLogger -> {
            dumpBasicInfo(dumpLogger);
            return Unit.INSTANCE;
          });
  final DumpComponent componentDevInfo =
      new DumpComponent(
          "dev_info",
          "dump the developer information of the TalkBackService",
          dumpLogger -> {
            dumpDevInfo(dumpLogger);
            return Unit.INSTANCE;
          });
  final DumpComponent componentGestureMapping =
      new DumpComponent(
          "gesture_mapping",
          "dump the gesture mapping in the TalkBackService settings",
          dumpLogger -> {
            dumpGestureMapping(dumpLogger);
            return Unit.INSTANCE;
          });
  final DumpComponent componentCompositorState =
      new DumpComponent(
          "compositor_state",
          "dump the compositor state relevant to the feedback and its control logic of the"
              + " TalkBackService",
          dumpLogger -> {
            dumpCompositorState(dumpLogger);
            return Unit.INSTANCE;
          });
  final DumpComponent componentSpeechController =
      new DumpComponent(
          "speech_controller",
          "dump the supported languages in the speech controller",
          dumpLogger -> {
            dumpSpeechController(dumpLogger);
            return Unit.INSTANCE;
          });
  final DumpComponent componentPerfMetrics =
      new DumpComponent(
          "perf_metrics",
          "dump the metrics from the performance recorder",
          getConditionGivenArgs(),
          dumpLogger -> {
            Performance.getInstance().dump(dumpLogger);
            return Unit.INSTANCE;
          });
  final DumpComponent componentPerfMetricsClear =
      new DumpComponent(
          "clear_perf_metrics",
          "clear the metrics in the performance recorder",
          getConditionGivenArgs(),
          dumpLogger -> {
            Performance.getInstance().clearAllStatsAndRecords(dumpLogger);
            TraversalTreeCache.resetOrderCacheStats();
            EventProcessingStats.reset();
            return Unit.INSTANCE;
          });
  final DumpComponent componentSpeechCache =
      new DumpComponent(
          "speech_cache",
          "dump the window title of the cached speech",
          getConditionDefault(),
          dumpLogger -> {
            if (speechCacheController != null) {
              speechCacheController.dump(dumpLogger);
            }
            return Unit.INSTANCE;
          });
  final DumpComponent componentHelp =
      new DumpComponent(
          "help",
          "show the help message",
          getConditionGivenArgs(),
          dumpLogger -> {
            dumpLogger.log("adb shell dumpsys activity service TalkBackService [components...]");
            dumpLogger.log("");
            dumpLogger.log(
                "usage1: `adb shell dumpsys activity service TalkBackService` - no parameter"
                    + " request would dump all DEFAULT components");
            dumpLogger.log(
                "usage2: `adb shell dumpsys activity service TalkBackService help` - show the help"
                    + " message");
            dumpLogger.log(
                "usage3: `adb shell dumpsys activity service TalkBackService help basic_info` -"
                    + " show the help message and the basic information of the TalkBack");
            dumpLogger.log("");
            for (DumpComponent component : this.dumpComponents) {
              dumpLogger.log(
                  "%s: %s\n  %s",
                  component.component1(), component.conditionToString(), component.component2());
            }
            return Unit.INSTANCE;
          });
  private ImmutableList<DumpComponent> dumpComponents = null;

  protected void inflateDumpComponents(List<DumpComponent> outDumpComponentList) {
    dumpComponents =
        ImmutableList.sortedCopyOf(
            Comparator.comparing(DumpComponent::component1),
            Stream.of(
                    componentBasicInfo,
                    componentCompositorState,
                    componentDevInfo,
                    componentGestureMapping,
                    componentHelp,
                    componentNodeHierarchy,
                    componentPerfMetrics,
                    componentPerfMetricsClear,
                    componentSpeechController,
                    componentSpeechCache)
                .collect(toCollection(() -> outDumpComponentList)));
  }

  @Override
  protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
    super.dump(fd, writer, args);
    if (dumpComponents == null) {
      writer.println("TalkBackService hasn't been initialized due to null dumpComponents.");
      return;
    }
    writer.println(
        "============ Talkback Service Dump: args=" + TextUtils.join(",", args) + " ============");

    Set<String> argsSet = new HashSet<>(Arrays.asList(args));
    Logger dumpLogger = (format, formatArgs) -> writer.println(String.format(format, formatArgs));

    TalkBackServiceDumpHelper.dump(dumpLogger, argsSet, dumpComponents);
  }

  private void dumpGestureMapping(Logger dumpLogger) {
    if (gestureShortcutMapping != null) {
      gestureShortcutMapping.dump(dumpLogger);
    }
  }

  private void dumpCompositorState(Logger dumpLogger) {
    if (globalVariables != null) {
      globalVariables.dump(dumpLogger);
    }
  }

  private void dumpSpeechController(Logger dumpLogger) {
    if (speechController != null) {
      Set<Locale> talkbackLanguages = speechController.state.getLanguages("TALKBACK");
      Set<Locale> selectToSpeakLanguages =
          (talkbackLanguages != null)
              ? null
              : speechController.state.getLanguages("SELECT_TO_SPEAK");
      if (talkbackLanguages == null && selectToSpeakLanguages == null) {
        talkbackLanguages = speechController.state.getLanguages();
      }
      speechController.dump(dumpLogger, talkbackLanguages);
    }
  }

  private void dumpBasicInfo(Logger dumpLogger) {
    dumpLogger.log("TalkBackService basic information: ");
    dumpLogger.log("  versionName=" + PackageManagerUtils.getVersionName(this));
    dumpLogger.log("  versionCode=" + PackageManagerUtils.getVersionCode(this));
    dumpLogger.log("  Debug log=" + LogUtils.isEnabled());
    dumpLogger.log("  Build.VERSION.SDK_INT=" + VERSION.SDK_INT);
    dumpLogger.log(
        "  BuildConfig.DEBUG=" + com.google.android.accessibility.utils.BuildConfig.DEBUG);
    dumpLogger.log("  Flags.BUILD_TYPE=" + Flags.BUILD_TYPE);
    dumpLogger.log("  MaterialFlags.BUILD_TYPE=" + MaterialFlags.BUILD_TYPE);
    dumpLogger.log("");
  }

  private void dumpDevInfo(Logger dumpLogger) {
    dumpLogger.log("TalkBackService developer information: ");
    SharedPreferences sharedPreferences = prefs;
    if (sharedPreferences == null) {
      dumpLogger.log(
          "  TalkBackService hasn't been connected and SharedPreferences hasn't been initialized.");
      return;
    }
    Resources res = getResources();

    dumpLogger.log(
        String.format(
            "  %s=%b",
            res.getString(R.string.title_pref_tts_overlay),
            SharedPreferencesUtils.getBooleanPref(
                prefs, res, R.string.pref_tts_overlay_key, R.bool.pref_tts_overlay_default)));
    dumpLogger.log(
        String.format(
            "  %s=%b",
            res.getString(R.string.title_pref_multiple_gesture_set),
            SharedPreferencesUtils.getBooleanPref(
                prefs,
                res,
                R.string.pref_multiple_gesture_set_key,
                R.bool.pref_multiple_gesture_set_default)));
    dumpLogger.log(
        String.format(
            "  %s=%b",
            res.getString(R.string.title_pref_echo_recognized_text_speech),
            SharedPreferencesUtils.getBooleanPref(
                prefs,
                res,
                R.string.pref_echo_recognized_text_speech_key,
                R.bool.pref_echo_recognized_text_default)));

    dumpLogger.log(
        String.format(
            "  %s=%b",
            res.getString(R.string.title_pref_explore_by_touch),
            SharedPreferencesUtils.getBooleanPref(
                prefs,
                res,
                R.string.pref_explore_by_touch_reflect_key,
                R.bool.pref_explore_by_touch_default)));
    dumpLogger.log(
        String.format(
            "  %s=%b",
            res.getString(R.string.title_pref_debug_log),
            SharedPreferencesUtils.getBooleanPref(
                prefs, res, R.string.pref_debug_log_key, R.bool.pref_debug_log_default)));

    dumpLogger.log("");
  }

  /**
   * Whether the active window is System UI's, such as the notification shade, quick settings or the
   * lock screen. These are system windows, which don't change the app in front, as closing them
   * sends no event for the app under them.
   */
  private boolean isSystemUiActive() {
    if (systemUiActiveForGestures != null) return systemUiActiveForGestures;
    for (AccessibilityWindowInfo window : AccessibilityServiceCompatUtils.getWindows(this)) {
      if (!window.isActive()) {
        continue;
      }
      @Nullable AccessibilityNodeInfo root = window.getRoot();
      if (root == null) return false;
      systemUiActiveForGestures =
          AppGestures.SYSTEM_UI.contentEquals(String.valueOf(root.getPackageName()));
      return systemUiActiveForGestures;
    }
    return false;
  }

  /**
   * Whether a window of [windowType] from [packageName] counts as an app's window, or one of
   * Meridian's own overlays, rather than the keyboard or a system window. When its window can't
   * be told, only the system UI's windows count as not an app's.
   */
  private static boolean isAppWindowType(int windowType, @Nullable CharSequence packageName) {
    switch (windowType) {
      case AccessibilityWindowInfo.TYPE_APPLICATION:
      case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY:
        return true;
      case AccessibilityWindowInfoUtils.WINDOW_TYPE_NONE:
        return !"com.android.systemui".contentEquals(String.valueOf(packageName));
      default:
        return false;
    }
  }

  private void updateAccessibilityEventSubscriptions(int eventTypes) {
    AccessibilityServiceInfo info = getServiceInfo();
    if (info != null && info.eventTypes != eventTypes) {
      info.eventTypes = eventTypes;
      setServiceInfo(info);
    }
  }

  private void updateRideAppAccessibility(@Nullable CharSequence packageName) {
    AccessibilityServiceInfo info = getServiceInfo();
    if (info == null) return;
    int flags = com.google.android.accessibility.utils.RideAppAccessibility.serviceFlags(
        info.flags, packageName);
    if (flags == info.flags) return;
    info.flags = flags;
    setServiceInfo(info);
    TraversalTreeCache.clear("ride app accessibility views changed");
    PreparedFocusSpeech.clear();
  }
}

