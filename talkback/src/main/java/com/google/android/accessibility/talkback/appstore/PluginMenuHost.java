package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import java.util.List;

/**
 * Implemented by plugins that contribute dynamic items to the Meridian TalkBack context menu.
 */
@Keep
public interface PluginMenuHost {
  @Keep
  final class MenuItemSpec {
    public final String commandId;
    public final String title;
    public final int order;

    public MenuItemSpec(@NonNull String commandId, @NonNull String title, int order) {
      this.commandId = commandId;
      this.title = title;
      this.order = order;
    }
  }

  @NonNull
  List<MenuItemSpec> getContextMenuItems(@NonNull Context context);
}
