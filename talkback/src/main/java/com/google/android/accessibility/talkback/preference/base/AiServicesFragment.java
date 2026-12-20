/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.preference.base;

import android.os.Bundle;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.actor.gemini.UnifiedAiSettingsController;

/** Unified AI settings screen with Online/Offline and provider/model dropdowns. */
public class AiServicesFragment extends TalkbackBaseFragment {

  private UnifiedAiSettingsController controller;

  public AiServicesFragment() {
    super(R.xml.ai_services_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return "AI trực tuyến và ngoại tuyến";
  }

  @Override
  public void onCreate(Bundle savedInstanceState) {
    controller = new UnifiedAiSettingsController(this);
    super.onCreate(savedInstanceState);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    controller.setUp();
  }

  @Override
  public void onStart() {
    super.onStart();
    controller.onStart();
  }

  @Override
  public void onStop() {
    controller.onStop();
    super.onStop();
  }

  @Override
  public void onResume() {
    super.onResume();
    controller.onResume();
  }
}
