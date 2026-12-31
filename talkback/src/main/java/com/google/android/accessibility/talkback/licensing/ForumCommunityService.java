package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import io.meridian.licensing.VpsStore;
import io.meridian.licensing.ForumProtocol;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class ForumCommunityService {
  private final Context context;
  private final VpsStore storeApi;
  private final String uid;

  ForumCommunityService(Context context) throws Exception {
    this.context = context.getApplicationContext();
    storeApi = Enrollment.service(this.context);
    uid = storeApi.uid();
  }

  String uid() { return uid; }

  boolean isOwner() throws Exception {
    boolean owner = false;
    if (storeApi.flag("admins/" + uid)) {
      owner = true;
    } else {
      try {
        if (uid.equals(storeApi.string("forumDeveloperUid"))) owner = true;
      } catch (VpsStore.PermissionDenied ignored) {
      }
      if (!owner) {
        try {
          if ("developer".equals(storeApi.get("forumPublicRoles/" + uid).optString("badge"))) {
            owner = true;
          }
        } catch (Exception ignored) {
        }
      }
    }
    AccountSession.setCachedDeveloper(context, owner);
    return owner;
  }

  String authorLabel(String author) throws Exception {
    String name = storeApi.get("forumProfiles/" + author).optString("name", "Thành viên");
    return name + publicBadge(storeApi, author);
  }

  static int roleLevel(VpsStore service, String author) {
    if (!ForumProtocol.validUid(author)) return 0;
    try {
      String badge = service.get("forumPublicRoles/" + author).optString("badge");
      if ("developer".equals(badge)) return 2;
      if ("moderator".equals(badge)) return 1;
    } catch (Exception ignored) {}
    return 0;
  }

  static String badgeForLevel(int level) {
    if (level >= 2) return " · Thẻ Nhà phát triển";
    if (level == 1) return " · Thẻ Quản trị viên";
    return "";
  }

  static String publicBadge(VpsStore service, String author) {
    return badgeForLevel(roleLevel(service, author));
  }

  static boolean canModerateTarget(boolean owner, boolean staff, int targetLevel, String selfUid, String targetUid) {
    if (!staff) return false;
    if (owner) return true;
    return selfUid.equals(targetUid) || targetLevel == 0;
  }

  static boolean canBlockTarget(boolean owner, boolean staff, int targetLevel, String selfUid, String targetUid) {
    if (!staff || selfUid.equals(targetUid) || !ForumProtocol.validUid(targetUid)) return false;
    return owner || targetLevel == 0;
  }

  int topicRating(String topic) throws Exception {
    if (!ForumProtocol.validId(topic) || (!isModerator() && !isOwner())) {
      throw new SecurityException("Không thực hiện được.");
    }
    return storeApi.get("forumAdminRatings/" + topic).optInt("stars", 0);
  }

  void rateTopic(String topic, int stars) throws Exception {
    if (!ForumProtocol.validId(topic)) throw new IllegalArgumentException("Chủ đề không hợp lệ.");
    long boost = ForumProtocol.ratingOffset(stars);
    if (!isModerator() && !isOwner()) throw new SecurityException("Không thực hiện được.");
    JSONObject entry = storeApi.get("forumTopics/" + topic);
    if (entry.length() == 0) throw new IllegalStateException("Không tìm thấy chủ đề.");
    storeApi.put("forumAdminRatings/" + topic,
        new JSONObject().put("stars", stars).put("by", uid)
            .put("updatedAt", VpsStore.timestamp()));
    storeApi.patch("forumTopics/" + topic,
        new JSONObject().put("rankAt", entry.getLong("lastAt") + boost));
  }

  void bindInstallation() throws Exception {
    if (storeApi.get("forumIdentity/" + uid).optString("fingerprint").isEmpty()) {
      throw new SecurityException("Hãy đăng nhập để dùng diễn đàn.");
    }
  }

  String currentName() throws Exception {
    bindInstallation();
    JSONObject profile = storeApi.get("forumProfiles/" + uid);
    String accUser = AccountSession.username(context);
    String name = profile.optString("name");
    if (!accUser.isEmpty()) {
      if (!accUser.equals(name)) {
        try {
          storeApi.put("forumProfiles/" + uid, new JSONObject().put("name", accUser));
        } catch (Exception ignored) {}
      }
      return accUser;
    }
    if (!name.isEmpty()) return name;
    JSONObject enrollment = storeApi.get("requests/" + uid);
    String registered = enrollment.optString("name");
    if (!registered.isEmpty()) {
      String initial;
      try { initial = ForumProtocol.validDisplayName(registered); }
      catch (IllegalArgumentException invalid) { return ""; }
      storeApi.put("forumProfiles/" + uid, new JSONObject().put("name", initial));
      return initial;
    }
    return "";
  }

  void changeName(String requestedName) throws Exception {
    boolean developer = isOwner();
    if (!developer) {
      try { developer = "developer".equals(
          storeApi.get("forumPublicRoles/" + uid).optString("badge")); }
      catch (VpsStore.PermissionDenied ignored) {}
    }
    String name = developer ? ForumProtocol.text(requestedName, 2, 60, "Tên hiển thị")
        : ForumProtocol.validDisplayName(requestedName);
    bindInstallation();
    JSONObject existing = storeApi.get("forumProfiles/" + uid);
    String old = existing.optString("name");
    if (name.equals(old)) return;
    JSONObject revised = new JSONObject().put("name", name);
    if (!old.isEmpty()) {
      String event = ForumProtocol.id();
      storeApi.put("forumNameHistory/" + uid + "/" + event,
          new JSONObject().put("previous", old).put("changedAt", VpsStore.timestamp()));
      revised.put("changeEvent", event);
    }
    storeApi.put("forumProfiles/" + uid, revised);
  }

  boolean hasRegistration() throws Exception {
    return storeApi.get("requests/" + uid).length() > 0;
  }

  void ensureCanWrite() throws Exception {
    bindInstallation();
    if (storeApi.flag("forumBans/" + uid)) throw new SecurityException("Không thể thực hiện thao tác này.");
  }

  private JSONObject usage(String kind, String contentId) throws Exception {
    if (hasRegistration()) return new JSONObject();
    JSONObject installation = storeApi.get("forumIdentity/" + uid);
    String fingerprint = installation.optString("fingerprint");
    if (!fingerprint.matches("[0-9a-f]{64}")) throw new SecurityException("Không thực hiện được.");
    long server = storeApi.serverTimeMillis();
    long day = ForumProtocol.vietnamDay(server);
    String path = "forumDailySlots/" + fingerprint + "/" + day + "/" + kind;
    for (int slot = 0; slot < 3; slot++) {
      String slotPath = path + "/" + slot;
      if (storeApi.get(slotPath).length() != 0) continue;
      try {
        storeApi.put(slotPath, new JSONObject()
            .put("id", contentId).put("day", day).put("uid", uid)
            .put("reservedAt", VpsStore.timestamp()));
        return new JSONObject().put("quotaDay", day).put("quotaSlot", slot);
      } catch (VpsStore.PermissionDenied denied) {
        if (slot == 2) throw new IllegalStateException(
            "Không thể đăng thêm nội dung lúc này.");
      }
    }
    throw new IllegalStateException("Không thể đăng thêm nội dung lúc này.");
  }

  String createTopic(String category, String title, String body, List<String> poll) throws Exception {
    if (!ForumProtocol.validCategory(category)) throw new IllegalArgumentException("Chuyên mục không hợp lệ.");
    String heading = ForumProtocol.text(title, 4, 140, "Tiêu đề");
    String content = ForumProtocol.text(body, 5, 5000, "Nội dung");
    if (currentName().isEmpty()) throw new IllegalStateException("Hãy đặt tên hiển thị trước khi đăng bài.");
    ensureCanWrite();
    String id = ForumProtocol.id();
    JSONObject payload = new JSONObject().put("uid", uid).put("category", category)
        .put("title", heading).put("body", content).put("locked", false)
        .put("createdAt", VpsStore.timestamp())
        .put("lastAt", VpsStore.timestamp())
        .put("rankAt", VpsStore.timestamp());
    if (poll != null && !poll.isEmpty()) {
      JSONArray options = ForumProtocol.pollOptions(poll);
      payload.put("pollOptions", options).put("pollClosed", false);
    }
    JSONObject quota = usage("topics", id);
    for (java.util.Iterator<String> keys = quota.keys(); keys.hasNext();) {
      String key = keys.next(); payload.put(key, quota.get(key));
    }
    storeApi.put("forumTopics/" + id, payload);
    return id;
  }

  String reply(String topic, String parent, String mention, String content) throws Exception {
    if (!ForumProtocol.validId(topic)) throw new IllegalArgumentException("Chủ đề không hợp lệ.");
    if (!parent.isEmpty() && !ForumProtocol.validId(parent)) throw new IllegalArgumentException("Bình luận được trả lời không hợp lệ.");
    if (!mention.isEmpty() && !ForumProtocol.validUid(mention)) throw new IllegalArgumentException("Người được nhắc không hợp lệ.");
    String message = ForumProtocol.text(content, 1, 3000, "Bình luận");
    if (currentName().isEmpty()) throw new IllegalStateException("Hãy đặt tên hiển thị trước khi bình luận.");
    ensureCanWrite();
    String id = ForumProtocol.id();
    JSONObject entry = new JSONObject().put("uid", uid).put("text", message)
        .put("parent", parent).put("mention", mention).put("createdAt", VpsStore.timestamp());
    JSONObject quota = usage("posts", id);
    for (java.util.Iterator<String> keys = quota.keys(); keys.hasNext();) {
      String key = keys.next(); entry.put(key, quota.get(key));
    }
    storeApi.put("forumPosts/" + topic + "/" + id, entry);
    try {
      JSONObject saved = storeApi.get("forumPosts/" + topic + "/" + id);
      long postedAt = saved.optLong("createdAt");
      if (postedAt > 0) {
        JSONObject parentTopic = storeApi.get("forumTopics/" + topic);
        long offset = parentTopic.optLong("rankAt", parentTopic.optLong("lastAt"))
            - parentTopic.optLong("lastAt");
        storeApi.patch("forumTopics/" + topic,
            new JSONObject().put("lastAt", postedAt).put("lastPost", id)
                .put("rankAt", postedAt + offset));
      }
    } catch (Exception ignored) {}
    notifyReplies(topic, id, parent, mention);
    return id;
  }

  void setLiked(String topic, String post, boolean liked) throws Exception {
    if (!ForumProtocol.validId(topic) || (!post.isEmpty() && !ForumProtocol.validId(post))) {
      throw new IllegalArgumentException("Nội dung không hợp lệ.");
    }
    ensureCanWrite();
    String path = post.isEmpty() ? "forumTopicLikes/" + topic + "/" + uid
        : "forumPostLikes/" + topic + "/" + post + "/" + uid;
    if (liked) storeApi.put(path, new JSONObject().put("likedAt", VpsStore.timestamp()));
    else storeApi.deleteForumReaction(path);
  }

  boolean didLike(String topic, String post) throws Exception {
    String path = post.isEmpty() ? "forumTopicLikes/" + topic + "/" + uid
        : "forumPostLikes/" + topic + "/" + post + "/" + uid;
    return storeApi.get(path).length() > 0;
  }

  void castVote(String topic, int choice) throws Exception {
    if (!ForumProtocol.validId(topic) || choice < 0 || choice > 5) {
      throw new IllegalArgumentException("Bình chọn không hợp lệ.");
    }
    ensureCanWrite();
    String fingerprint = storeApi.get("forumIdentity/" + uid).optString("fingerprint");
    if (!fingerprint.matches("[0-9a-f]{64}")) throw new SecurityException("Không thực hiện được.");
    String guardPath = "forumPollGuards/" + topic + "/" + fingerprint;
    JSONObject guard = storeApi.get(guardPath);
    if (guard.length() == 0) {
      storeApi.put(guardPath, new JSONObject().put("uid", uid).put("choice", choice)
          .put("createdAt", VpsStore.timestamp()));
    } else if (!uid.equals(guard.optString("uid")) || choice != guard.optInt("choice", -1)) {
      throw new IllegalStateException("Đã bình chọn.");
    }
    storeApi.put("forumPollVotes/" + topic + "/" + uid,
        new JSONObject().put("choice", choice).put("createdAt", VpsStore.timestamp()));
  }

  void report(String topic, String post) throws Exception {
    if (!ForumProtocol.validId(topic) || (!post.isEmpty() && !ForumProtocol.validId(post))) {
      throw new IllegalArgumentException("Nội dung không hợp lệ.");
    }
    bindInstallation();
    String id = ForumProtocol.id();
    storeApi.put("forumReports/" + topic + "/" + id,
        new JSONObject().put("uid", uid).put("post", post)
            .put("createdAt", VpsStore.timestamp()));
  }

  void reportUser(String topic, String post, String target) throws Exception {
    if (!ForumProtocol.validId(topic) || (!post.isEmpty() && !ForumProtocol.validId(post))
        || !ForumProtocol.validUid(target) || uid.equals(target)) {
      throw new IllegalArgumentException("Tài khoản không hợp lệ.");
    }
    bindInstallation();
    JSONObject entry = storeApi.get(post.isEmpty() ? "forumTopics/" + topic
        : "forumPosts/" + topic + "/" + post);
    if (!target.equals(entry.optString("uid"))) {
      throw new IllegalArgumentException("Không tìm thấy tài khoản.");
    }
    storeApi.put("forumReports/" + topic + "/" + ForumProtocol.id(),
        new JSONObject().put("uid", uid).put("post", post)
            .put("targetUid", target).put("createdAt", VpsStore.timestamp()));
  }

  void blockUser(String target, boolean blocked) throws Exception {
    boolean owner = isOwner();
    boolean staff = owner || isModerator();
    if (!staff || !ForumProtocol.validUid(target) || uid.equals(target)) {
      throw new SecurityException("Không thực hiện được.");
    }
    if (!owner && roleLevel(storeApi, target) > 0) {
      throw new SecurityException("Không thể chặn quản trị viên hoặc nhà phát triển.");
    }
    String fingerprint = "";
    try {
      fingerprint = storeApi.get("forumIdentity/" + target).optString("fingerprint");
    } catch (Exception ignored) {}
    String own = storeApi.get("forumIdentity/" + uid).optString("fingerprint");
    JSONObject changes = new JSONObject()
        .put("forumBans/" + target, blocked ? true : JSONObject.NULL);
    if (fingerprint.matches("[0-9a-f]{64}") && !fingerprint.equals(own)) {
      changes.put("forumDeviceBans/" + fingerprint, blocked ? true : JSONObject.NULL);
    } else if (blocked) {
      throw new IllegalStateException("Không tìm thấy thiết bị người dùng.");
    }
    storeApi.update(changes);
    moderationLog(target, blocked ? "ban_user" : "unban_user");
  }

  void dismissReport(String topic, String reportId) throws Exception {
    if (!ForumProtocol.validId(topic) || !ForumProtocol.validId(reportId)) {
      throw new IllegalArgumentException("Báo cáo không hợp lệ.");
    }
    if (!isModerator() && !isOwner()) {
      throw new SecurityException("Không thực hiện được.");
    }
    storeApi.deleteForumContent("forumReports/" + topic + "/" + reportId);
  }

  void setAnnouncement(String topic, boolean announced) throws Exception {
    if (!ForumProtocol.validId(topic)) {
      throw new IllegalArgumentException("Chủ đề không hợp lệ.");
    }
    if (!isOwner()) {
      throw new SecurityException("Chỉ nhà phát triển mới được đặt thông báo quan trọng.");
    }
    if (announced) {
      storeApi.put("forumAnnouncements/" + topic,
          new JSONObject().put("by", uid).put("createdAt", VpsStore.timestamp()));
    } else {
      storeApi.deleteForumContent("forumAnnouncements/" + topic);
    }
    moderationLog(topic, announced ? "announce" : "unannounce");
  }

  void updateOwnTopic(String topic, String newTitle, String newBody) throws Exception {
    if (!ForumProtocol.validId(topic)) throw new IllegalArgumentException("Chủ đề không hợp lệ.");
    ensureCanWrite();
    JSONObject previous = storeApi.get("forumTopics/" + topic);
    if (!uid.equals(previous.optString("uid"))) throw new SecurityException("Không thực hiện được.");
    String event = archiveEdit(topic, "topic", previous);
    storeApi.patch("forumTopics/" + topic,
        new JSONObject().put("title", ForumProtocol.text(newTitle, 4, 140, "Tiêu đề"))
            .put("body", ForumProtocol.text(newBody, 5, 5000, "Nội dung"))
            .put("editedAt", VpsStore.timestamp()).put("editEvent", event));
  }

  void updateOwnComment(String topic, String post, String newText) throws Exception {
    if (!ForumProtocol.validId(topic) || !ForumProtocol.validId(post)) {
      throw new IllegalArgumentException("Bình luận không hợp lệ.");
    }
    ensureCanWrite();
    JSONObject previous = storeApi.get("forumPosts/" + topic + "/" + post);
    if (!uid.equals(previous.optString("uid"))) throw new SecurityException("Không thực hiện được.");
    String event = archiveEdit(topic, post, previous);
    storeApi.patch("forumPosts/" + topic + "/" + post,
        new JSONObject().put("text", ForumProtocol.text(newText, 1, 3000, "Bình luận"))
            .put("editedAt", VpsStore.timestamp()).put("editEvent", event));
  }

  void softDelete(String topic, String post) throws Exception {
    if (!ForumProtocol.validId(topic) || (!post.isEmpty() && !ForumProtocol.validId(post))) {
      throw new IllegalArgumentException("Nội dung không hợp lệ.");
    }
    ensureCanWrite();
    String path = post.isEmpty() ? "forumTopics/" + topic : "forumPosts/" + topic + "/" + post;
    JSONObject record = storeApi.get(path);
    if (!uid.equals(record.optString("uid"))) throw new SecurityException("Bạn chỉ được xóa bài của mình.");
    String recordId = post.isEmpty() ? topic : post;
    storeApi.put("forumDeleteAudit/" + uid + "/" + recordId,
        new JSONObject().put("topic", topic).put("post", post)
            .put("content", record).put("deletedAt", VpsStore.timestamp()));
    storeApi.deleteForumContent(path);
  }
  boolean isModerator() throws Exception {
    JSONObject permissions;
    try {
      permissions = storeApi.get("forumModerators/" + uid);
    } catch (VpsStore.PermissionDenied denied) {
      return false;
    }
    return permissions.optBoolean("enabled");
  }

  private String archiveEdit(String topic, String post, JSONObject previous) throws Exception {
    String event = ForumProtocol.id();
    storeApi.put("forumEditAudit/" + topic + "/" + post + "/" + event,
        new JSONObject().put("content", previous).put("editedAt", VpsStore.timestamp()));
    return event;
  }

  private void notifyReplies(String topic, String post, String parent, String mention) {
    try {
      JSONObject entry = storeApi.get("forumTopics/" + topic);
      String parentAuthor = "";
      if (!parent.isEmpty()) {
        parentAuthor = storeApi.get("forumPosts/" + topic + "/" + parent).optString("uid");
        if (!parentAuthor.isEmpty() && !parentAuthor.equals(uid)) {
          deliverNotice(parentAuthor, topic, post,
              parentAuthor.equals(mention) ? "mention" : "reply");
        }
      }
      String origin = entry.optString("uid");
      if (!origin.isEmpty() && !origin.equals(uid) && parent.isEmpty()) {
        deliverNotice(origin, topic, post, "reply");
      }
      if (!mention.isEmpty() && !mention.equals(uid) && !mention.equals(parentAuthor)) {
        deliverNotice(mention, topic, post, "mention");
      }
    } catch (Exception ignored) {}
  }

  private void deliverNotice(String recipient, String topic, String post, String kind) throws Exception {
    if (!ForumProtocol.validUid(recipient)) return;
    storeApi.put("forumNotices/" + recipient + "/" + post + "_" + kind,
        new JSONObject().put("topic", topic).put("post", post).put("by", uid)
            .put("kind", kind).put("createdAt", VpsStore.timestamp()));
  }

  void closePoll(String topic) throws Exception {
    if (!ForumProtocol.validId(topic)) throw new IllegalArgumentException("Chủ đề không hợp lệ.");
    storeApi.putBoolean("forumTopics/" + topic + "/pollClosed", true);
  }

  void changeLock(String topic, boolean locked) throws Exception {
    if (!ForumProtocol.validId(topic)) throw new IllegalArgumentException("Chủ đề không hợp lệ.");
    ensureCanWrite();
    boolean staff = isModerator() || isOwner();
    if (staff) {
      storeApi.patch("forumTopics/" + topic,
          new JSONObject().put("locked", locked).put("moderationLocked", locked));
      moderationLog(topic, locked ? "lock" : "unlock");
    } else {
      storeApi.putBoolean("forumTopics/" + topic + "/locked", locked);
    }
  }

  void setPinned(String topic, String post, boolean pinned) throws Exception {
    if (!ForumProtocol.validId(topic) || (!post.isEmpty() && !ForumProtocol.validId(post))) {
      throw new IllegalArgumentException("Nội dung không hợp lệ.");
    }
    String path = post.isEmpty() ? "forumPinnedTopics/" + topic : "forumPinnedPosts/" + topic + "/" + post;
    if (pinned) storeApi.putBoolean(path, true);
    else storeApi.deleteForumReaction(path);
    moderationLog(topic, pinned ? "pin" : "unpin");
  }

  void hide(String topic, String post) throws Exception {
    if (!ForumProtocol.validId(topic) || (!post.isEmpty() && !ForumProtocol.validId(post))) {
      throw new IllegalArgumentException("Nội dung không hợp lệ.");
    }
    String path = post.isEmpty() ? "forumTopics/" + topic : "forumPosts/" + topic + "/" + post;
    JSONObject record = storeApi.get(path);
    if (record.length() == 0) return;
    record.remove("name");
    record.remove("authorName");
    String archive = "forumModerationArchive/" + topic + "/" + (post.isEmpty() ? "topic" : post);
    storeApi.put(archive, new JSONObject().put("content", record)
        .put("by", uid).put("hiddenAt", VpsStore.timestamp()));
    storeApi.deleteForumContent(path);
    moderationLog(topic, post.isEmpty() ? "hide_topic" : "hide_post");
  }

  private void moderationLog(String topic, String action) {
    try {
      storeApi.put("forumModerationLog/" + topic + "/" + ForumProtocol.id(),
          new JSONObject().put("by", uid).put("action", action)
              .put("createdAt", VpsStore.timestamp()));
    } catch (Exception ignored) {}
  }

}
