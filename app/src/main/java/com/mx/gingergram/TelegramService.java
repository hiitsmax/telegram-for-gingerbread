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
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;
import android.widget.RemoteViews;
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
    private final Handler main = new Handler();
    private final LocalBinder binder = new LocalBinder();
    private final ArrayList<Listener> listeners = new ArrayList<Listener>();
    private final HashMap<Long, DialogSummary> peers = new HashMap<Long, DialogSummary>();
    private final SecureRandom random = new SecureRandom();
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

    public interface Listener {
        void onConnectionChanged(boolean connected);
        void onMessagesChanged(long peerKey);
    }

    public static void start(Context context) {
        context.startService(new Intent(context, TelegramService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        store = new SQLiteSessionStore(this);
        client = new MtProtoClient(main, store);
        client.setListener(this);
        registerReceiver(connectivity, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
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
            ArrayList<UpdatesParser.Update> updates = UpdatesParser.parse(body);
            for (UpdatesParser.Update update : updates) persistIncoming(update);
        } catch (Throwable ignored) { }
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
            if (update.folderId == 0) refresh = true;
            notifyMessages(update.peerKey);
        }
        if (refresh && ready) refreshMainDialogs();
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
                old.avatarKey, old.strippedThumb, old.peerAccessHash, old.photoDcId);
        mainDialogs.remove(old); mainDialogs.add(0, changed);
        peers.put(Long.valueOf(changed.peerKey), changed);
    }

    private void setMainDialogs(ArrayList<DialogSummary> dialogs) {
        mainDialogs = dialogs; peers.clear();
        for (DialogSummary dialog : dialogs) peers.put(Long.valueOf(dialog.peerKey), dialog);
    }

    private void loadDialogs(final int folderId, final Callback<ArrayList<DialogSummary>> callback) {
        if (!ready) { callback.onError(new IllegalStateException("Connessione in corso")); return; }
        if (folderId == 0 && mainDialogs != null) {
            callback.onSuccess(new ArrayList<DialogSummary>(mainDialogs)); return;
        }
        send(MtProtoRequests.messagesGetDialogs(folderId, 200), new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try { callback.onSuccess(DialogsParser.parse(body, folderId)); }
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

    private void showMessageNotification(UpdatesParser.Update update) {
        DialogSummary dialog = peers.get(Long.valueOf(update.peerKey));
        Intent intent = dialog == null ? new Intent(this, MainActivity.class)
                : ConversationActivity.intent(this, dialog);
        int id = notificationId(update.peerKey);
        PendingIntent open = PendingIntent.getActivity(this, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT);
        Bitmap avatar = dialog == null || dialog.strippedThumb == null ? null
                : AvatarLoader.decode(dialog.strippedThumb, dp(32));
        Notification notification = notification(dialog.title, update.item.text, open, avatar);
        notification.flags |= Notification.FLAG_AUTO_CANCEL;
        notification.defaults = Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE
                | Notification.DEFAULT_LIGHTS;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(id, notification);
    }

    private Notification notification(String title, String text, PendingIntent open, Bitmap avatar) {
        Notification notification = new Notification(R.drawable.ic_contact_picture,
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
