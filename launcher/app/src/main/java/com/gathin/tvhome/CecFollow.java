package com.gathin.tvhome;

import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.util.HashMap;
import java.util.Map;

/**
 * Follow HDMI-CEC devices: when a CEC device (an Apple TV, an Xbox) wakes up while the TV is already on, open its
 * input. Seen on a TCL G10 (Google TV, Android 12): the TV hears the device's <Active Source> and answers with an
 * <Active Source> of its own, so it stays where it was; from standby the firmware's One Touch Play works, so the
 * first seconds after the screen comes on are left to it. Hosted by CecFollowService (CEC_FOLLOW_SERVICE=1), an
 * accessibility service with no events and no key filtering: binding keeps the process alive and lets it start
 * the input from the background. Watch it with: logcat -s CecFollow
 */
final class CecFollow {
    static final String TAG = "CecFollow";
    /** After the screen comes on, the firmware handles the wake itself. */
    static final long SCREEN_ON_GRACE_MS = 15_000;
    /** How long a device has to stay connected before its input opens, so a flickering state does nothing. */
    static final long SETTLE_MS = 500;
    /** At most one switch per device in this long, so the launcher never fights the TV or the device. */
    static final long REPEAT_MS = 5_000;
    /** cec_follow_default_input: after the screen comes on with no device waking, open that input after this long. */
    static final long DEFAULT_INPUT_DELAY_MS = 5_000;

    private final Context ctx;
    private final TvInputManager tim;
    private final String liveTvPackage;
    /** cec_follow_default_input (config.xml): the HDMI port to open at power-on when no device claims the screen. */
    private final String defaultInput;
    /** When a CEC device last woke up; a wake after screenOnAt means a device claimed the screen. */
    private long lastCecWakeAt = Long.MIN_VALUE;
    private final Runnable openDefault = this::openDefaultInput;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Integer> states = new HashMap<>();
    private final Map<String, Long> lastOpened = new HashMap<>();
    /** When the screen last came on; a start with the screen already on owes the firmware no grace. */
    private long screenOnAt;

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            screenOnAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "screen on");
            if (!defaultInput.isEmpty()) {
                handler.removeCallbacks(openDefault);
                handler.postDelayed(openDefault, DEFAULT_INPUT_DELAY_MS);
            }
        }
    };

    private final TvInputManager.TvInputCallback callback = new TvInputManager.TvInputCallback() {
        @Override
        public void onInputStateChanged(String inputId, int state) {
            changed(inputId, state);
        }

        @Override
        public void onInputAdded(String inputId) {
            changed(inputId, stateOf(inputId));
        }

        @Override
        public void onInputRemoved(String inputId) {
            states.remove(inputId);
            Log.i(TAG, inputId + " removed");
        }
    };

    private CecFollow(Context ctx, TvInputManager tim) {
        this.ctx = ctx;
        this.tim = tim;
        this.liveTvPackage = ctx.getString(R.string.live_tv_package);
        this.defaultInput = ctx.getString(R.string.cec_follow_default_input).trim();
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        long now = SystemClock.elapsedRealtime();
        screenOnAt = pm == null || pm.isInteractive() ? now - SCREEN_ON_GRACE_MS : now;
        try {
            for (TvInputInfo info : tim.getTvInputList()) {
                int state = stateOf(info.getId());
                states.put(info.getId(), state);
                Log.i(TAG, "watching " + info.getId() + " state " + state
                        + (info.getParentId() != null ? " (CEC device on " + info.getParentId() + ")" : ""));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "input list", e);
        }
        tim.registerCallback(callback, handler);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(screenOn, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            ctx.registerReceiver(screenOn, filter);
        }
    }

    /** Null on a device without TV inputs. */
    static CecFollow start(Context ctx) {
        TvInputManager tim = (TvInputManager) ctx.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return null;
        Log.i(TAG, "started");
        return new CecFollow(ctx, tim);
    }

    void stop() {
        handler.removeCallbacksAndMessages(null);
        tim.unregisterCallback(callback);
        try {
            ctx.unregisterReceiver(screenOn);
        } catch (IllegalArgumentException ignored) {
        }
        Log.i(TAG, "stopped");
    }

    /**
     * Whether a state change should open the device's input: a CEC device that just became connected, with the
     * screen on and past the wake grace, and not switched to in the last REPEAT_MS.
     */
    static boolean shouldOpen(Integer previous, int state, boolean cecDevice, boolean interactive,
                              long now, long screenOnAt, Long lastOpened) {
        if (!cecDevice || state != TvInputManager.INPUT_STATE_CONNECTED) return false;
        if (previous != null && previous == TvInputManager.INPUT_STATE_CONNECTED) return false;
        if (!interactive || now - screenOnAt < SCREEN_ON_GRACE_MS) return false;
        return lastOpened == null || now - lastOpened >= REPEAT_MS;
    }

    private void changed(String inputId, int state) {
        Integer previous = states.put(inputId, state);
        TvInputInfo info = infoOf(inputId);
        boolean cec = info != null && info.getParentId() != null;
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        boolean interactive = pm == null || pm.isInteractive();
        long now = SystemClock.elapsedRealtime();
        if (cec && state == TvInputManager.INPUT_STATE_CONNECTED
                && (previous == null || previous != TvInputManager.INPUT_STATE_CONNECTED)) lastCecWakeAt = now;
        boolean open = shouldOpen(previous, state, cec, interactive, now, screenOnAt, lastOpened.get(inputId));
        Log.i(TAG, inputId + " " + previous + " -> " + state + (cec ? " (CEC device)" : "")
                + " interactive=" + interactive + " sinceScreenOn=" + (now - screenOnAt) + "ms"
                + (open ? " -> opening in " + SETTLE_MS + "ms" : ""));
        if (!open) return;
        handler.postDelayed(() -> {
            if (stateOf(inputId) != TvInputManager.INPUT_STATE_CONNECTED) {
                Log.i(TAG, inputId + " no longer connected, not opening");
                return;
            }
            Long last = lastOpened.get(inputId);
            long at = SystemClock.elapsedRealtime();
            if (last != null && at - last < REPEAT_MS) return;
            lastOpened.put(inputId, at);
            open(inputId);
        }, SETTLE_MS);
    }

    /**
     * At power-on with no device waking: open defaultInput, through its CEC device when it has one (which also
     * wakes the device). Left alone when a device woke since the screen came on, or another device is awake.
     */
    private void openDefaultInput() {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return;
        if (lastCecWakeAt >= screenOnAt) {
            Log.i(TAG, "default input: a device woke since the screen came on, leaving it");
            return;
        }
        String target = defaultInput;
        String awake = null;
        try {
            for (TvInputInfo info : tim.getTvInputList()) {
                String parent = info.getParentId();
                if (parent == null) continue;
                int state = stateOf(info.getId());
                if (defaultInput.equals(parent)) {
                    if (state != TvInputManager.INPUT_STATE_DISCONNECTED) target = info.getId();
                } else if (state == TvInputManager.INPUT_STATE_CONNECTED) {
                    awake = info.getId();
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "input list", e);
        }
        if (awake != null) {
            Log.i(TAG, "default input: " + awake + " is awake, leaving it");
            return;
        }
        Log.i(TAG, "default input: opening " + target);
        lastOpened.put(target, SystemClock.elapsedRealtime());
        open(target);
    }

    /** The passthrough URI the Inputs menu opens, aimed at the Live TV app first (see MainActivity.openInput). */
    private void open(String inputId) {
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(TvContract.buildChannelUriForPassthroughInput(inputId),
                        "vnd.android.cursor.item/channel")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (liveTvPackage != null && !liveTvPackage.isEmpty()) {
            try {
                ctx.startActivity(new Intent(view).setPackage(liveTvPackage));
                Log.i(TAG, "opened " + inputId + " with " + liveTvPackage);
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "open with " + liveTvPackage, e);
            }
        }
        try {
            ctx.startActivity(view);
            Log.i(TAG, "opened " + inputId);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "open " + inputId, e);
        }
    }

    private TvInputInfo infoOf(String inputId) {
        try {
            return tim.getTvInputInfo(inputId);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private int stateOf(String inputId) {
        try {
            return tim.getInputState(inputId);
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
