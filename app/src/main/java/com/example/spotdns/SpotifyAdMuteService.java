package com.example.spotdns;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.util.Log;

import java.util.Locale;
import java.util.regex.Pattern;

public final class SpotifyAdMuteService extends AccessibilityService {
    public static final String PREF_MUTE_STATE = "spotdns_ad_mute";
    public static final String PREF_IS_MUTED = "muted_by_spotdns";
    public static final String PREF_PREVIOUS_VOLUME = "previous_media_volume";
    private static final String TAG = "SpotDNSAdMute";
    private static final String SPOTIFY_PACKAGE = "com.spotify.music";
    private static final int RESTORE_DELAY_MS = 2500;
    private static final int MAX_MUTE_DURATION_MS = 90_000;
    private static final Pattern AD_COUNT = Pattern.compile("^ad\\s+\\d+\\s+of\\s+\\d+$");
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audioManager;
    private boolean muteActive;
    private boolean skipAttempted;

    private final Runnable restoreAfterQuietPeriod = this::restoreVolume;
    private final Runnable restoreAfterMaximum = this::restoreVolume;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        restoreStaleMute();

        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.packageNames = new String[]{SPOTIFY_PACKAGE};
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_SCROLLED;
            setServiceInfo(info);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || !SPOTIFY_PACKAGE.contentEquals(event.getPackageName())) {
            return;
        }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            if (muteActive && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                scheduleRestore();
            }
            return;
        }

        try {
            boolean spotifyWindow = SPOTIFY_PACKAGE.contentEquals(root.getPackageName());
            boolean adVisible = spotifyWindow && containsAdLabel(root);

            if (adVisible) {
                if (!skipAttempted && clickSkipControl(root)) {
                    skipAttempted = true;
                }
                muteForAd();
            } else if (muteActive) {
                scheduleRestore();
            }
        } finally {
            root.recycle();
        }
    }

    private boolean containsAdLabel(AccessibilityNodeInfo node) {
        if (node == null) {
            return false;
        }
        if (isAdLabel(node.getText()) || isAdLabel(node.getContentDescription())) {
            return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    if (containsAdLabel(child)) {
                        return true;
                    }
                } finally {
                    child.recycle();
                }
            }
        }
        return false;
    }

    private boolean isAdLabel(CharSequence value) {
        if (value == null) {
            return false;
        }
        String text = value.toString().trim().toLowerCase(Locale.ROOT);
        return text.equals("advertisement")
                || text.equals("sponsored")
                || text.equals("ad")
                || AD_COUNT.matcher(text).matches()
                || text.contains("skip ad")
                || text.contains("skip advertisement");
    }

    private boolean clickSkipControl(AccessibilityNodeInfo node) {
        if (node == null) {
            return false;
        }
        if (isSkipLabel(node.getText()) || isSkipLabel(node.getContentDescription())) {
            AccessibilityNodeInfo candidate = AccessibilityNodeInfo.obtain(node);
            for (int depth = 0; candidate != null && depth < 5; depth++) {
                if (candidate.isClickable()) {
                    try {
                        return candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    } catch (RuntimeException e) {
                        Log.e(TAG, "Could not activate Spotify's ad skip control", e);
                        return false;
                    } finally {
                        candidate.recycle();
                    }
                }
                AccessibilityNodeInfo parent = candidate.getParent();
                candidate.recycle();
                candidate = parent;
            }
            if (candidate != null) {
                candidate.recycle();
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    if (clickSkipControl(child)) {
                        return true;
                    }
                } finally {
                    child.recycle();
                }
            }
        }
        return false;
    }

    private boolean isSkipLabel(CharSequence value) {
        if (value == null) {
            return false;
        }
        String text = value.toString().trim().toLowerCase(Locale.ROOT);
        return text.equals("skip ad") || text.equals("skip advertisement");
    }

    private void muteForAd() {
        if (audioManager == null) {
            audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager == null) {
            Log.e(TAG, "AudioManager is unavailable; cannot mute detected ad");
            return;
        }

        handler.removeCallbacks(restoreAfterQuietPeriod);
        handler.removeCallbacks(restoreAfterMaximum);
        if (!muteActive) {
            int currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            getSharedPreferences(PREF_MUTE_STATE, MODE_PRIVATE).edit()
                    .putInt(PREF_PREVIOUS_VOLUME, currentVolume)
                    .putBoolean(PREF_IS_MUTED, true)
                    .apply();
            muteActive = true;
        }
        try {
            audioManager.setStreamVolume(
                    AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
            handler.postDelayed(restoreAfterMaximum, MAX_MUTE_DURATION_MS);
        } catch (RuntimeException e) {
            Log.e(TAG, "Could not mute media volume for detected Spotify ad", e);
            restoreVolume();
        }
    }

    private void scheduleRestore() {
        handler.removeCallbacks(restoreAfterQuietPeriod);
        handler.postDelayed(restoreAfterQuietPeriod, RESTORE_DELAY_MS);
    }

    private void restoreStaleMute() {
        boolean savedMute = getSharedPreferences(PREF_MUTE_STATE, MODE_PRIVATE)
                .getBoolean(PREF_IS_MUTED, false);
        if (savedMute) {
            restoreVolume();
        }
    }

    private void restoreVolume() {
        handler.removeCallbacks(restoreAfterQuietPeriod);
        handler.removeCallbacks(restoreAfterMaximum);
        if (audioManager == null) {
            audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        }
        boolean savedMute = getSharedPreferences(PREF_MUTE_STATE, MODE_PRIVATE)
                .getBoolean(PREF_IS_MUTED, false);
        if (audioManager != null && savedMute) {
            int currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int previousVolume = getSharedPreferences(PREF_MUTE_STATE, MODE_PRIVATE)
                    .getInt(PREF_PREVIOUS_VOLUME, 0);
            if (currentVolume == 0 && previousVolume > 0) {
                try {
                    audioManager.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            previousVolume,
                            AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
                } catch (RuntimeException e) {
                    Log.e(TAG, "Could not restore media volume after ad", e);
                }
            }
            getSharedPreferences(PREF_MUTE_STATE, MODE_PRIVATE).edit()
                    .putBoolean(PREF_IS_MUTED, false)
                    .apply();
        }
        muteActive = false;
        skipAttempted = false;
    }

    @Override
    public void onInterrupt() {
        restoreVolume();
    }

    @Override
    public void onDestroy() {
        restoreVolume();
        super.onDestroy();
    }
}
