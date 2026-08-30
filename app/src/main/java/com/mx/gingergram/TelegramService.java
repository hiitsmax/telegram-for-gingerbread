package com.mx.gingergram;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.widget.RemoteViews;
import com.mx.gingergram.avatar.AvatarDiskCache;
import com.mx.gingergram.mtproto.Callback;
import com.mx.gingergram.mtproto.DialogsParser;
import com.mx.gingergram.mtproto.HistoryParser;
import com.mx.gingergram.mtproto.MtProtoClient;
import com.mx.gingergram.mtproto.MtProtoRequests;
import com.mx.gingergram.mtproto.Session;
import com.mx.gingergram.mtproto.TlRequest;
import com.mx.gingergram.mtproto.UpdatesParser;
import com.mx.gingergram.storage.SQLiteSessionStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;

/** Single owner of the authenticated MTProto connection and message persistence. */
public final class TelegramService extends Service implements MtProtoClient.Listener {
    private static final String TAG = "TGGB";
    private static final long ALERT_COOLDOWN_MS = 2000L;
    private static final long FOLDER_EDIT_COOLDOWN_MS = 3000L;
    private static final long[] VIBRATE_SHORT = { 0, 150 };
    private static final long[] VIBRATE_DOUBLE = { 0, 120, 100, 120 };
    private final Handler main = new Handler();
    private final LocalBinder binder = new LocalBinder();
    private final ArrayList<Listener> listeners = new ArrayList<Listener>();
    private final HashMap<Long, DialogSummary> peers = new HashMap<Long, DialogSummary>();
    private final HashMap<Long, PeerNotificationSettings> notificationSettings =
            new HashMap<Long, PeerNotificationSettings>();
    private final HashMap<Long, Long> lastAlertAt = new HashMap<Long, Long>();
    private final SecureRandom random = new SecureRandom();
    private final HandlerThread notificationThread = new HandlerThread("tggb-notifications");
    private Handler notificationWork;
    private AvatarDiskCache avatarDiskCache;
    private SQLiteSessionStore store;
    private MtProtoClient client;
    private ArrayList<DialogSummary> mainDialogs;
    private int mainDcId;
    private long visiblePeer;
    private boolean connecting;
    private boolean ready;
    private boolean reconnectScheduled;
    private boolean loginChecked;
    private int retry;
    private long folderEditAllowedAt;

    public interface Listener {
        void onConnectionChanged(boolean connected);
        void onMessagesChanged(long peerKey);
    }

    public static void start(Context context) {
        context.startService(new Intent(context, TelegramService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        notificationThread.start();
        notificationWork = new Handler(notificationThread.getLooper());
        avatarDiskCache = new AvatarDiskCache(this);
        store = new SQLiteSessionStore(this);
        client = new MtProtoClient(main, store);
        client.setListener(this);
        registerReceiver(connectivity, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        store.loadPeerNotificationSettings(
                new Callback<HashMap<Long, PeerNotificationSettings>>() {
            public void onSuccess(final HashMap<Long, PeerNotificationSettings> settings) {
                main.post(new Runnable() { public void run() {
                    notificationSettings.clear(); notificationSettings.putAll(settings);
                    if (BuildConfig.DEBUG) Log.d(TAG, "notification overrides ready count="
                            + notificationSettings.size());
                    checkLogin();
                }});
            }
            public void onError(final Throwable error) { main.post(new Runnable() { public void run() {
                Log.e(TAG, "notification overrides load failed", error); stopSelf();
            }}); }
        });
    }

    private void checkLogin() {
        store.isLoggedIn(new Callback<Boolean>() {
            public void onSuccess(final Boolean loggedIn) { main.post(new Runnable() { public void run() {
                loginChecked = true;
                if (loggedIn.booleanValue()) connect(); else stopSelf();
            }}); }
            public void onError(Throwable error) { main.post(new Runnable() { public void run() {
                stopSelf();
            }}); }
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (loginChecked) connect();
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public void onDestroy() {
        unregisterReceiver(connectivity);
        notificationThread.quit();
        if (client != null) client.stop();
        super.onDestroy();
    }

    private void connect() {
        if (ready || connecting || !networkAvailable()) return;
        connecting = true;
        client.loadSession(new Callback<Session>() {
            public void onSuccess(final Session session) {
                if (session == null) { connecting = false; stopSelf(); return; }
                mainDcId = session.dcId;
                client.connect(MainActivity.host(session.dcId), 443, new Callback<Void>() {
                    public void onSuccess(Void ignored) { initialize(); }
                    public void onError(Throwable error) { failed(error); }
                });
            }
            public void onError(Throwable error) { failed(error); }
        });
    }

    private void initialize() {
        client.sendInitConnection(MainActivity.LAYER, BuildConfig.TELEGRAM_API_ID, Build.MODEL,
                Build.VERSION.RELEASE, BuildConfig.VERSION_NAME,
                MtProtoRequests.messagesGetDialogs(0, 200), new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try {
                    setMainDialogs(DialogsParser.parse(body, 0));
                    connecting = false; ready = true; retry = 0;
                    notifyConnection();
                    Log.d(TAG, "service connected dialogs=" + mainDialogs.size());
                } catch (Throwable error) { failed(error); }
            }
            public void onError(Throwable error) { failed(error); }
        });
    }

    private void failed(Throwable error) {
        if (!connecting && !ready && reconnectScheduled) return;
        connecting = false; ready = false;
        notifyConnection();
        Log.d(TAG, "service connection lost type=" + error.getClass().getSimpleName());
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        if (reconnectScheduled || !networkAvailable()) return;
        reconnectScheduled = true;
        long delay = Math.min(60000L, 1000L << Math.min(retry++, 6));
        main.postDelayed(new Runnable() { public void run() {
            reconnectScheduled = false; connect();
        }}, delay);
    }

    public void onConnectionError(Throwable error) { failed(error); }

    public void onUpdate(byte[] body) {
        try {
            applyFolderUpdates(UpdatesParser.parseFolders(body));
            applyNotificationUpdates(UpdatesParser.parseNotificationSettings(body));
            ArrayList<UpdatesParser.Update> updates = UpdatesParser.parse(body);
            for (UpdatesParser.Update update : updates) persistIncoming(update);
        } catch (Throwable error) {
            if (BuildConfig.DEBUG) Log.d(TAG, "service update parse failed", error);
        }
    }

    private void persistIncoming(final UpdatesParser.Update update) {
        store.saveIncomingMessage(update.peerKey, update.item, new Callback<Boolean>() {
            public void onSuccess(final Boolean inserted) { main.post(new Runnable() { public void run() {
                if (!inserted.booleanValue()) return;
                updateDialog(update);
                notifyMessages(update.peerKey);
                if (visiblePeer != update.peerKey
                        && peers.containsKey(Long.valueOf(update.peerKey)))
                    showMessageNotification(update);
            }}); }
            public void onError(Throwable error) { Log.d(TAG, "incoming persist failed"); }
        });
    }

    private void applyFolderUpdates(ArrayList<UpdatesParser.FolderUpdate> updates) {
        boolean refresh = false;
        for (UpdatesParser.FolderUpdate update : updates) {
            DialogSummary dialog = peers.remove(Long.valueOf(update.peerKey));
            if (dialog != null && mainDialogs != null) mainDialogs.remove(dialog);
            lastAlertAt.remove(Long.valueOf(update.peerKey));
            if (update.folderId == 1)
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                        .cancel(notificationId(update.peerKey));
            if (update.folderId == 0) refresh = true;
            notifyMessages(update.peerKey);
        }
        if (refresh && ready) refreshMainDialogs();
    }

    private void applyNotificationUpdates(
            ArrayList<UpdatesParser.NotificationUpdate> updates) {
        for (UpdatesParser.NotificationUpdate update : updates) {
            syncMute(update.peerKey, update.muteUntil, "updateNotifySettings");
            replaceDialogMute(update.peerKey, update.muteUntil);
            notifyMessages(update.peerKey);
        }
    }

    private void replaceDialogMute(long peerKey, int muteUntil) {
        DialogSummary old = peers.get(Long.valueOf(peerKey));
        if (old == null || old.muteUntil == muteUntil || mainDialogs == null) return;
        DialogSummary changed = new DialogSummary(old.peerKey, old.title, old.preview,
                old.avatarKey, old.strippedThumb, old.peerAccessHash, old.photoDcId, muteUntil);
        int index = mainDialogs.indexOf(old);
        if (index >= 0) mainDialogs.set(index, changed);
        peers.put(Long.valueOf(peerKey), changed);
    }

    private void syncMute(long peerKey, int muteUntil, String source) {
        long now = System.currentTimeMillis() / 1000L;
        boolean muted = muteUntil > now;
        PeerNotificationSettings current = settings(peerKey);
        PeerNotificationSettings changed = current.withMute(muted, muted ? muteUntil : 0);
        if (!changed.equals(current)) saveSettings(peerKey, changed, source);
    }

    private PeerNotificationSettings settings(long peerKey) {
        PeerNotificationSettings value = notificationSettings.get(Long.valueOf(peerKey));
        if (value == null) return PeerNotificationSettings.DEFAULT;
        if (value.muted && !value.isMuted(System.currentTimeMillis() / 1000L)) {
            value = value.withMute(false, 0);
            saveSettings(peerKey, value, "mute expired");
        }
        return value;
    }

    private void saveSettings(long peerKey, PeerNotificationSettings value, String source) {
        if (value.isDefault()) notificationSettings.remove(Long.valueOf(peerKey));
        else notificationSettings.put(Long.valueOf(peerKey), value);
        final long savedPeer = peerKey;
        store.savePeerNotificationSettings(peerKey, value, new Callback<Void>() {
            public void onSuccess(Void ignored) { }
            public void onError(Throwable error) {
                Log.e(TAG, "peer notification settings save failed peer=" + savedPeer, error);
            }
        });
        if (BuildConfig.DEBUG) Log.d(TAG, "peer notification settings peer=" + peerKey
                + " source=" + source + " muted=" + value.muted
                + " muteUntil=" + value.muteUntil + " sound=" + soundLabel(value.sound)
                + " vibration=" + value.vibration + " overrides=" + notificationSettings.size());
    }

    private void refreshMainDialogs() {
        send(MtProtoRequests.messagesGetDialogs(0, 200), new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try { setMainDialogs(DialogsParser.parse(body, 0)); notifyMessages(0); }
                catch (Throwable ignored) { }
            }
            public void onError(Throwable ignored) { }
        });
    }

    private void updateDialog(UpdatesParser.Update update) {
        updateDialog(update.peerKey, update.item.text);
    }

    private void updateDialog(long peerKey, String preview) {
        DialogSummary old = peers.get(Long.valueOf(peerKey));
        if (old == null || mainDialogs == null) return;
        DialogSummary changed = new DialogSummary(old.peerKey, old.title, preview,
                old.avatarKey, old.strippedThumb, old.peerAccessHash, old.photoDcId,
                old.muteUntil);
        mainDialogs.remove(old); mainDialogs.add(0, changed);
        peers.put(Long.valueOf(changed.peerKey), changed);
    }

    private void setMainDialogs(ArrayList<DialogSummary> dialogs) {
        mainDialogs = dialogs; peers.clear();
        for (DialogSummary dialog : dialogs) {
            peers.put(Long.valueOf(dialog.peerKey), dialog);
            syncMute(dialog.peerKey, dialog.muteUntil, "dialogs");
        }
    }

    private void loadDialogs(final int folderId, final Callback<ArrayList<DialogSummary>> callback) {
        if (!ready) { callback.onError(new IllegalStateException("Connessione in corso")); return; }
        if (folderId == 0 && mainDialogs != null) {
            callback.onSuccess(new ArrayList<DialogSummary>(mainDialogs)); return;
        }
        send(MtProtoRequests.messagesGetDialogs(folderId, 200), new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try {
                    ArrayList<DialogSummary> dialogs = DialogsParser.parse(body, folderId);
                    for (DialogSummary dialog : dialogs)
                        syncMute(dialog.peerKey, dialog.muteUntil, "dialogs folder=" + folderId);
                    callback.onSuccess(dialogs);
                }
                catch (Throwable error) { callback.onError(error); }
            }
            public void onError(Throwable error) { callback.onError(error); }
        });
    }

    private void history(final long peerKey, long accessHash, int offsetId, final int limit,
                         final Callback<HistoryParser.Page> callback) {
        try {
            send(MtProtoRequests.messagesGetHistory(peerKey, accessHash, offsetId, limit),
                    new Callback<byte[]>() {
                public void onSuccess(byte[] body) {
                    try {
                        final HistoryParser.Page page = HistoryParser.parse(body, peerKey, limit);
                        store.saveMessages(peerKey, page.items, null);
                        callback.onSuccess(page);
                    } catch (Throwable error) { callback.onError(error); }
                }
                public void onError(Throwable error) { callback.onError(error); }
            });
        } catch (Throwable error) { callback.onError(error); }
    }

    private void moveDialog(final DialogSummary dialog, final int folderId,
                            final Callback<Void> callback) {
        if (dialog == null || (folderId != 0 && folderId != 1)) {
            callback.onError(new IllegalArgumentException("folder")); return;
        }
        if (!ready) {
            callback.onError(new IllegalStateException("Connessione in corso")); return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < folderEditAllowedAt) {
            callback.onError(new IllegalStateException("Folder edit cooldown")); return;
        }
        folderEditAllowedAt = now + FOLDER_EDIT_COOLDOWN_MS;
        final long started = now;
        send(MtProtoRequests.foldersEditPeerFolders(dialog.peerKey,
                dialog.peerAccessHash, folderId), new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try {
                    ArrayList<UpdatesParser.FolderUpdate> updates =
                            UpdatesParser.parseFolders(body);
                    if (updates.isEmpty()) throw new IllegalStateException("Missing folder update");
                    applyFolderUpdates(updates);
                    if (BuildConfig.DEBUG) Log.d(TAG, "folder edit success peer="
                            + dialog.peerKey + " folder=" + folderId + " elapsedMs="
                            + (SystemClock.elapsedRealtime() - started));
                    callback.onSuccess(null);
                } catch (Throwable error) { callback.onError(error); }
            }
            public void onError(Throwable error) { callback.onError(error); }
        });
    }

    private void setMuted(final DialogSummary dialog, final boolean muted,
                          final Callback<Void> callback) {
        if (dialog == null) { callback.onError(new IllegalArgumentException("dialog")); return; }
        final int muteUntil = muted ? Integer.MAX_VALUE : 0;
        send(MtProtoRequests.accountUpdateNotifySettings(dialog.peerKey,
                dialog.peerAccessHash, muteUntil), new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try {
                    if (!MtProtoRequests.isTrue(body))
                        throw new IllegalStateException("Telegram rejected notification settings");
                    syncMute(dialog.peerKey, muteUntil, "context menu");
                    replaceDialogMute(dialog.peerKey, muteUntil);
                    lastAlertAt.remove(Long.valueOf(dialog.peerKey));
                    if (muted) ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                            .cancel(notificationId(dialog.peerKey));
                    notifyMessages(dialog.peerKey);
                    callback.onSuccess(null);
                } catch (Throwable error) { callback.onError(error); }
            }
            public void onError(Throwable error) { callback.onError(error); }
        });
    }

    private void setSound(long peerKey, String sound) {
        PeerNotificationSettings current = settings(peerKey);
        PeerNotificationSettings changed = current.withSound(sound);
        if (!changed.equals(current)) saveSettings(peerKey, changed, "sound picker");
    }

    private void setVibration(long peerKey, int vibration) {
        PeerNotificationSettings current = settings(peerKey);
        PeerNotificationSettings changed = current.withVibration(vibration);
        if (!changed.equals(current)) saveSettings(peerKey, changed, "vibration picker");
    }

    private void send(TlRequest request, Callback<byte[]> callback) {
        if (!ready) { if (callback != null) callback.onError(new IllegalStateException("Connessione in corso")); return; }
        client.send(request, callback);
    }

    private void notifyConnection() {
        for (Listener listener : new ArrayList<Listener>(listeners))
            listener.onConnectionChanged(ready);
    }

    private void notifyMessages(long peerKey) {
        for (Listener listener : new ArrayList<Listener>(listeners)) listener.onMessagesChanged(peerKey);
    }

    private void showMessageNotification(final UpdatesParser.Update update) {
        final PeerNotificationSettings settings = settings(update.peerKey);
        if (settings.isMuted(System.currentTimeMillis() / 1000L)) {
            if (BuildConfig.DEBUG) Log.d(TAG, "notification suppressed peer=" + update.peerKey
                    + " message=" + update.item.id + " muteUntil=" + settings.muteUntil);
            return;
        }
        final DialogSummary dialog = peers.get(Long.valueOf(update.peerKey));
        if (dialog == null) return;
        Intent intent = ConversationActivity.intent(this, dialog);
        final int id = notificationId(update.peerKey);
        final PendingIntent open = PendingIntent.getActivity(this, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT);
        long now = SystemClock.elapsedRealtime();
        Long previous = lastAlertAt.get(Long.valueOf(update.peerKey));
        final boolean alert = previous == null || now - previous.longValue() >= ALERT_COOLDOWN_MS;
        if (alert) {
            lastAlertAt.put(Long.valueOf(update.peerKey), Long.valueOf(now));
        }
        final long queuedAt = now;
        notificationWork.post(new Runnable() { public void run() {
            Bitmap avatar = dialog.avatarKey == 0 ? null
                    : avatarDiskCache.get(dialog.avatarKey, dp(32));
            Notification notification = notification(dialog.title, update.item.text, open, avatar);
            notification.flags |= Notification.FLAG_AUTO_CANCEL;
            notification.defaults = Notification.DEFAULT_LIGHTS;
            if (alert) applyAlert(notification, settings);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(id, notification);
            if (BuildConfig.DEBUG) Log.d(TAG, "notification shown peer=" + update.peerKey
                    + " message=" + update.item.id + " alert=" + alert
                    + " avatar=" + (avatar == null ? "placeholder" : "disk")
                    + " photo=" + dialog.avatarKey
                    + " loadMs=" + (SystemClock.elapsedRealtime() - queuedAt)
                    + " sound=" + soundLabel(settings.sound)
                    + " vibration=" + settings.vibration);
        }});
    }

    private static void applyAlert(Notification notification,
                                   PeerNotificationSettings settings) {
        if (settings.sound == null) notification.defaults |= Notification.DEFAULT_SOUND;
        else if (settings.sound.length() != 0) notification.sound = Uri.parse(settings.sound);
        if (settings.vibration == PeerNotificationSettings.VIBRATION_DEFAULT)
            notification.defaults |= Notification.DEFAULT_VIBRATE;
        else if (settings.vibration == PeerNotificationSettings.VIBRATION_SHORT)
            notification.vibrate = VIBRATE_SHORT;
        else if (settings.vibration == PeerNotificationSettings.VIBRATION_DOUBLE)
            notification.vibrate = VIBRATE_DOUBLE;
    }

    private static String soundLabel(String sound) {
        return sound == null ? "default" : sound.length() == 0 ? "silent" : "custom";
    }

    private Notification notification(String title, String text, PendingIntent open, Bitmap avatar) {
        Notification notification = new Notification(R.drawable.ic_launcher,
                text, System.currentTimeMillis());
        RemoteViews content = new RemoteViews(getPackageName(), R.layout.notification);
        if (avatar == null) content.setImageViewResource(R.id.notification_icon, R.drawable.ic_contact_picture);
        else content.setImageViewBitmap(R.id.notification_icon, avatar);
        content.setTextViewText(R.id.notification_title, title);
        content.setTextViewText(R.id.notification_text, text);
        notification.contentView = content;
        notification.contentIntent = open;
        return notification;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static int notificationId(long peerKey) {
        int value = (int) (peerKey ^ (peerKey >>> 32));
        value &= 0x7fffffff;
        return value < 2 ? value + 2 : value;
    }

    private boolean networkAvailable() {
        NetworkInfo info = ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE))
                .getActiveNetworkInfo();
        return info != null && info.isConnected();
    }

    private final BroadcastReceiver connectivity = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            if (networkAvailable()) connect();
        }
    };

    public final class LocalBinder extends Binder {
        public boolean isReady() { return ready; }
        public int mainDcId() { return mainDcId; }
        public void addListener(Listener listener) {
            if (!listeners.contains(listener)) listeners.add(listener);
            listener.onConnectionChanged(ready);
        }
        public void removeListener(Listener listener) { listeners.remove(listener); }
        public void setVisiblePeer(long peerKey) {
            visiblePeer = peerKey;
            if (peerKey != 0) ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                    .cancel(notificationId(peerKey));
        }
        public void loadDialogs(int folderId, Callback<ArrayList<DialogSummary>> callback) {
            TelegramService.this.loadDialogs(folderId, callback);
        }
        public PeerNotificationSettings notificationSettings(long peerKey) {
            return settings(peerKey);
        }
        public boolean isMuted(long peerKey) {
            return settings(peerKey).isMuted(System.currentTimeMillis() / 1000L);
        }
        public void moveDialog(DialogSummary dialog, int folderId, Callback<Void> callback) {
            TelegramService.this.moveDialog(dialog, folderId, callback);
        }
        public void setMuted(DialogSummary dialog, boolean muted, Callback<Void> callback) {
            TelegramService.this.setMuted(dialog, muted, callback);
        }
        public void setSound(long peerKey, String sound) {
            TelegramService.this.setSound(peerKey, sound);
        }
        public void setVibration(long peerKey, int vibration) {
            TelegramService.this.setVibration(peerKey, vibration);
        }
        public void loadMessages(long peerKey, int beforeId, int limit,
                                 Callback<ArrayList<MessageItem>> callback) {
            store.loadMessages(peerKey, beforeId, limit, callback);
        }
        public void loadHistory(long peerKey, long accessHash, int offsetId, int limit,
                                Callback<HistoryParser.Page> callback) {
            history(peerKey, accessHash, offsetId, limit, callback);
        }
        public void sendMessage(long peerKey, long accessHash, String text, final Callback<Void> callback) {
            try {
                send(MtProtoRequests.messagesSendMessage(peerKey, accessHash, text, random.nextLong()),
                        new Callback<byte[]>() {
                    public void onSuccess(byte[] ignored) {
                        updateDialog(peerKey, text);
                        callback.onSuccess(null);
                    }
                    public void onError(Throwable error) { callback.onError(error); }
                });
            } catch (Throwable error) { callback.onError(error); }
        }
        public void send(TlRequest request, Callback<byte[]> callback) {
            TelegramService.this.send(request, callback);
        }
    }
}
