package com.google.android.accessibility.talkback.recognition

import android.content.Context
import com.google.android.accessibility.talkback.appstore.FeaturePlugins

internal fun lotteryEngine(context: Context): LotteryPlugin? =
  FeaturePlugins.newEngine(
    context, FeaturePlugins.LOTTERY, FeaturePlugins.LOTTERY_CLASS, LotteryPlugin::class.java
  )
