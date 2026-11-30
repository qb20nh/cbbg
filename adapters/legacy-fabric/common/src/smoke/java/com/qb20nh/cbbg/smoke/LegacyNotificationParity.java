package com.qb20nh.cbbg.smoke;

import com.qb20nh.cbbg.LegacyNotifications;
import com.qb20nh.cbbg.LegacyToasts;
import com.qb20nh.cbbg.config.CbbgConfig;

/** Counts the actual notification dispatches observed by the installed smoke fixture. */
public final class LegacyNotificationParity {
  private static int started = 0;
  private static int completed = 0;
  private static int toasts = 0;

  /** Records a generation event at the same point as normal client notification routing. */
  public static void observeGeneration(boolean complete) {
    if (complete) completed++;
    else started++;
  }

  /** Records a dispatch to the legacy toast renderer. */
  public static void observeToast() {
    toasts++;
  }

  static int started() {
    return started;
  }

  static int completed() {
    return completed;
  }

  static int run() throws Exception {
    boolean supported = LegacyToasts.supported();
    if (supported) ToastParity.prepare();
    boolean chat = CbbgConfig.get().notifyChat();
    boolean toast = CbbgConfig.get().notifyToast();
    try {
      CbbgConfig.setNotifyChat(false);
      CbbgConfig.setNotifyToast(false);
      LegacyNotifications.generation(false);
      LegacyNotifications.generation(true);
      if (toasts != 0) throw new AssertionError("Disabled toast notification was dispatched");
      CbbgConfig.setNotifyToast(true);
      LegacyNotifications.generation(false);
      if (toasts != (supported ? 1 : 0))
        throw new AssertionError("Wrong toast dispatch for this client");
      return supported ? 2 + ToastParity.run() : 2;
    } finally {
      CbbgConfig.setNotifyChat(chat);
      CbbgConfig.setNotifyToast(toast);
      started = completed = toasts = 0;
    }
  }
}
