package com.soundtrack.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * v1.7.0：把网页播放器接到系统媒体会话上。
 * 蓝牙耳机 / 车机 AVRCP / 锁屏控件按下播放键时，系统会回调这里，
 * 这里再把命令丢回 WebView 的 window.mediaCmd()，音频始终由网页播放。
 */
public class MediaPlaybackService extends Service {

    public static final String ACTION_CMD = "com.soundtrack.app.MEDIA_CMD";
    public static final String EXTRA_CMD = "cmd";

    private static final String CHANNEL = "soundtrack_media";
    private static final int NID = 1101;

    private static MediaPlaybackService INSTANCE;

    private MediaSession session;
    private AudioManager am;
    private PowerManager.WakeLock wake;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean playing = false;
    private String title = "声屿";
    private String artist = "轻触继续播放";
    private String lrc = "";
    private long posMs = 0;
    private long durMs = 0;

    public static MediaPlaybackService get() {
        return INSTANCE;
    }

    private final AudioManager.OnAudioFocusChangeListener focus = null; // v1.7.1：不再抢焦点

    @Override
    public void onCreate() {
        super.onCreate();
        INSTANCE = this;
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        try {
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soundtrack:playback");
            wake.setReferenceCounted(false);
        } catch (Exception ignored) {
        }

        ensureChannel();

        session = new MediaSession(this, "Soundtrack");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                send("play");
            }

            @Override
            public void onPause() {
                send("pause");
            }

            @Override
            public void onStop() {
                send("pause");
            }

            @Override
            public void onSkipToNext() {
                send("next");
            }

            @Override
            public void onSkipToPrevious() {
                send("prev");
            }

            @Override
            public void onSeekTo(long pos) {
                MainActivity.runJs("window.mediaSeek&&mediaSeek(" + (pos / 1000.0) + ")");
            }
        });
        session.setActive(true);

        pushState();
        // 先把自己挂到前台，避免 8.0+ 起服务 5 秒内未 startForeground 被杀
        startForegroundSafely(buildNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CMD.equals(intent.getAction())) {
            String c = intent.getStringExtra(EXTRA_CMD);
            if (c != null) send(c);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        INSTANCE = null;
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
                session = null;
            }
        } catch (Exception ignored) {
        }
        releaseWake();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** 网页播放中每秒推一次（以及每次换句歌词、播放/暂停/切歌） */
    public void update(final String t, final String a, final boolean isPlaying, final long pos, final long dur, final String lyric) {
        // JS 桥在子线程回调，统一丢回主线程，避免 startForeground/通知操作线程异常
        ui.post(new Runnable() {
            @Override
            public void run() {
                apply(t, a, isPlaying, pos, dur, lyric);
            }
        });
    }

    private void apply(String t, String a, boolean isPlaying, long pos, long dur, String lyric) {
        if (t != null && t.length() > 0) title = t;
        if (a != null) artist = a;
        if (lyric != null) lrc = lyric;
        if (dur > 0) durMs = dur;
        boolean posJump = Math.abs(pos - posMs) > 3000;
        posMs = Math.max(0, pos);
        boolean changed = (isPlaying != playing);
        playing = isPlaying;

        if (playing) {
            acquireWake();
            if (changed) {
                startForegroundSafely(buildNotification());
                pushState();
                MainActivity.runJs("window.mlog&&mlog('会话状态: 播放中')");
            } else {
                pushState();          // 让系统进度条跟着走
                notifyOnly();
            }
        } else {
            releaseWake();
            if (changed || posJump) {
                pushState();
                if (changed) MainActivity.runJs("window.mlog&&mlog('会话状态: 已暂停')");
            }
            notifyOnly();
            // 保持前台服务与会话不释放，耳机再按播放时系统仍会把按键交给我们
        }
    }

    /** 只刷新通知内容，不重复走 startForeground（避免每秒一次的前台切换） */
    private String lastNotifKey = "";
    private void notifyOnly() {
        String key = notifTitle() + "|" + notifText() + "|" + playing;
        if (key.equals(lastNotifKey)) return;   // 文字没变就不重建通知，省电
        lastNotifKey = key;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NID, buildNotification());
        } catch (Exception ignored) {
        }
    }

    /* ---------------- 内部 ---------------- */

    private void send(String cmd) {
        MainActivity.runJs("window.mlog&&mlog('会话收到: " + cmd + "')");
        MainActivity.runJs("window.mediaCmd&&mediaCmd('" + cmd + "')");
    }

    private void pushState() {
        try {
            if (session == null) return;
            MediaMetadata md = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, notifText())
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durMs)
                    .build();
            session.setMetadata(md);

            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_SEEK_TO;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                            posMs, playing ? 1f : 0f)
                    .build();
            session.setPlaybackState(ps);
        } catch (Exception ignored) {
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "播放控制",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        } catch (Exception ignored) {
        }
    }

    private PendingIntent cmdIntent(String cmd, int code) {
        Intent i = new Intent(this, MediaPlaybackService.class);
        i.setAction(ACTION_CMD);
        i.putExtra(EXTRA_CMD, cmd);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, code, i, flags);
    }

    /** 通知第一行：歌名 · 歌手；歌名太长就只留歌名 */
    private String notifTitle() {
        String t = title == null ? "" : title.trim();
        String a = artist == null ? "" : artist.trim();
        if (t.length() == 0) return "声屿";
        if (a.length() == 0 || t.length() > 16) return t;
        return t + " · " + a;
    }

    /** 通知第二行：有歌词就放歌词，没有就退回歌手名 */
    private String notifText() {
        String l = lrc == null ? "" : lrc.trim();
        if (l.length() > 0) return l;
        return artist == null ? "" : artist;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        int pflags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) pflags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 99, open, pflags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL);
        else b = new Notification.Builder(this);

        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(notifTitle())
                .setContentText(notifText())
                .setContentIntent(pi)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "上一首", cmdIntent("prev", 11)).build());
        b.addAction(new Notification.Action.Builder(
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "暂停" : "播放", cmdIntent("toggle", 12)).build());
        b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_media_next, "下一首", cmdIntent("next", 13)).build());

        if (Build.VERSION.SDK_INT >= 21) {
            Notification.MediaStyle ms = new Notification.MediaStyle();
            ms.setShowActionsInCompactView(0, 1, 2);
            if (session != null) ms.setMediaSession(session.getSessionToken());
            b.setStyle(ms);
        }
        return b.build();
    }

    private void startForegroundSafely(Notification n) {
        lastNotifKey = notifTitle() + "|" + notifText() + "|" + playing;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NID, n);
            }
        } catch (Exception e) {
            try {
                startForeground(NID, n);
            } catch (Exception ignored) {
            }
        }
    }

    // v1.7.1：焦点完全交给 WebView，本服务不再申请/放弃音频焦点，
    // 否则会把自己的播放器从焦点上挤掉（表现为“响一下就停”）。

    private void acquireWake() {
        try {
            if (wake != null && !wake.isHeld()) wake.acquire(3 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception ignored) {
        }
    }
}