package com.mx.gingergram.storage;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import com.mx.gingergram.MessageItem;
import com.mx.gingergram.PeerNotificationSettings;
import com.mx.gingergram.mtproto.Callback;
import com.mx.gingergram.mtproto.Session;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;

/** One-row asynchronous session store for API 10. */
public final class SQLiteSessionStore {
    private static final String TAG = "TGGB";
    private final HandlerThread thread = new HandlerThread("tggb-session-db");
    private final Handler handler;
    private final Helper helper;
    private volatile boolean closed;

    public SQLiteSessionStore(Context context) {
        Log.d(TAG, "session store open");
        helper = new Helper(context.getApplicationContext());
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    public void load(final Callback<Session> callback) {
        post(new Runnable() { public void run() {
            Cursor c = null;
            try {
                c = helper.getReadableDatabase().query("session", null, "id=1", null, null, null, null);
                if (!c.moveToFirst()) { Log.d(TAG, "session load empty"); if (callback != null) callback.onSuccess(null); return; }
                if (c.getInt(7) != 2) throw new IllegalStateException("Unsupported session version");
                Log.d(TAG, "session load dc=" + c.getInt(3));
                if (callback != null) callback.onSuccess(new Session(c.getBlob(1), c.getBlob(2), c.getInt(3), c.getBlob(4), c.getBlob(5), c.getLong(6), c.getInt(8), c.getInt(9), c.getInt(10), c.getInt(11), c.getLong(12)));
            } catch (Throwable e) { if (callback != null) callback.onError(e); } finally { if (c != null) c.close(); }
        }});
    }

    public void save(final Session session, final Callback<Void> callback) {
        post(new Runnable() { public void run() {
            try {
                if (session == null || session.authKey == null || session.authKey.length != 256
                        || session.authKeyId == null || session.authKeyId.length != 8
                        || session.serverSalt == null || session.serverSalt.length != 8
                        || session.sessionId == null || session.sessionId.length != 8)
                    throw new IllegalArgumentException("session data");
                SQLiteDatabase db = helper.getWritableDatabase();
                ContentValues v = new ContentValues();
                v.put("id", 1); v.put("auth_key", session.authKey); v.put("auth_key_id", session.authKeyId);
                v.put("dc_id", session.dcId); v.put("server_salt", session.serverSalt);
                v.put("session_id", session.sessionId); v.put("created_at", session.createdAt); v.put("version", 2);
                v.put("pts", session.pts); v.put("qts", session.qts); v.put("date", session.date); v.put("seq", session.seq);
                v.put("clock_offset", session.clockOffsetMillis);
                db.beginTransaction();
                try {
                    db.insertWithOnConflict("session", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                Log.d(TAG, "session saved dc=" + session.dcId);
                if (callback != null) callback.onSuccess(null);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
        }});
    }

    public void isLoggedIn(final Callback<Boolean> callback) {
        post(new Runnable() { public void run() {
            Cursor c = null;
            try {
                c = helper.getReadableDatabase().rawQuery("SELECT logged_in FROM login WHERE id=1 AND EXISTS (SELECT 1 FROM session WHERE id=1)", null);
                boolean loggedIn = c.moveToFirst() && c.getInt(0) != 0;
                Log.d(TAG, "login state=" + loggedIn);
                if (callback != null) callback.onSuccess(loggedIn);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
            finally { if (c != null) c.close(); }
        }});
    }

    public void setLoggedIn(final boolean loggedIn, final Callback<Void> callback) {
        post(new Runnable() { public void run() {
            try {
                ContentValues v = new ContentValues(); v.put("logged_in", loggedIn ? 1 : 0);
                helper.getWritableDatabase().update("login", v, "id=1", null);
                Log.d(TAG, "login state saved=" + loggedIn);
                if (callback != null) callback.onSuccess(null);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
        }});
    }

    public void loadMessages(final long peerKey, final int beforeId, final int limit,
                             final Callback<ArrayList<MessageItem>> callback) {
        if (peerKey == 0 || beforeId < 0 || limit < 1 || limit > 100)
            throw new IllegalArgumentException("message page");
        post(new Runnable() { public void run() {
            Cursor c = null;
            try {
                String where = beforeId == 0 ? "peer=?" : "peer=? AND message_id<?";
                String[] args = beforeId == 0
                        ? new String[] { Long.toString(peerKey) }
                        : new String[] { Long.toString(peerKey), Integer.toString(beforeId) };
                c = helper.getReadableDatabase().query("message_cache",
                        new String[] { "message_id", "date", "outgoing", "text" },
                        where, args, null, null, "message_id DESC", Integer.toString(limit));
                ArrayList<MessageItem> result = new ArrayList<MessageItem>(limit);
                while (c.moveToNext()) result.add(new MessageItem(
                        c.getInt(0), c.getInt(1), c.getInt(2) != 0, c.getString(3)));
                Collections.reverse(result);
                if (callback != null) callback.onSuccess(result);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
            finally { if (c != null) c.close(); }
        }});
    }

    public void saveMessages(final long peerKey, final ArrayList<MessageItem> messages,
                             final Callback<Void> callback) {
        if (peerKey == 0 || messages == null) throw new IllegalArgumentException("messages");
        post(new Runnable() { public void run() {
            try {
                SQLiteDatabase db = helper.getWritableDatabase(); db.beginTransaction();
                try {
                    for (MessageItem message : messages) {
                        ContentValues v = new ContentValues();
                        v.put("peer", peerKey); v.put("message_id", message.id);
                        v.put("date", message.date); v.put("outgoing", message.outgoing ? 1 : 0);
                        v.put("text", message.text);
                        db.insertWithOnConflict("message_cache", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                    }
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                if (callback != null) callback.onSuccess(null);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
        }});
    }

    public void saveIncomingMessage(final long peerKey, final MessageItem message,
                                    final Callback<Boolean> callback) {
        if (peerKey == 0 || message == null) throw new IllegalArgumentException("message");
        post(new Runnable() { public void run() {
            try {
                ContentValues v = new ContentValues();
                v.put("peer", peerKey); v.put("message_id", message.id);
                v.put("date", message.date); v.put("outgoing", message.outgoing ? 1 : 0);
                v.put("text", message.text);
                long row = helper.getWritableDatabase().insertWithOnConflict(
                        "message_cache", null, v, SQLiteDatabase.CONFLICT_IGNORE);
                if (callback != null) callback.onSuccess(Boolean.valueOf(row != -1));
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
        }});
    }

    public void loadPeerNotificationSettings(
            final Callback<HashMap<Long, PeerNotificationSettings>> callback) {
        post(new Runnable() { public void run() {
            Cursor c = null;
            try {
                c = helper.getReadableDatabase().query("peer_notification_settings",
                        new String[] { "peer", "muted", "mute_until", "sound", "vibration" },
                        null, null, null, null, null);
                HashMap<Long, PeerNotificationSettings> result =
                        new HashMap<Long, PeerNotificationSettings>(c.getCount() * 2 + 1);
                while (c.moveToNext()) {
                    PeerNotificationSettings settings = new PeerNotificationSettings(
                            c.getInt(1) != 0, c.getInt(2), c.isNull(3) ? null : c.getString(3),
                            c.getInt(4));
                    if (!settings.isDefault()) result.put(Long.valueOf(c.getLong(0)), settings);
                }
                Log.d(TAG, "peer notification settings loaded count=" + result.size());
                if (callback != null) callback.onSuccess(result);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
            finally { if (c != null) c.close(); }
        }});
    }

    public void savePeerNotificationSettings(final long peerKey,
            final PeerNotificationSettings settings, final Callback<Void> callback) {
        if (peerKey == 0 || settings == null) throw new IllegalArgumentException("peer settings");
        post(new Runnable() { public void run() {
            try {
                SQLiteDatabase db = helper.getWritableDatabase();
                if (settings.isDefault()) {
                    db.delete("peer_notification_settings", "peer=?",
                            new String[] { Long.toString(peerKey) });
                } else {
                    ContentValues v = new ContentValues();
                    v.put("peer", peerKey); v.put("muted", settings.muted ? 1 : 0);
                    v.put("mute_until", settings.muteUntil); v.put("sound", settings.sound);
                    v.put("vibration", settings.vibration);
                    db.insertWithOnConflict("peer_notification_settings", null, v,
                            SQLiteDatabase.CONFLICT_REPLACE);
                }
                if (callback != null) callback.onSuccess(null);
            } catch (Throwable e) { if (callback != null) callback.onError(e); }
        }});
    }

    public void clear(final Callback<Void> callback) {
        post(new Runnable() { public void run() {
            try {
                SQLiteDatabase db = helper.getWritableDatabase(); db.beginTransaction();
                try { db.delete("session", "id=1", null); db.delete("message_cache", null, null); db.delete("peer_notification_settings", null, null); db.execSQL("UPDATE login SET logged_in=0 WHERE id=1"); db.setTransactionSuccessful(); }
                finally { db.endTransaction(); }
                Log.d(TAG, "session cleared");
                if (callback != null) callback.onSuccess(null);
            }
            catch (Throwable e) { if (callback != null) callback.onError(e); }
        }});
    }

    public void close() {
        post(new Runnable() { public void run() { Log.d(TAG, "session store close"); helper.close(); closed = true; thread.quit(); }});
    }

    private void post(Runnable action) {
        if (closed) throw new IllegalStateException("SessionStore closed");
        handler.post(action);
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context) { super(context, "tggb.db", null, 6); }
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, auth_key BLOB NOT NULL, auth_key_id BLOB NOT NULL, dc_id INTEGER NOT NULL, server_salt BLOB, session_id BLOB, created_at INTEGER NOT NULL, version INTEGER NOT NULL, pts INTEGER NOT NULL DEFAULT 0, qts INTEGER NOT NULL DEFAULT 0, date INTEGER NOT NULL DEFAULT 0, seq INTEGER NOT NULL DEFAULT 0, clock_offset INTEGER NOT NULL DEFAULT 0)");
            createLogin(db);
            createMessageCache(db);
            createPeerNotificationSettings(db);
        }
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) { db.execSQL("ALTER TABLE session ADD COLUMN pts INTEGER NOT NULL DEFAULT 0"); db.execSQL("ALTER TABLE session ADD COLUMN qts INTEGER NOT NULL DEFAULT 0"); db.execSQL("ALTER TABLE session ADD COLUMN date INTEGER NOT NULL DEFAULT 0"); db.execSQL("ALTER TABLE session ADD COLUMN seq INTEGER NOT NULL DEFAULT 0"); }
            if (oldVersion < 3) createLogin(db);
            if (oldVersion < 4) db.execSQL("ALTER TABLE session ADD COLUMN clock_offset INTEGER NOT NULL DEFAULT 0");
            if (oldVersion < 5) createMessageCache(db);
            if (oldVersion < 6) createPeerNotificationSettings(db);
        }
        private static void createLogin(SQLiteDatabase db) { db.execSQL("CREATE TABLE login (id INTEGER PRIMARY KEY, logged_in INTEGER NOT NULL)"); db.execSQL("INSERT INTO login (id, logged_in) VALUES (1, 0)"); }
        private static void createMessageCache(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE message_cache (peer INTEGER NOT NULL, message_id INTEGER NOT NULL, date INTEGER NOT NULL, outgoing INTEGER NOT NULL, text TEXT NOT NULL, PRIMARY KEY(peer, message_id))");
        }
        private static void createPeerNotificationSettings(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE peer_notification_settings (peer INTEGER PRIMARY KEY, muted INTEGER NOT NULL DEFAULT 0, mute_until INTEGER NOT NULL DEFAULT 0, sound TEXT, vibration INTEGER NOT NULL DEFAULT 0)");
        }
    }
}
