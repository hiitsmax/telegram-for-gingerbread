package com.mx.gingergram.mtproto;

import com.mx.gingergram.MessageItem;
import com.mx.gingergram.tl.TlReader;
import com.mx.gingergram.tl.TlWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;

/** Extracts incoming messages from bounded layer-223 update containers. */
public final class UpdatesParser {
    private static final int SHORT_USER = 0x313bc7f8;
    private static final int SHORT_CHAT = 0x4d6deea5;
    private static final int MESSAGE = 0x3ae56482;
    private static final int MESSAGE_SERVICE = 0x7a800e0a;
    private static final int UPDATE_FOLDER_PEERS = 0x19360dc0;
    private static final int FOLDER_PEER = 0xe9baa668;
    private static final int UPDATE_NOTIFY_SETTINGS = 0xbec268ef;
    private static final int NOTIFY_PEER = 0x9fd40bd8;
    private static final int MAX_BODY = 4 * 1024 * 1024;

    private UpdatesParser() { }

    public static ArrayList<Update> parse(byte[] body) throws IOException {
        if (body == null || body.length < 4 || body.length > MAX_BODY)
            throw new IOException("Invalid update size");
        HashMap<String, Update> found = new HashMap<String, Update>();
        int root = intAt(body, 0);
        if (root == SHORT_USER || root == SHORT_CHAT) {
            Update update = shortMessage(new TlReader(body), root);
            if (update != null) found.put(key(update), update);
        }
        // ponytail: TL update objects are not length-delimited; bounded constructor scan avoids a second full schema parser.
        for (int offset = 0; offset <= body.length - 20; offset += 4) {
            int constructor = intAt(body, offset);
            if (constructor != MESSAGE && constructor != MESSAGE_SERVICE) continue;
            try {
                HistoryParser.ParsedMessage parsed = constructor == MESSAGE
                        ? HistoryParser.regular(new TlReader(body, offset, body.length - offset))
                        : HistoryParser.service(new TlReader(body, offset, body.length - offset));
                if (parsed != null && !parsed.item.outgoing) {
                    Update update = new Update(parsed.peerKey, parsed.item);
                    found.put(key(update), update);
                }
            } catch (IOException ignored) { }
        }
        return new ArrayList<Update>(found.values());
    }

    public static ArrayList<FolderUpdate> parseFolders(byte[] body) throws IOException {
        if (body == null || body.length < 4 || body.length > MAX_BODY)
            throw new IOException("Invalid update size");
        ArrayList<FolderUpdate> result = new ArrayList<FolderUpdate>();
        for (int offset = 0; offset <= body.length - 24; offset += 4) {
            if (intAt(body, offset) != UPDATE_FOLDER_PEERS) continue;
            try {
                TlReader reader = new TlReader(body, offset, body.length - offset);
                reader.getInt();
                int count = reader.getVectorCount();
                if (count > 512) throw new IOException("Too many folder peers");
                for (int i = 0; i < count; i++) {
                    if (reader.getInt() != FOLDER_PEER) throw new IOException("Folder peer");
                    result.add(new FolderUpdate(DialogsParser.peer(reader), reader.getInt()));
                }
                reader.getInt(); reader.getInt();
                return result;
            } catch (IOException ignored) { result.clear(); }
        }
        return result;
    }

    public static ArrayList<NotificationUpdate> parseNotificationSettings(byte[] body)
            throws IOException {
        if (body == null || body.length < 4 || body.length > MAX_BODY)
            throw new IOException("Invalid update size");
        HashMap<Long, NotificationUpdate> found = new HashMap<Long, NotificationUpdate>();
        for (int offset = 0; offset <= body.length - 24; offset += 4) {
            if (intAt(body, offset) != UPDATE_NOTIFY_SETTINGS) continue;
            try {
                TlReader reader = new TlReader(body, offset, body.length - offset);
                reader.getInt();
                if (reader.getInt() != NOTIFY_PEER) continue;
                long peerKey = DialogsParser.peer(reader);
                NotificationUpdate update = new NotificationUpdate(peerKey,
                        DialogsParser.peerMuteUntil(reader));
                found.put(Long.valueOf(peerKey), update);
            } catch (IOException ignored) { }
        }
        return new ArrayList<NotificationUpdate>(found.values());
    }

    private static Update shortMessage(TlReader reader, int constructor) throws IOException {
        reader.getInt();
        int flags = reader.getInt();
        int id = reader.getInt();
        long peerKey;
        if (constructor == SHORT_USER) peerKey = (1L << 61) | reader.getLong();
        else { reader.getLong(); peerKey = (2L << 61) | reader.getLong(); }
        String text = reader.getStringPrefix(4096);
        reader.getInt(); reader.getInt();
        int date = reader.getInt();
        if (id <= 0 || (flags & 2) != 0) return null;
        return new Update(peerKey, new MessageItem(id, date, false,
                text.length() == 0 ? "Messaggio" : text));
    }

    private static String key(Update update) { return update.peerKey + ":" + update.item.id; }

    private static int intAt(byte[] body, int offset) {
        return (body[offset] & 255) | ((body[offset + 1] & 255) << 8)
                | ((body[offset + 2] & 255) << 16) | (body[offset + 3] << 24);
    }

    public static void main(String[] ignored) throws Exception {
        byte[] body = new TlWriter(64).putInt(SHORT_USER).putInt(0).putInt(7)
                .putLong(42).putString("ciao").putInt(10).putInt(1).putInt(123).bytes();
        ArrayList<Update> updates = parse(body);
        assert updates.size() == 1;
        assert updates.get(0).peerKey == ((1L << 61) | 42);
        assert "ciao".equals(updates.get(0).item.text);
        byte[] folder = new TlWriter(48).putInt(UPDATE_FOLDER_PEERS).putVectorCount(1)
                .putInt(FOLDER_PEER).putInt(0x59511722).putLong(42).putInt(1)
                .putInt(10).putInt(1).bytes();
        ArrayList<FolderUpdate> folders = parseFolders(folder);
        assert folders.size() == 1 && folders.get(0).folderId == 1;
        byte[] notify = new TlWriter(40).putInt(UPDATE_NOTIFY_SETTINGS).putInt(NOTIFY_PEER)
                .putInt(0x59511722).putLong(42).putInt(0x99622c0c).putInt(4)
                .putInt(999).bytes();
        ArrayList<NotificationUpdate> notificationUpdates = parseNotificationSettings(notify);
        assert notificationUpdates.size() == 1;
        assert notificationUpdates.get(0).peerKey == ((1L << 61) | 42);
        assert notificationUpdates.get(0).muteUntil == 999;
    }

    public static final class Update {
        public final long peerKey;
        public final MessageItem item;
        Update(long peerKey, MessageItem item) { this.peerKey = peerKey; this.item = item; }
    }

    public static final class FolderUpdate {
        public final long peerKey;
        public final int folderId;
        FolderUpdate(long peerKey, int folderId) { this.peerKey = peerKey; this.folderId = folderId; }
    }

    public static final class NotificationUpdate {
        public final long peerKey;
        public final int muteUntil;
        NotificationUpdate(long peerKey, int muteUntil) {
            this.peerKey = peerKey; this.muteUntil = muteUntil;
        }
    }
}
