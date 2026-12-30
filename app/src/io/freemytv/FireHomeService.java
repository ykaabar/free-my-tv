package io.freemytv;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityManager;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashSet;
import java.util.Set;

/**
 * Fire TV (Fire OS 8) won't let another app be the home screen: Amazon's launcher stays the system's home. So, in Free
 * My TV mode, this service sees Amazon's launcher come to the front (the Home button, or Back out of an app) and opens
 * ours on top of it, a quarter of a second later. It reads only which of the launcher's screens opened: no content.
 * On after the switch to Free My TV; Original takes it out. Not used on any other TV.
 */
public class FireHomeService extends AccessibilityService {
    static final String LAUNCHER = "com.amazon.tv.launcher";
    private long launchedAt;
    private final Set<String> seen = new HashSet<>();

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = e.getPackageName(), cls = e.getClassName();
        if (pkg == null || cls == null || !LAUNCHER.contentEquals(pkg)) return;
        String name = cls.toString();
        // Each of the launcher's screens once in the log, to see which ones show up on this Fire OS version.
        if (seen.add(name)) AppLog.w("fire launcher: " + name);
        // Its screens (activities), not its menus and dialogs.
        if (!name.contains("Activity")) return;
        long now = SystemClock.uptimeMillis();
        if (now - launchedAt < 800 || Watchdog.crashedTooOften(this)) return;
        launchedAt = now;
        if (!bringBack()) open();
        else handler.postDelayed(() -> { if (!inFront()) open(); }, 700);
    }

    /** Tells the home screen (in :home) to go back to its entry state, as a Home press does. */
    static final String RESET = HomeMode.PKG + ".HOME_RESET";
    private final Handler handler = new Handler(Looper.getMainLooper());

    /**
     * For 5 s after a Home press, Android holds back the screens other apps start (Amazon's menu stayed up all that
     * time), but not an app's own task coming back to the front. False when our home screen isn't open.
     */
    private boolean bringBack() {
        try {
            for (ActivityManager.AppTask t : getSystemService(ActivityManager.class).getAppTasks()) {
                Intent base = t.getTaskInfo().baseIntent;
                if (base == null || base.getComponent() == null
                        || !base.getComponent().getClassName().equals(HomeActivity.class.getName())) continue;
                t.moveToFront();
                sendBroadcast(new Intent(RESET).setPackage(HomeMode.PKG));
                return true;
            }
        } catch (RuntimeException ex) {
            AppLog.w("fire home, bring back: " + ex.getMessage());
        }
        return false;
    }

    /** Whether the home screen's process has the screen now. */
    private boolean inFront() {
        java.util.List<ActivityManager.RunningAppProcessInfo> all = getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (all != null) for (ActivityManager.RunningAppProcessInfo p : all) {
            if (p.processName.equals(HomeMode.PKG + ":home"))
                return p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        }
        return false;
    }

    private void open() {
        try {
            startActivity(new Intent(Intent.ACTION_MAIN)
                    .setClassName(HomeMode.PKG, HomeMode.PKG + ".HomeActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ex) {
            AppLog.w("fire home: " + ex.getMessage());
        }
    }

    /**
     * Bound in the first minutes after the stick starts: Amazon's home came up before this service could see it, so
     * nothing else can be in front. Ours goes on top once (as couch-tv's FireWatch does), unless it keeps crashing.
     */
    /** The running service, for the sleep timer (same process: main). */
    private static volatile FireHomeService running;

    /**
     * Fire TV's standby without ADB (Amazon closes the app's own ADB): an accessibility service may "lock the screen",
     * which Android does by putting the device to sleep. False if the service isn't running.
     */
    static boolean sleepNow() {
        FireHomeService s = running;
        // The action came with Android 9: Fire OS 6 (Android 7) can't put the stick to sleep this way.
        return s != null && android.os.Build.VERSION.SDK_INT >= 28 && s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    @Override public void onDestroy() {
        running = null;
        super.onDestroy();
    }

    @Override protected void onServiceConnected() {
        running = this;
        if (SystemClock.elapsedRealtime() > BOOT_WINDOW_MS || Watchdog.crashedTooOften(this)) return;
        AppLog.w("fire home: bound just after a restart, opening Free My TV");
        launchedAt = SystemClock.uptimeMillis();
        open();
    }

    private static final long BOOT_WINDOW_MS = 3 * 60_000L;

    @Override public void onInterrupt() {}
}
