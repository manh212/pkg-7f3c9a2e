package com.google.android.accessibility.test;

import android.view.accessibility.AccessibilityNodeInfo;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;

@Implements(AccessibilityNodeInfo.class)
public class FlaggedNodeShadow extends ShadowAccessibilityNodeInfo {
  @RealObject private AccessibilityNodeInfo node;

  @Implementation(minSdk = 33)
  protected AccessibilityNodeInfo getParent(int prefetchingStrategy) {
    return node.getParent();
  }

  @Implementation(minSdk = 33)
  protected AccessibilityNodeInfo getChild(int index, int prefetchingStrategy) {
    return node.getChild(index);
  }
}
