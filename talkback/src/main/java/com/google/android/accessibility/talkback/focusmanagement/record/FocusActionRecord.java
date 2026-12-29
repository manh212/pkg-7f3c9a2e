/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.google.android.accessibility.talkback.focusmanagement.record;

import static com.google.android.accessibility.utils.AccessibilityNodeInfoUtils.toStringShort;

import android.os.Build;
import android.os.Trace;
import android.text.TextUtils;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.focusmanagement.record.NodePathDescription.Deadline;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.ConcurrentNodeQueries;
import com.google.android.accessibility.utils.NodeQueryExecutor;
import com.google.android.accessibility.utils.AccessibilityNode;
import com.google.android.accessibility.utils.Filter;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.PackageManagerUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.Objects;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * A record of TalkBack performing {@link AccessibilityNodeInfoCompat#ACTION_ACCESSIBILITY_FOCUS}
 * action.
 */
public class FocusActionRecord {
  private static final String TAG = "FocusActionRecord";

  /**
   * Time when the accessibility focus action is performed. Initialized with
   * SystemClock.uptimeMillis().
   */
  private final long actionTime;
  /** Node being accessibility focused. */
  private final @NonNull AccessibilityNodeInfoCompat focusedNode;
  /**
   * Describes how to find focused node from root node. In web content, it leaves out the ancestors'
   * positions among their siblings, which {@link #siblingContext} adds when they are needed.
   */
  private final @Nullable NodePathDescription nodePathDescription;
  /** For a node in web content, the node path with positions among siblings. Shared by copies. */
  private final @Nullable PathWithSiblingContext siblingContext;
  private final @Nullable DeferredPath deferredPath;
  /** Extra information about source focus action. */
  private final @NonNull FocusActionInfo extraInfo;
  /** Unique id for the node */
  private final String uniqueId;
  private final @Nullable EventId originEventId;
  private final boolean collectionItem;

  public @Nullable EventId getOriginEventId() {
    return originEventId;
  }

  private static @Nullable String compoundPackageNameAndUniqueId(
      @Nullable AccessibilityNodeInfoCompat nodeInfo) {
    if (nodeInfo == null) {
      return null;
    }
    String compoundId = nodeInfo.getUniqueId();
    if (compoundId != null) {
      compoundId = String.valueOf(nodeInfo.getPackageName()) + ':' + compoundId;
    }
    return compoundId;
  }

  /**
   * Constructs a FocusActionRecord.
   *
   * @param focusedNode Node being accessibility focused.
   * @param extraInfo Extra information defined by action performer.
   * @param actionTime Time when focus action happens. Got by {@link SystemClock#uptimeMillis()}.
   */
  public FocusActionRecord(
      @NonNull AccessibilityNodeInfoCompat focusedNode,
      @NonNull FocusActionInfo extraInfo,
      long actionTime) {
    this(focusedNode, extraInfo, actionTime, null);
  }

  public FocusActionRecord(
      @NonNull AccessibilityNodeInfoCompat focusedNode,
      @NonNull FocusActionInfo extraInfo,
      long actionTime,
      @Nullable EventId originEventId) {
    this(
        focusedNode,
        extraInfo,
        actionTime,
        canReadPathInBackground(focusedNode) ? PATH_EXECUTOR : null,
        null,
        originEventId);
  }

  @VisibleForTesting
  FocusActionRecord(
      @NonNull AccessibilityNodeInfoCompat focusedNode,
      @NonNull FocusActionInfo extraInfo,
      long actionTime,
      @Nullable Executor executor,
      @Nullable Supplier<NodePathDescription> pathReader) {
    this(focusedNode, extraInfo, actionTime, executor, pathReader, null);
  }

  private FocusActionRecord(
      @NonNull AccessibilityNodeInfoCompat focusedNode,
      @NonNull FocusActionInfo extraInfo,
      long actionTime,
      @Nullable Executor executor,
      @Nullable Supplier<NodePathDescription> pathReader,
      @Nullable EventId originEventId) {
    this.focusedNode = focusedNode;
    boolean web = WebInterfaceUtils.supportsWebActions(focusedNode);
    if (executor != null) {
      AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
      Supplier<NodePathDescription> reader = pathReader;
      if (reader == null) {
        reader = web
            ? () -> NodePathDescription.obtainWithoutSiblingContext(copy)
            : () -> NodePathDescription.obtainPrefetchingSiblings(copy);
      }
      deferredPath = new DeferredPath(executor, reader, /* addSiblingContext= */ web);
      nodePathDescription = null;
      siblingContext = null;
    } else if (web) {
      nodePathDescription = NodePathDescription.obtainWithoutSiblingContext(focusedNode);
      siblingContext = new PathWithSiblingContext(nodePathDescription);
      deferredPath = null;
    } else {
      nodePathDescription = NodePathDescription.obtain(focusedNode);
      siblingContext = null;
      deferredPath = null;
    }
    collectionItem =
        nodePathDescription != null
            && !WebInterfaceUtils.supportsWebActions(focusedNode)
            && nodePathDescription.hasCollectionItemAncestor();
    this.extraInfo = extraInfo;
    this.actionTime = actionTime;
    this.uniqueId = compoundPackageNameAndUniqueId(focusedNode);
    this.originEventId = originEventId;
  }

  /** Constructs FocusActionRecord. Used internally by {@link #copy(FocusActionRecord)}. */
  private FocusActionRecord(
      @NonNull AccessibilityNodeInfoCompat focusedNode,
      @Nullable NodePathDescription nodePathDescription,
      @Nullable PathWithSiblingContext siblingContext,
      @Nullable DeferredPath deferredPath,
      @NonNull FocusActionInfo extraInfo,
      long actionTime,
      String uniqueId,
      @Nullable EventId originEventId,
      boolean collectionItem) {
    this.focusedNode = focusedNode;
    this.nodePathDescription = nodePathDescription == null ? null : new NodePathDescription(nodePathDescription);
    this.siblingContext = siblingContext;
    this.deferredPath = deferredPath;
    this.extraInfo = extraInfo;
    this.actionTime = actionTime;
    this.uniqueId = uniqueId;
    this.originEventId = originEventId;
    this.collectionItem = collectionItem;
  }

  /** Returns an instance of the focused node. */
  public @NonNull AccessibilityNodeInfoCompat getFocusedNode() {
    return focusedNode;
  }

  /**
   * Returns reference to node-path. In web content, the first call asks the app for the siblings of
   * the focused node's ancestors.
   */
  public @NonNull NodePathDescription getNodePathDescription() {
    return getNodePathDescription(Deadline.afterSearchTimeLimit());
  }

  /**
   * Like {@link #getNodePathDescription()}, but stops asking the app for siblings at {@code
   * deadline}. The positions not read by then are read by the next call.
   */
  private @NonNull NodePathDescription getNodePathDescription(@NonNull Deadline deadline) {
    return getNodePathDescription(deadline, new NodePathDescription.Recovery());
  }

  private @NonNull NodePathDescription getNodePathDescription(
      Deadline deadline, NodePathDescription.Recovery recovery) {
    if (deferredPath != null) {
      RecordedPath recorded = deferredPath.get(deadline);
      return recorded.withSiblings == null ? recorded.base
          : recorded.withSiblings.get(deadline, recovery);
    }
    if (nodePathDescription == null) return NodePathDescription.empty();
    return siblingContext == null ? nodePathDescription
        : siblingContext.get(deadline, recovery);
  }

  /**
   * Returns the focused node and its ancestors, which is enough to find whether a node is one of
   * them with {@link NodePathDescription#containsNodeByHashAndIdentity}. Waits for a path that is
   * still being read on a worker thread; optional cache warming uses {@link #getReadyAncestorNodes}.
   */
  public @NonNull NodePathDescription getAncestorIdentityPath() {
    return getAncestorIdentityPath(Deadline.afterSearchTimeLimit());
  }

  private @NonNull NodePathDescription getAncestorIdentityPath(Deadline deadline) {
    return deferredPath != null ? deferredPath.get(deadline).base
        : nodePathDescription == null ? NodePathDescription.empty() : nodePathDescription;
  }

  /** Cache warming is optional: it must never wait for an independent history snapshot. */
  public List<AccessibilityNodeInfoCompat> getReadyAncestorNodes() {
    if (deferredPath == null && nodePathDescription == null) return Collections.emptyList();
    if (deferredPath != null && !deferredPath.task.isDone()) return Collections.emptyList();
    return getAncestorIdentityPath().getSavedAncestorNodes();
  }

  private static boolean isChromiumDocument(AccessibilityNodeInfoCompat node) {
    return TextUtils.equals("rootWebArea", AccessibilityNodeInfoUtils.getChromeRole(node));
  }

  boolean isOppositeWebTarget(AccessibilityNodeInfoCompat candidate, int direction,
      boolean unsolicited) {
    if (candidate.getUniqueId() == null || focusedNode.getUniqueId() == null) return false;
    if (!unsolicited) {
      android.graphics.Rect start = new android.graphics.Rect();
      android.graphics.Rect end = new android.graphics.Rect();
      focusedNode.getBoundsInScreen(start);
      candidate.getBoundsInScreen(end);
      if (start.isEmpty() || end.isEmpty()
          || (direction > 0 ? end.bottom > start.top : end.top < start.bottom)) return false;
    }
    List<AccessibilityNodeInfoCompat> saved = getReadyAncestorNodes();
    if (saved.size() < 2 || !sameWebNode(saved.get(0), focusedNode)) return false;
    long deadline = android.os.SystemClock.uptimeMillis() + 8;
    AccessibilityNodeInfoCompat branch = candidate;
    for (int depth = 0; depth < 32 && android.os.SystemClock.uptimeMillis() < deadline; depth++) {
      if (isChromiumDocument(branch)) return false;
      AccessibilityNodeInfoCompat parent = branch.getParent();
      if (parent == null || parent.getUniqueId() == null) return false;
      for (int i = 1; i < saved.size(); i++) {
        if (!sameWebNode(saved.get(i), parent)) continue;
        AccessibilityNodeInfoCompat oldBranch = saved.get(i - 1);
        if (sameWebNode(oldBranch, branch)) return false;
        int from = -1;
        int to = -1;
        for (int j = 0; j < Math.min(32, parent.getChildCount()); j++) {
          if (android.os.SystemClock.uptimeMillis() >= deadline) return false;
          AccessibilityNodeInfoCompat child = parent.getChild(j);
          if (child == null) return false;
          if (sameWebNode(child, oldBranch)) from = j;
          if (sameWebNode(child, branch)) to = j;
          if (from >= 0 && to >= 0) return direction > 0 ? to < from : to > from;
        }
        return false;
      }
      branch = parent;
    }
    return false;
  }

  @Nullable AccessibilityNodeInfoCompat recoverFromWebItem(AccessibilityNodeInfoCompat current) {
    long deadline = android.os.SystemClock.uptimeMillis() + 12;
    for (int depth = 0; depth < 48 && current != null; depth++) {
      if (android.os.SystemClock.uptimeMillis() >= deadline) break;
      if (isChromiumDocument(current)) {
        if (current.getUniqueId() == null) return null;
        for (AccessibilityNodeInfoCompat saved : getReadyAncestorNodes()) {
          if (isChromiumDocument(saved)) {
            return sameWebNode(saved, current) ? getSurvivingWebPivot(current) : null;
          }
        }
        return null;
      }
      current = current.getParent();
    }
    return null;
  }

  static boolean sameWebNode(AccessibilityNodeInfoCompat saved, AccessibilityNodeInfoCompat live) {
    if (saved.getWindowId() != live.getWindowId()
        || !TextUtils.equals(saved.getPackageName(), live.getPackageName())) return false;
    String id = saved.getUniqueId();
    if (id != null) return id.equals(live.getUniqueId());
    return saved.equals(live) && sameWebLabel(saved, live);
  }

  private static boolean sameWebLabel(AccessibilityNodeInfoCompat saved, AccessibilityNodeInfoCompat live) {
    return (!TextUtils.isEmpty(saved.getText()) || !TextUtils.isEmpty(saved.getContentDescription()))
        && TextUtils.equals(saved.getText(), live.getText())
        && TextUtils.equals(saved.getContentDescription(), live.getContentDescription())
        && TextUtils.equals(saved.getClassName(), live.getClassName())
        && TextUtils.equals(AccessibilityNodeInfoUtils.getChromeRole(saved),
            AccessibilityNodeInfoUtils.getChromeRole(live));
  }

  private static boolean belongsToDocument(AccessibilityNodeInfoCompat node,
      AccessibilityNodeInfoCompat document, long deadline) {
    for (int depth = 0; depth < 48 && node != null; depth++) {
      if (isChromiumDocument(node) && sameWebNode(document, node)) return true;
      if (android.os.SystemClock.uptimeMillis() >= deadline) return false;
      node = node.getParent();
    }
    return false;
  }

  @Nullable AccessibilityNodeInfoCompat liveWebItemInRoot(AccessibilityNodeInfoCompat root) {
    if (focusedNode.isEditable() || focusedNode.isPassword()
        || root.getWindowId() != focusedNode.getWindowId()
        || !TextUtils.equals(root.getPackageName(), focusedNode.getPackageName())
        || !WebInterfaceUtils.isWebDocumentRoot(root)) return null;
    long deadline = android.os.SystemClock.uptimeMillis() + 20L;
    AccessibilityNodeInfoCompat live = AccessibilityNodeInfoCompat.obtain(focusedNode);
    if (!live.refresh() || !sameWebNode(focusedNode, live) || live.isEditable()
        || !WebInterfaceUtils.supportsWebActions(live) || WebInterfaceUtils.isWebDocumentRoot(live)) {
      return null;
    }
    AccessibilityNodeInfoCompat parent = live;
    for (int i = 0; i < 64 && android.os.SystemClock.uptimeMillis() < deadline; i++) {
      parent = i == 0 ? parent.getParent(AccessibilityNodeInfoCompat.FLAG_PREFETCH_ANCESTORS)
          : parent.getParent();
      if (parent == null || parent.getWindowId() != root.getWindowId()) return null;
      if (parent.equals(root) && TextUtils.equals(parent.getPackageName(), root.getPackageName())
          && TextUtils.equals(parent.getUniqueId(), root.getUniqueId())
          && WebInterfaceUtils.isWebDocumentRoot(parent)) return live;
      if (isChromiumDocument(parent) && isChromiumDocument(root)) return null;
    }
    return null;
  }

  public @Nullable AccessibilityNodeInfoCompat getSurvivingWebPivot(
      @Nullable AccessibilityNodeInfoCompat documentRoot) {
    if (WebInterfaceUtils.isWebDocumentRoot(focusedNode)
        || !WebInterfaceUtils.supportsWebActions(focusedNode)) return null;
    long deadline = android.os.SystemClock.uptimeMillis() + 24;
    if (documentRoot != null) {
      if (documentRoot.getWindowId() != focusedNode.getWindowId()
          || !WebInterfaceUtils.isWebDocumentRoot(documentRoot)
          || !TextUtils.equals(documentRoot.getPackageName(), focusedNode.getPackageName())) return null;
      if (!isChromiumDocument(documentRoot)) {
        if (documentRoot.getChildCount() != 1) return null;
        documentRoot = documentRoot.getChild(0);
        if (documentRoot == null || !isChromiumDocument(documentRoot)) return null;
      }
    }
    List<AccessibilityNodeInfoCompat> path = getReadyAncestorNodes();
    AccessibilityNodeInfoCompat savedDocument = null;
    for (AccessibilityNodeInfoCompat ancestor : path) {
      if (!isChromiumDocument(ancestor)) continue;
      savedDocument = ancestor;
      if (documentRoot == null || sameWebNode(ancestor, documentRoot)) break;
    }
    if (documentRoot == null) {
      if (savedDocument == null) return null;
      documentRoot = AccessibilityNodeInfoCompat.obtain(savedDocument);
      if (!documentRoot.refresh() || !isChromiumDocument(documentRoot)) return null;
    }
    if (savedDocument != null && !sameWebNode(savedDocument, documentRoot)) return null;
    AccessibilityNodeInfoCompat live = AccessibilityNodeInfoCompat.obtain(focusedNode);
    if (live.refresh() && sameWebNode(focusedNode, live)
        && WebInterfaceUtils.supportsWebActions(live) && !WebInterfaceUtils.isWebDocumentRoot(live)
        && ((savedDocument != null && savedDocument.getUniqueId() != null && uniqueId != null)
            || belongsToDocument(live, documentRoot, deadline))) return live;
    if (savedDocument == null || path.size() < 2 || !path.get(0).equals(focusedNode)
        || android.os.SystemClock.uptimeMillis() >= deadline) return null;
    AccessibilityNodeInfoCompat parent = AccessibilityNodeInfoCompat.obtain(path.get(1));
    if (!parent.refresh() || !sameWebNode(path.get(1), parent)
        || !belongsToDocument(parent, documentRoot, deadline)) return null;
    AccessibilityNodeInfoCompat neighborMatch =
        getAncestorIdentityPath().betweenWebNeighbors(parent, focusedNode, deadline);
    return neighborMatch != null ? neighborMatch : findWebReplacement(parent, deadline);
  }

  @VisibleForTesting
  public @Nullable AccessibilityNodeInfoCompat findWebReplacement(
      AccessibilityNodeInfoCompat parent, long deadline) {
    int count = parent.getChildCount();
    if (count > 32) return null;
    AccessibilityNodeInfoCompat match = null;
    for (int i = 0; i < count; i++) {
      if (android.os.SystemClock.uptimeMillis() >= deadline) return null;
      AccessibilityNodeInfoCompat child = parent.getChild(i);
      if (child == null) return null;
      if (child.getWindowId() != focusedNode.getWindowId()
          || !TextUtils.equals(focusedNode.getPackageName(), child.getPackageName())
          || !sameWebLabel(focusedNode, child) || !WebInterfaceUtils.supportsWebActions(child)
          || WebInterfaceUtils.isWebDocumentRoot(child)) continue;
      if (match != null) return null;
      match = child;
    }
    return match != null && match.isVisibleToUser() ? match : null;
  public @Nullable AccessibilityNodeInfoCompat getSurvivingWebPivot(
      @NonNull AccessibilityNodeInfoCompat documentRoot) {
    if (focusedNode.getWindowId() != documentRoot.getWindowId()
        || focusedNode.equals(documentRoot)
        || WebInterfaceUtils.isWebDocumentRoot(focusedNode)
        || !WebInterfaceUtils.supportsWebActions(focusedNode)
        || !WebInterfaceUtils.isWebDocumentRoot(documentRoot)) {
      return null;
    }
    if (!"rootWebArea".contentEquals(
        String.valueOf(AccessibilityNodeInfoUtils.getChromeRole(documentRoot)))) {
      if (documentRoot.getChildCount() != 1) {
        return null;
      }
      AccessibilityNodeInfoCompat child = documentRoot.getChild(0);
      if (child == null || !"rootWebArea".contentEquals(
          String.valueOf(AccessibilityNodeInfoUtils.getChromeRole(child)))) {
        return null;
      }
      documentRoot = child;
    }
    String documentId = compoundPackageNameAndUniqueId(documentRoot);
    List<AccessibilityNodeInfoCompat> readyAncestors = getReadyAncestorNodes();
    boolean verifiedFromSavedAncestors = false;
    if (documentId != null) {
      for (AccessibilityNodeInfoCompat ancestor : readyAncestors) {
        if ("rootWebArea".contentEquals(
            String.valueOf(AccessibilityNodeInfoUtils.getChromeRole(ancestor)))) {
          String ancestorDocId = compoundPackageNameAndUniqueId(ancestor);
          if (documentId.equals(ancestorDocId)) {
            verifiedFromSavedAncestors = true;
            break;
          }
        // A nested document root does not match the enclosing input document; keep
        // scanning saved ancestors so its items can use the enclosing document.
        }
      }
    }
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
    boolean exists = copy.refresh();
    if (exists
        && matchesSavedIdentity(copy, uniqueId)
        && WebInterfaceUtils.supportsWebActions(copy)
        && !WebInterfaceUtils.isWebDocumentRoot(copy)
        && (verifiedFromSavedAncestors || belongsToWebDocument(copy, documentRoot, documentId))) {
      return copy;
    }
    for (AccessibilityNodeInfoCompat ancestor : readyAncestors) {
      if (ancestor == null
          || ancestor.equals(focusedNode)
          || ancestor.equals(documentRoot)
          || WebInterfaceUtils.isWebDocumentRoot(ancestor)
          || !WebInterfaceUtils.supportsWebActions(ancestor)) {
        continue;
      }
      AccessibilityNodeInfoCompat candidate = AccessibilityNodeInfoCompat.obtain(ancestor);
      if (candidate.refresh()
          && WebInterfaceUtils.supportsWebActions(candidate)
          && !WebInterfaceUtils.isWebDocumentRoot(candidate)
          && candidate.getWindowId() == documentRoot.getWindowId()
          && (verifiedFromSavedAncestors || belongsToWebDocument(candidate, documentRoot, documentId))) {
        return candidate;
      }
    }
    LogUtils.d(TAG, "Lost web focus: saved item exists=%s no surviving anchor", exists);
    return null;
  }

  public @Nullable AccessibilityNodeInfoCompat getSurvivingWebPivotInWindow(int windowId) {
    if (windowId == -1
        || focusedNode.getWindowId() != windowId
        || WebInterfaceUtils.isWebDocumentRoot(focusedNode)
        || !WebInterfaceUtils.supportsWebActions(focusedNode)) {
      return null;
    }
    AccessibilityNodeInfoCompat copy = AccessibilityNodeInfoCompat.obtain(focusedNode);
    if (copy.refresh()
        && matchesSavedIdentity(copy, uniqueId)
        && copy.getWindowId() == windowId
        && WebInterfaceUtils.supportsWebActions(copy)
        && !WebInterfaceUtils.isWebDocumentRoot(copy)) {
      return copy;
    }
    for (AccessibilityNodeInfoCompat ancestor : getReadyAncestorNodes()) {
      if (ancestor == null
          || ancestor.equals(focusedNode)
          || WebInterfaceUtils.isWebDocumentRoot(ancestor)
          || !WebInterfaceUtils.supportsWebActions(ancestor)) {
        continue;
      }
      AccessibilityNodeInfoCompat candidate = AccessibilityNodeInfoCompat.obtain(ancestor);
      if (candidate.refresh()
          && candidate.getWindowId() == windowId
          && WebInterfaceUtils.supportsWebActions(candidate)
          && !WebInterfaceUtils.isWebDocumentRoot(candidate)) {
        return candidate;
      }
    }
    return null;
  }

  private static boolean matchesSavedIdentity(
      @NonNull AccessibilityNodeInfoCompat refreshed, @Nullable String expectedUniqueId) {
    if (expectedUniqueId == null) {
      return true;
    }
    String currentId = compoundPackageNameAndUniqueId(refreshed);
    return currentId == null || expectedUniqueId.equals(currentId);
  }

  private static boolean belongsToWebDocument(
      @NonNull AccessibilityNodeInfoCompat node,
      @NonNull AccessibilityNodeInfoCompat documentRoot,
      @Nullable String documentId) {
    AccessibilityNodeInfoCompat cursor = node;
    for (int depth = 0; depth < 40; depth++) {
      AccessibilityNodeInfoCompat parent = cursor.getParent();
      if (parent == null) {
        return false;
      }
      if (parent.equals(documentRoot)) {
        return true;
      }
      if ("rootWebArea".contentEquals(
          String.valueOf(AccessibilityNodeInfoUtils.getChromeRole(parent)))) {
        if (documentId != null
            && documentId.equals(compoundPackageNameAndUniqueId(parent))) {
          return true;
        }
        // Nested document root: keep walking toward the enclosing input document.
      }
      cursor = parent;
    }
    return false;
  }

  /** Returns extra information of the focus action. */
  public @NonNull FocusActionInfo getExtraInfo() {
    return extraInfo;
  }

  /**
   * Returns the time when the accessibility focus action happens, which is initialized with {@link
   * SystemClock#uptimeMillis()}.
   */
  public long getActionTime() {
    return actionTime;
  }

  /** Returns the stored unique id which is created in the FocusActionRecord constructor. */
  public @Nullable String getUniqueId() {
    return uniqueId;
  }

  boolean sharesPathCapture(@Nullable FocusActionRecord other) {
    return deferredPath != null && other != null && other.deferredPath == deferredPath;
  }

  boolean isPathCapturePending() {
    return deferredPath != null && !deferredPath.task.isDone();
  }

  /**
   * Stops the path capture that no record in the history uses any more. A later read of the path
   * gets an empty path.
   */
  void cancelPathCapture() {
    if (deferredPath != null) deferredPath.cancel();
  }

  /** Returns a copied instance of another FocusActionRecord. */
  public static @Nullable FocusActionRecord copy(FocusActionRecord record) {
    if (record == null) {
      return null;
    }
    return new FocusActionRecord(
        record.focusedNode,
        record.nodePathDescription,
        record.siblingContext,
        record.deferredPath,
        record.extraInfo,
        record.actionTime,
        record.uniqueId,
        record.originEventId,
        record.collectionItem);
  }

  /**
   * Creates a lightweight record without walking ancestor nodes over IPC, used for synchronous
   * event-to-action matching before the full posted history record completes.
   */
  public static FocusActionRecord createWithoutPath(
      @NonNull AccessibilityNodeInfoCompat focusedNode,
      @NonNull FocusActionInfo extraInfo,
      long actionTime,
      @Nullable EventId originEventId) {
    return new FocusActionRecord(
        focusedNode,
        /* nodePathDescription= */ null,
        /* siblingContext= */ null,
        /* deferredWebPath= */ null,
        extraInfo,
        actionTime,
        compoundPackageNameAndUniqueId(focusedNode),
        originEventId,
        /* collectionItem= */ false);
  }

  public @Nullable AccessibilityNodeInfoCompat findMatchingCollectionItem(
      AccessibilityNodeInfoCompat root) {
    if (!collectionItem && (deferredPath == null || deferredPath.addSiblingContext)) {
      return null;
    }
    Deadline deadline = Deadline.afterSearchTimeLimit();
    NodePathDescription path = getNodePathDescription(deadline);
    if (!isCollectionPath(path)) return null;
    AccessibilityNodeInfoCompat item =
        path.findUniqueCollectionItem(root, focusedNode.getPackageName(), deadline);
    return item != null && !conflictsWithRecordedIdentity(item) ? item : null;
  }

  private boolean isCollectionPath(NodePathDescription path) {
    return collectionItem || (deferredPath != null && !deferredPath.addSiblingContext
        && path.hasCollectionItemAncestor());
  }

  boolean conflictsWithRecordedIdentity(AccessibilityNodeInfoCompat node) {
    if (uniqueId == null) return false;
    String currentId = compoundPackageNameAndUniqueId(node);
    return currentId != null && !uniqueId.equals(currentId);
  }

  private static boolean isCachedNodeReusable(
      FocusActionRecord record, AccessibilityNodeInfoCompat node, Deadline deadline) {
    boolean currentlyInCollection = AccessibilityNodeInfoUtils.isInCollection(node);
    if (!currentlyInCollection && !record.collectionItem
        && (record.deferredPath == null || record.deferredPath.addSiblingContext)) {
      return true;
    }
    AccessibilityNodeInfoCompat recorded = record.focusedNode;
    if (record.deferredPath != null && !record.deferredPath.addSiblingContext
        && recorded.equals(node) && recorded.getChildCount() == 0 && node.getChildCount() == 0) {
      CharSequence recordedText = AccessibilityNodeInfoUtils.getNodeText(recorded);
      if (!TextUtils.isEmpty(recordedText)) {
        return TextUtils.equals(recordedText, AccessibilityNodeInfoUtils.getNodeText(node));
      }
    }
    NodePathDescription path = record.getNodePathDescription(deadline);
    return !deadline.shouldStop()
        && ((!currentlyInCollection && !record.isCollectionPath(path))
            || path.matchesLeafText(node));
  }

  /**
   * Returns the focusable node from the focus record with the following priority:
   *
   * <ol>
   *   <li>Unique id match
   *   <li>Focused node match
   *   <li>Node path score match
   * </ol>
   *
   * <p>With {@code timeLimited}, reading the positions of the path's ancestors among their siblings
   * and the node path search together stop after {@link NodePathDescription#SEARCH_TIME_LIMIT_MS}.
   *
   * @param root The root node of the current tree.
   * @param focusFinder The focus finder to find the focusable node.
   * @param focusActionRecord The focus action record to get the focusable node from.
   * @param timeLimited Whether reading the siblings and the node path search have a time limit.
   * @param stopped Set to whether the node path search, or the reading of the siblings for it,
   *     stopped at its time limit.
   * @return The focusable node from the focus record.
   */
  static @Nullable AccessibilityNodeInfoCompat getFocusableNodeFromFocusRecord(
      @Nullable AccessibilityNodeInfoCompat root,
      @NonNull FocusFinder focusFinder,
      @NonNull FocusActionRecord focusActionRecord,
      boolean timeLimited,
      @NonNull AtomicBoolean stopped) {
    stopped.set(false);
    Deadline deadline = timeLimited ? Deadline.afterSearchTimeLimit() : Deadline.none();
    boolean partialIdentitySearch = false;
    NodePathDescription.Recovery recovery = new NodePathDescription.Recovery();
    try {
      AccessibilityNodeInfoCompat recorded = focusActionRecord.getFocusedNode();
      AccessibilityNodeInfoCompat lastFocusedNode = ConcurrentNodeQueries.canRead(recorded)
          ? AccessibilityNodeInfoCompat.obtain(recorded) : recorded;
      boolean refreshed = false;
      boolean refreshAttempted = false;

      // 1. Unique id match. A collection row is only reused when it still shows the
      // recorded text, so a view recycled to different content is never mistaken for
      // the row the user left; step 2 already requires this, the unique-id lookup
      // skipped it.
      @Nullable String uniqueId = focusActionRecord.getUniqueId();
      if (uniqueId != null) {
        AccessibilityNodeInfoCompat uniqueIdNode = null;
        if (deadline.shouldStop()) return null;
        refreshed = lastFocusedNode.refresh();
        refreshAttempted = true;
        recovery.refreshed.put(recorded, refreshed ? AccessibilityNode.takeOwnership(lastFocusedNode) : null);
        recovery.confirmed.put(recorded, refreshed ? lastFocusedNode : null);
        if (refreshed && uniqueId.equals(compoundPackageNameAndUniqueId(lastFocusedNode))) {
          uniqueIdNode = lastFocusedNode;
        } else {
          AccessibilityNodeInfoCompat searchRoot = root;
          AccessibilityNodeInfoCompat document =
              focusActionRecord.getAncestorIdentityPath(deadline).getSavedChromiumDocument();
          if (document != null) {
            String documentId = compoundPackageNameAndUniqueId(document);
            searchRoot = findRecordedDocument(root, document, deadline, recovery);
            LogUtils.d(TAG, "Historical web document %s found=%s", documentId, searchRoot != null);
          }
          long reserve = timeLimited && document != null ? deadline.remainingMs() / 2 : 0;
          uniqueIdNode = searchWithinDeadline(searchRoot, new Filter<>() {
            @Override public boolean accept(AccessibilityNodeInfoCompat node) {
              return uniqueId.equals(compoundPackageNameAndUniqueId(node));
            }
          }, null, deadline, reserve);
          partialIdentitySearch =
              reserve > 0 && uniqueIdNode == null && deadline.remainingMs() <= reserve;
        }
        if (uniqueIdNode != null
            && AccessibilityNodeInfoUtils.shouldFocusNode(uniqueIdNode)
            && isCachedNodeReusable(focusActionRecord, uniqueIdNode, deadline)) {
          LogUtils.d(TAG, "getFocusableNodeFromFocusRecord from uniqueId=%s", uniqueId);
          return uniqueIdNode;
        }
      }
      // 2. Focused node match. A collection node is reused only when it still shows the recorded
      // text, so a view recycled to different content is never mistaken for the row the user left.
      if (deadline.shouldStop()) return null;
      if (!refreshAttempted) {
        refreshed = lastFocusedNode.refresh();
        recovery.refreshed.put(recorded, refreshed ? AccessibilityNode.takeOwnership(lastFocusedNode) : null);
        recovery.confirmed.put(recorded, refreshed ? lastFocusedNode : null);
      }
      if (refreshed && !focusActionRecord.conflictsWithRecordedIdentity(lastFocusedNode)
          && AccessibilityNodeInfoUtils.shouldFocusNode(lastFocusedNode)
          && isCachedNodeReusable(focusActionRecord, lastFocusedNode, deadline)) {
        LogUtils.d(
            TAG,
            "getFocusableNodeFromFocusRecord from focused node in focusActionRecord=%s",
            focusActionRecord);
        return lastFocusedNode;
      }
      // 3. Node path score match
      if (root == null) {
        return null;
      }
      // Identity lookup, sibling reads, and path search share this restoration's time limit.
      Deadline siblingDeadline = deadline;
      @Nullable NodePathDescription nodePath =
          focusActionRecord.getNodePathDescription(siblingDeadline, recovery); // Not owner
      if (nodePath == null) {
        return null;
      }
      Deadline searchDeadline = deadline;
      @Nullable AccessibilityNodeInfoCompat nodeAtSamePosition =
          nodePath.findNodeToRefocus(root, focusFinder, searchDeadline, recovery);
      stopped.set(siblingDeadline.stopped() || searchDeadline.stopped());
      if (nodeAtSamePosition != null
          && focusActionRecord.conflictsWithRecordedIdentity(nodeAtSamePosition)) {
        nodeAtSamePosition = null;
      }
      boolean collection = focusActionRecord.isCollectionPath(nodePath);
      if (collection && (nodeAtSamePosition == null || !nodePath.matchesLeafText(nodeAtSamePosition))) {
        AccessibilityNodeInfoCompat matchingItem =
            nodePath.findUniqueCollectionItem(
                root, lastFocusedNode.getPackageName(), searchDeadline);
        if (matchingItem != null && !focusActionRecord.conflictsWithRecordedIdentity(matchingItem)) {
          return matchingItem;
        }
      }
      if (nodeAtSamePosition != null
          && ((collection && !nodePath.matchesLeafText(nodeAtSamePosition))
              || nodePath.hasDifferentNonEmptyLeafText(nodeAtSamePosition))) {
        // The node at the recorded position shows different content — the list re-sorted
        // while the user was away, or the recorded row scrolled off-screen and is unbound
        // so no unique text match exists. Returning it would land focus on the wrong
        // item; return null so the failovers run instead.
        LogUtils.d(
            TAG,
            "getFocusableNodeFromFocusRecord: node at recorded position has different text, not returning it");
        return null;
      }
      if ((nodeAtSamePosition != null)
          && AccessibilityNodeInfoUtils.shouldFocusNode(nodeAtSamePosition)) {
        LogUtils.d(
            TAG, "getFocusableNodeFromFocusRecord from nodeAtSamePosition in nodePath=%s", nodePath);
        return nodeAtSamePosition;
      }
      return null;
    } finally {
      stopped.set(deadline.shouldStop() || partialIdentitySearch);
    }
  }

  /** Finds the same document after a host move, without entering unrelated WebViews. */
  static @Nullable AccessibilityNodeInfoCompat findRecordedDocument(
      @Nullable AccessibilityNodeInfoCompat root, @NonNull AccessibilityNodeInfoCompat document) {
    return findRecordedDocument(root, document, Deadline.afterSearchTimeLimit(),
        new NodePathDescription.Recovery());
  }

  private static @Nullable AccessibilityNodeInfoCompat findRecordedDocument(
      @Nullable AccessibilityNodeInfoCompat root, @NonNull AccessibilityNodeInfoCompat document,
      Deadline deadline, NodePathDescription.Recovery recovery) {
    if (deadline.shouldStop()) return null;
    String documentId = compoundPackageNameAndUniqueId(document);
    if (documentId == null || root == null) {
      return null;
    }
    if (document.getWindowId() == root.getWindowId()) {
      if (!recovery.refreshed.containsKey(document)) {
        AccessibilityNodeInfoCompat copy = ConcurrentNodeQueries.canRead(document)
            ? AccessibilityNodeInfoCompat.obtain(document) : document;
        AccessibilityNodeInfoCompat current = copy.refresh() ? copy : null;
        recovery.confirmed.put(document, current);
        recovery.refreshed.put(document, AccessibilityNode.takeOwnership(current));
      }
      AccessibilityNode current = recovery.refreshed.get(document);
      if (current != null && documentId.equals(compoundPackageNameAndUniqueId(current.getCompat()))) {
        return current.getCompat();
      }
    }
    Filter<AccessibilityNodeInfoCompat> matchesDocument = new Filter<>() {
      @Override
      public boolean accept(AccessibilityNodeInfoCompat node) {
        return documentId.equals(compoundPackageNameAndUniqueId(node))
            && "rootWebArea".contentEquals(String.valueOf(AccessibilityNodeInfoUtils.getChromeRole(node)));
      }
    };
    ConcurrentNodeQueries.DocumentSearch search =
        ConcurrentNodeQueries.findDocument(root, matchesDocument, deadline.remainingMs());
    if (search != null) return search.getNode();
    return searchWithinDeadline(root, matchesDocument,
        new Filter<>() {
          @Override
          public boolean accept(AccessibilityNodeInfoCompat node) {
            return WebInterfaceUtils.supportsWebActions(node) && !matchesDocument.accept(node);
          }
        }, deadline, 0);
  }

  /** Checks the budget before every child IPC, including a wide node's children. */
  static @Nullable AccessibilityNodeInfoCompat searchWithinDeadline(
      @Nullable AccessibilityNodeInfoCompat root, Filter<AccessibilityNodeInfoCompat> matches,
      @Nullable Filter<AccessibilityNodeInfoCompat> prune, Deadline deadline, long reserveMs) {
    if (root == null || deadline.shouldStop()) return null;
    if (matches.accept(root)) return root;
    ArrayDeque<AccessibilityNodeInfoCompat> pending = new ArrayDeque<>();
    HashSet<AccessibilityNodeInfoCompat> seen = new HashSet<>();
    pending.add(root);
    seen.add(root);
    while (!pending.isEmpty() && deadline.remainingMs() > reserveMs) {
      AccessibilityNodeInfoCompat node = pending.removeFirst();
      if (prune != null && prune.accept(node)) continue;
      for (int i = 0; i < node.getChildCount() && deadline.remainingMs() > reserveMs; i++) {
        // A scoped document lookup must not implicitly prefetch the unrelated web page
        // that its prune filter deliberately refuses to enter.
        AccessibilityNodeInfoCompat child = prune == null ? node.getChild(i) : node.getChild(i, 0);
        if (child == null || !seen.add(child)) continue;
        if (deadline.shouldStop()) return null;
        if (matches.accept(child)) return child;
        pending.addLast(child);
      }
    }
    return null;
  }

  /**
   * A node path completed with positions among siblings the first time it is needed. If reading
   * them fails, the path as read so far is kept, and is not read again. If reading them reaches the
   * deadline, the next call reads the ancestors not yet read.
   */
  private static final class PathWithSiblingContext {
    /** The path, with the positions read so far. Copied for callers until all are read. */
    private final @NonNull NodePathDescription path;

    /** The index in {@link #path} of the first ancestor whose position is not read yet. */
    private int nextToRead = 1;

    private boolean completed = false;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile NodePathDescription published;

    PathWithSiblingContext(@NonNull NodePathDescription withoutSiblingContext) {
      this.path = new NodePathDescription(withoutSiblingContext);
      published = new NodePathDescription(path);
    }

    @NonNull NodePathDescription get(
        @NonNull Deadline deadline, NodePathDescription.Recovery recovery) {
      boolean acquired = false;
      try {
        acquired = lock.tryLock(Math.min(NodePathDescription.SEARCH_TIME_LIMIT_MS,
            deadline.remainingMs()), TimeUnit.MILLISECONDS);
        if (!acquired) return published;
        if (!completed) {
          try {
            nextToRead = path.addSiblingContext(nextToRead, deadline, recovery);
            completed = (nextToRead >= path.size());
          } catch (RuntimeException e) {
            LogUtils.w(TAG, "Cannot read the siblings of the focus path: %s", e);
            completed = true;
          }
          // Readers never see the mutable path while another reader adds sibling context.
          published = new NodePathDescription(path);
        }
        return published;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return published;
      } finally {
        if (acquired) lock.unlock();
      }
    }
  }

  private static boolean canReadPathInBackground(AccessibilityNodeInfoCompat node) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        && node.getWindowId() >= 0
        && !PackageManagerUtils.isTalkBackPackage(node.getPackageName());
  }

  // Path reads may themselves use the independent query workers, so they have a separate pool.
  private static final NodeQueryExecutor PATH_EXECUTOR = new NodeQueryExecutor("FocusPath", 4, 16);

  public static void startNodeQueries() { PATH_EXECUTOR.start(); }

  public static void stopNodeQueries() {
    PATH_EXECUTOR.shutdown();
    NodeDescription.clearWebPositions();
  }

  private static final class RecordedPath {
    final NodePathDescription base;
    final @Nullable PathWithSiblingContext withSiblings;
    RecordedPath(NodePathDescription base, boolean addSiblingContext) {
      this.base = base;
      withSiblings = addSiblingContext ? new PathWithSiblingContext(base) : null;
    }
  }

  private static final class DeferredPath {
    final FutureTask<RecordedPath> task;
    final Executor executor;
    final boolean addSiblingContext;
    DeferredPath(Executor executor, Supplier<NodePathDescription> reader, boolean addSiblingContext) {
      this.executor = executor;
      this.addSiblingContext = addSiblingContext;
      task = new FutureTask<>(() -> {
        Trace.beginSection("FocusPath.capture");
        try { return new RecordedPath(reader.get(), addSiblingContext); }
        finally { Trace.endSection(); }
      });
      try { executor.execute(task); }
      catch (RejectedExecutionException e) {
        if (executor instanceof NodeQueryExecutor queries && !queries.isAccepting()) task.cancel(false);
        else task.run();
      }
    }
    private final AtomicReference<RecordedPath> resolved = new AtomicReference<>();

    void cancel() {
      if (executor instanceof NodeQueryExecutor queries) queries.cancel(task);
      else task.cancel(false);
    }

    RecordedPath get(Deadline deadline) {
      RecordedPath existing = resolved.get();
      if (existing != null) return existing;
      RecordedPath result;
      try {
        result = task.get(Math.min(NodePathDescription.SEARCH_TIME_LIMIT_MS,
            deadline.remainingMs()), TimeUnit.MILLISECONDS);
      } catch (InterruptedException | TimeoutException e) {
        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        // The capture keeps running for a later caller with a longer budget, such as a
        // restoration started right after a swipe. Only this caller goes without a path.
        LogUtils.w(TAG, "Focus path was not available within its budget: %s", e);
        return new RecordedPath(NodePathDescription.empty(), addSiblingContext);
      } catch (ExecutionException | CancellationException e) {
        LogUtils.w(TAG, "Focus path could not be captured: %s", e);
        // Pin the fallback for copies and future callers: the capture cannot complete.
        result = new RecordedPath(NodePathDescription.empty(), addSiblingContext);
      }
      resolved.compareAndSet(null, result);
      return resolved.get();
    }
  }

  // Hash only immediate immutable metadata; equality also checks the captured identity path.
  @Override
  public int hashCode() {
    // Metadata hashing must never join a worker, and remains stable if capture times out.
    return Objects.hash(actionTime, focusedNode, extraInfo, uniqueId);
  }

  @Override
  public boolean equals(Object other) {
    if (other == this) {
      return true;
    }
    if (!(other instanceof FocusActionRecord)) {
      return false;
    }
    FocusActionRecord otherRecord = (FocusActionRecord) other;
    if (!focusedNode.equals(otherRecord.focusedNode) || !extraInfo.equals(otherRecord.extraInfo)
        || actionTime != otherRecord.actionTime || !Objects.equals(uniqueId, otherRecord.uniqueId)) {
      return false;
    }
    boolean pending = deferredPath == null && nodePathDescription == null;
    boolean otherPending = otherRecord.deferredPath == null && otherRecord.nodePathDescription == null;
    if (pending || otherPending) return pending && otherPending;
    if (deferredPath != null && deferredPath == otherRecord.deferredPath) return true;
    Deadline deadline = Deadline.afterSearchTimeLimit();
    return getAncestorIdentityPath(deadline).equals(otherRecord.getAncestorIdentityPath(deadline));
  }

  public boolean focusedNodeEquals(AccessibilityNodeInfoCompat targetNode) {
    if (focusedNode == null || targetNode == null) {
      return false;
    }

    // Unique id (if it exists) dominates the focus record comparison.
    String targetUniqueId = compoundPackageNameAndUniqueId(targetNode);
    if (!Objects.equals(uniqueId, targetUniqueId)) {
      return false;
    } else if (uniqueId != null) {
      return true;
    }

    return (focusedNode == targetNode) || focusedNode.equals(targetNode);
  }

  /**
   * Returns whether {@code node} is the node this record describes: the same view, and for
   * collection rows the same text. A view recycled to different content is not the recorded
   * node even though its unique id still matches.
   */
  public boolean describesNode(@NonNull AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat recorded = getFocusedNode();
    if (!recorded.refresh()) {
      return false;
    }
    if (!recorded.equals(node) || conflictsWithRecordedIdentity(node)
        || conflictsWithRecordedIdentity(recorded)) {
      return false;
    }
    return isCachedNodeReusable(this, recorded, Deadline.afterSearchTimeLimit());
  }

  @Override
  public String toString() {
    return "FocusActionRecord: \n    "
        + "node="
        + toStringShort(focusedNode)
        + "\n    "
        + "time="
        + actionTime
        + "\n    "
        + "extraInfo="
        + extraInfo.toString()
        + "\n    "
        + "uniqueId="
        + uniqueId;
  }
}
