package com.mx.gingergram.mtproto;

import com.mx.gingergram.DialogSummary;
import com.mx.gingergram.tl.TlReader;
import com.mx.gingergram.tl.TlWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

/** Extracts the small read-only view TGGB needs from a layer-223 dialogs result. */
public final class DialogsParser {
    private static final int DIALOGS = 0x15ba6c40;
    private static final int DIALOGS_SLICE = 0x71e094f3;
    private static final int DIALOG = 0xd58a08c6;
    private static final int MESSAGE = 0x3ae56482;
    private static final int MESSAGE_SERVICE = 0x7a800e0a;
    private static final int MESSAGE_MEDIA_PHOTO = 0x695150d7;
    private static final int MESSAGE_MEDIA_DOCUMENT = 0x52d8ccd9;
    private static final int MESSAGE_MEDIA_GEO = 0x56e0d474;
    private static final int MESSAGE_MEDIA_CONTACT = 0x70322949;
    private static final int MESSAGE_MEDIA_POLL = 0x4bd6e798;
    private static final int DOCUMENT = 0x8fd4c4d8;
    private static final int USER = 0x31774388;
    private static final int CHAT = 0x41cbf256;
    private static final int CHAT_FORBIDDEN = 0x6592a1a7;
    private static final int CHANNEL = 0x1c32b11c;
    private static final int CHANNEL_FORBIDDEN = 0x17d493d5;
    private static final int USER_PHOTO = 0x82d1f706;
    private static final int USER_PHOTO_EMPTY = 0x4f11bae1;
    private static final int CHAT_PHOTO = 0x1c6e1c11;
    private static final int CHAT_PHOTO_EMPTY = 0x37c1011c;
    private static final int PEER_USER = 0x59511722;
    private static final int PEER_CHAT = 0x36c6019a;
    private static final int PEER_CHANNEL = 0xa2a5371e;
    private static final int PEER_NOTIFY_SETTINGS = 0x99622c0c;
    private static final int BOOL_FALSE = 0xbc799737;
    private static final int BOOL_TRUE = 0x997275b5;
    private static final int FWD_HEADER = 0x4e4df4bb;
    private static final int REPLY_HEADER = 0x6917560b;
    private static final int MAX_ITEMS = 200;
    private static final int MAX_BODY = 4 * 1024 * 1024;
    private static final long ID_MASK = (1L << 61) - 1;

    private DialogsParser() { }

    public static ArrayList<DialogSummary> parse(byte[] body) throws IOException {
        return parse(body, -1);
    }

    public static ArrayList<DialogSummary> parse(byte[] body, int folderId) throws IOException {
        if (folderId != -1 && folderId != 0 && folderId != 1)
            throw new IllegalArgumentException("folderId");
        TlReader header = dialogsHeader(body);
        int count = header.getVectorCount();
        if (count > MAX_ITEMS) throw new IOException("Too many dialogs");

        ArrayList<RawDialog> dialogs = scanDialogs(body, header.position(), count, folderId);
        HashMap<Long, PeerInfo> peers = new HashMap<Long, PeerInfo>(dialogs.size() * 2 + 1);
        HashMap<Long, Preview> previews = new HashMap<Long, Preview>(dialogs.size() * 2 + 1);
        scanEntities(body, peers, previews);
        return buildSummaries(dialogs, peers, previews);
    }

    private static TlReader dialogsHeader(byte[] body) throws IOException {
        if (body == null || body.length < 12 || body.length > MAX_BODY) throw new IOException("Invalid dialogs result size");
        TlReader header = new TlReader(body);
        int constructor = header.getInt();
        if (constructor == DIALOGS_SLICE) header.getInt();
        else if (constructor != DIALOGS) throw new IOException("Unexpected dialogs result");
        return header;
    }

    private static ArrayList<RawDialog> scanDialogs(byte[] body, int start, int count, int folderId) throws IOException {
        ArrayList<RawDialog> dialogs = new ArrayList<RawDialog>(count);
        HashSet<Long> seen = new HashSet<Long>(count * 2 + 1);
        // ponytail: TL objects are not length-delimited; this read-only layer scanner avoids importing Telegram's full object graph.
        for (int offset = start; offset <= body.length - 16 && dialogs.size() < count; offset += 4) {
            if (intAt(body, offset) != DIALOG) continue;
            try {
                TlReader reader = new TlReader(body, offset, body.length - offset);
                reader.getInt();
                int flags = reader.getInt();
                if (folderId >= 0 && ((flags & (1 << 4)) != 0) != (folderId == 1)) continue;
                long key = peer(reader);
                int topMessage = reader.getInt();
                for (int i = 0; i < 5; i++) reader.getInt();
                int muteUntil = peerMuteUntil(reader);
                if (seen.add(Long.valueOf(key)))
                    dialogs.add(new RawDialog(key, topMessage, muteUntil));
            } catch (IOException ignored) { }
        }
        if (count != 0 && dialogs.isEmpty()) throw new IOException("No readable dialogs");
        return dialogs;
    }

    private static void scanEntities(byte[] body, HashMap<Long, PeerInfo> peers,
                                     HashMap<Long, Preview> previews) {
        for (int offset = 0; offset <= body.length - 4; offset += 4) {
            int id = intAt(body, offset);
            try {
                TlReader reader = new TlReader(body, offset, body.length - offset);
                if (id == USER) putUser(peers, reader);
                else if (id == CHAT || id == CHAT_FORBIDDEN || id == CHANNEL || id == CHANNEL_FORBIDDEN)
                    putChat(peers, reader, id);
                else if (id == MESSAGE) putRegularMessage(previews, reader);
                else if (id == MESSAGE_SERVICE) putServiceMessage(previews, reader);
            } catch (IOException ignored) { }
        }
    }

    private static ArrayList<DialogSummary> buildSummaries(ArrayList<RawDialog> dialogs,
                                                            HashMap<Long, PeerInfo> peers,
                                                            HashMap<Long, Preview> previews) {
        ArrayList<DialogSummary> result = new ArrayList<DialogSummary>(dialogs.size());
        for (RawDialog dialog : dialogs) {
            Preview preview = previews.get(Long.valueOf(dialog.key));
            String text = "";
            if (preview != null && preview.messageId == dialog.topMessage) text = preview.text;

            PeerInfo peer = peers.get(Long.valueOf(dialog.key));
            String title = fallbackTitle(dialog.key);
            long avatarKey = 0;
            byte[] strippedThumb = null;
            long accessHash = 0;
            int photoDcId = 0;
            if (peer != null) {
                if (peer.title.length() != 0) title = peer.title;
                avatarKey = peer.avatarKey;
                strippedThumb = peer.strippedThumb;
                accessHash = peer.accessHash;
                photoDcId = peer.photoDcId;
            }
            result.add(new DialogSummary(dialog.key, title, text, avatarKey, strippedThumb,
                    accessHash, photoDcId, dialog.muteUntil));
        }
        return result;
    }

    private static void putUser(HashMap<Long, PeerInfo> peers, TlReader reader) throws IOException {
        reader.getInt();
        int flags = reader.getInt(); reader.getInt();
        long key = key(1, reader.getLong());
        long accessHash = (flags & 1) != 0 ? reader.getLong() : 0;
        String first = (flags & 2) != 0 ? reader.getStringPrefix(160) : "";
        String last = (flags & 4) != 0 ? reader.getStringPrefix(160) : "";
        if ((flags & 8) != 0) reader.skipBytes();
        if ((flags & 16) != 0) reader.skipBytes();
        String title = first.length() == 0 ? last : last.length() == 0 ? first : first + " " + last;
        Photo photo = (flags & 32) == 0 ? Photo.NONE : photo(reader);
        peers.put(Long.valueOf(key), new PeerInfo(title, photo.id, photo.bytes,
                accessHash, photo.dcId));
    }

    private static void putChat(HashMap<Long, PeerInfo> peers, TlReader reader, int constructor) throws IOException {
        reader.getInt();
        int type;
        long id;
        long accessHash = 0;
        int flags = 0;
        if (constructor == CHAT_FORBIDDEN) { type = 2; id = reader.getLong(); }
        else {
            flags = reader.getInt();
            if (constructor == CHANNEL) {
                reader.getInt();
                id = reader.getLong();
                if ((flags & (1 << 13)) != 0) accessHash = reader.getLong();
                type = 3;
            } else if (constructor == CHANNEL_FORBIDDEN) {
                id = reader.getLong(); accessHash = reader.getLong(); type = 3;
            } else { id = reader.getLong(); type = 2; }
        }
        String title = reader.getStringPrefix(160);
        Photo photo = Photo.NONE;
        if (constructor == CHAT) photo = photo(reader);
        else if (constructor == CHANNEL) {
            if ((flags & (1 << 6)) != 0) reader.skipBytes();
            photo = photo(reader);
        }
        peers.put(Long.valueOf(key(type, id)), new PeerInfo(title, photo.id, photo.bytes,
                accessHash, photo.dcId));
    }

    private static Photo photo(TlReader reader) throws IOException {
        int constructor = reader.getInt();
        if (constructor == USER_PHOTO_EMPTY || constructor == CHAT_PHOTO_EMPTY) return Photo.NONE;
        if (constructor != USER_PHOTO && constructor != CHAT_PHOTO) throw new IOException("Unsupported peer photo");
        int flags = reader.getInt();
        long id = reader.getLong();
        byte[] bytes = (flags & 2) == 0 ? null : reader.getBytes(2048);
        int dcId = reader.getInt();
        return new Photo(id, bytes, dcId);
    }

    private static void putRegularMessage(HashMap<Long, Preview> previews, TlReader reader) throws IOException {
        reader.getInt();
        int flags = reader.getInt();
        int flags2 = reader.getInt();
        int messageId = reader.getInt();
        if ((flags & (1 << 8)) != 0) peer(reader);
        if ((flags & (1 << 29)) != 0) reader.getInt();
        if ((flags2 & (1 << 12)) != 0) reader.skipBytes();
        long key = peer(reader);
        if ((flags & (1 << 28)) != 0) peer(reader);
        if ((flags & (1 << 2)) != 0) skipFwdHeader(reader);
        if ((flags & (1 << 11)) != 0) reader.getLong();
        if ((flags2 & 1) != 0) reader.getLong();
        if ((flags2 & (1 << 19)) != 0) peer(reader);
        if ((flags & (1 << 3)) != 0) skipReplyHeader(reader);
        reader.getInt();
        String text = reader.getStringPrefix(160);
        if (text.length() == 0 && (flags & (1 << 9)) != 0) text = mediaLabel(reader);
        previews.put(Long.valueOf(key), new Preview(messageId, text));
    }

    private static void putServiceMessage(HashMap<Long, Preview> previews, TlReader reader) throws IOException {
        reader.getInt();
        int flags = reader.getInt();
        int messageId = reader.getInt();
        if ((flags & (1 << 8)) != 0) peer(reader);
        long key = peer(reader);
        if ((flags & (1 << 28)) != 0) peer(reader);
        if ((flags & (1 << 3)) != 0) skipReplyHeader(reader);
        reader.getInt();
        previews.put(Long.valueOf(key), new Preview(messageId, "Service message"));
    }

    static String mediaLabel(TlReader reader) throws IOException {
        int constructor = reader.getInt();
        if (constructor == MESSAGE_MEDIA_PHOTO) return "Photo";
        if (constructor == MESSAGE_MEDIA_GEO) return "Location";
        if (constructor == MESSAGE_MEDIA_CONTACT) return "Contact";
        if (constructor == MESSAGE_MEDIA_POLL) return "Poll";
        if (constructor != MESSAGE_MEDIA_DOCUMENT) return "Media";
        int flags = reader.getInt();
        if ((flags & (1 << 8)) != 0) return "Voice message";
        if ((flags & (1 << 7)) != 0) return "Video message";
        if ((flags & (1 << 3)) != 0) return "Sticker";
        if ((flags & (1 << 6)) != 0) return "Video";
        if ((flags & 1) == 0) return "File";
        return documentLabel(reader);
    }

    private static String documentLabel(TlReader reader) throws IOException {
        if (reader.getInt() != DOCUMENT) return "File";
        reader.getInt();
        reader.getLong();
        reader.getLong();
        reader.skipBytes();
        reader.getInt();
        String mime = reader.getStringPrefix(96);
        // ponytail: MIME avoids parsing the Document attribute graph; add attributes only if a real file is mislabeled.
        if ("image/webp".equals(mime) || "video/webm".equals(mime)
                || "application/x-tgsticker".equals(mime)) return "Sticker";
        if ("image/gif".equals(mime)) return "GIF";
        if (mime.startsWith("audio/")) return "Audio";
        if (mime.startsWith("video/")) return "Video";
        if (mime.startsWith("image/")) return "Image";
        return "File";
    }

    static void skipFwdHeader(TlReader reader) throws IOException {
        if (reader.getInt() != FWD_HEADER) throw new IOException("Unsupported forward header");
        int flags = reader.getInt();
        if ((flags & 1) != 0) peer(reader);
        if ((flags & (1 << 5)) != 0) reader.skipBytes();
        reader.getInt();
        if ((flags & (1 << 2)) != 0) reader.getInt();
        if ((flags & (1 << 3)) != 0) reader.skipBytes();
        if ((flags & (1 << 4)) != 0) { peer(reader); reader.getInt(); }
        if ((flags & (1 << 8)) != 0) peer(reader);
        if ((flags & (1 << 9)) != 0) reader.skipBytes();
        if ((flags & (1 << 10)) != 0) reader.getInt();
        if ((flags & (1 << 6)) != 0) reader.skipBytes();
    }

    static void skipReplyHeader(TlReader reader) throws IOException {
        if (reader.getInt() != REPLY_HEADER) throw new IOException("Unsupported reply header");
        int flags = reader.getInt();
        if ((flags & (1 << 4)) != 0) reader.getInt();
        if ((flags & 1) != 0) peer(reader);
        if ((flags & (1 << 5)) != 0) skipFwdHeader(reader);
        if ((flags & ((1 << 7) | (1 << 8))) != 0) throw new IOException("Unsupported rich reply");
        if ((flags & (1 << 1)) != 0) reader.getInt();
        if ((flags & (1 << 6)) != 0) reader.skipBytes();
        if ((flags & (1 << 10)) != 0) reader.getInt();
        if ((flags & (1 << 11)) != 0) reader.getInt();
    }

    static long peer(TlReader reader) throws IOException {
        int constructor = reader.getInt();
        if (constructor == PEER_USER) return key(1, reader.getLong());
        if (constructor == PEER_CHAT) return key(2, reader.getLong());
        if (constructor == PEER_CHANNEL) return key(3, reader.getLong());
        throw new IOException("Unsupported peer");
    }

    static int peerMuteUntil(TlReader reader) throws IOException {
        if (reader.getInt() != PEER_NOTIFY_SETTINGS)
            throw new IOException("Unsupported peer notification settings");
        int flags = reader.getInt();
        if ((flags & 1) != 0) bool(reader);
        if ((flags & 2) != 0) bool(reader);
        int muteUntil = (flags & 4) != 0 ? reader.getInt() : 0;
        return muteUntil < 0 ? 0 : muteUntil;
    }

    private static boolean bool(TlReader reader) throws IOException {
        int constructor = reader.getInt();
        if (constructor == BOOL_TRUE) return true;
        if (constructor == BOOL_FALSE) return false;
        throw new IOException("Unsupported Bool");
    }

    private static long key(int type, long id) throws IOException {
        if (id <= 0 || id > ID_MASK) throw new IOException("Invalid peer id");
        return ((long) type << 61) | id;
    }

    private static int intAt(byte[] body, int offset) {
        return (body[offset] & 255) | ((body[offset + 1] & 255) << 8)
                | ((body[offset + 2] & 255) << 16) | (body[offset + 3] << 24);
    }

    private static String fallbackTitle(long key) {
        int type = (int) (key >>> 61);
        return (type == 1 ? "User " : type == 2 ? "Chat " : "Channel ") + (key & ID_MASK);
    }

    public static void main(String[] ignored) throws Exception {
        byte[] thumb = new byte[] { 1, 2, 3, 4 };
        TlWriter body = new TlWriter(192).putInt(DIALOGS).putVectorCount(1)
                .putInt(DIALOG).putInt(0).putInt(PEER_USER).putLong(42).putInt(7)
                .putInt(0).putInt(0).putInt(0).putInt(0).putInt(0)
                .putInt(PEER_NOTIFY_SETTINGS).putInt(4).putInt(999)
                .putVectorCount(1).putInt(MESSAGE).putInt(0).putInt(0).putInt(7)
                .putInt(PEER_USER).putLong(42).putInt(1).putString("hello")
                .putVectorCount(0).putVectorCount(1).putInt(USER).putInt(39).putInt(0)
                .putLong(42).putLong(123).putString("Ada").putString("Lovelace").putInt(USER_PHOTO)
                .putInt(2).putLong(99).putBytes(thumb).putInt(4);
        ArrayList<DialogSummary> parsed = parse(body.bytes());
        assert parsed.size() == 1;
        assert "Ada Lovelace".equals(parsed.get(0).title);
        assert "hello".equals(parsed.get(0).preview);
        assert parsed.get(0).avatarKey == 99 && parsed.get(0).strippedThumb.length == 4;
        assert parsed.get(0).peerAccessHash == 123 && parsed.get(0).photoDcId == 4;
        assert parsed.get(0).muteUntil == 999;
        Photo noInline = photo(new TlReader(new TlWriter(24).putInt(USER_PHOTO)
                .putInt(0).putLong(100).putInt(2).bytes()));
        assert noInline.id == 100 && noInline.bytes == null && noInline.dcId == 2;
        assert "Photo".equals(mediaLabel(new TlReader(
                new TlWriter(8).putInt(MESSAGE_MEDIA_PHOTO).putInt(0).bytes())));
        assert "Voice message".equals(mediaLabel(new TlReader(
                new TlWriter(8).putInt(MESSAGE_MEDIA_DOCUMENT).putInt(1 << 8).bytes())));
        assert "Sticker".equals(mediaLabel(new TlReader(new TlWriter(64)
                .putInt(MESSAGE_MEDIA_DOCUMENT).putInt(1).putInt(DOCUMENT).putInt(0)
                .putLong(1).putLong(2).putBytes(new byte[0]).putInt(0)
                .putString("image/webp").bytes())));
        HashMap<Long, Preview> service = new HashMap<Long, Preview>();
        putServiceMessage(service, new TlReader(new TlWriter(32).putInt(MESSAGE_SERVICE)
                .putInt(0).putInt(8).putInt(PEER_USER).putLong(42).putInt(1).bytes()));
        assert "Service message".equals(service.get(Long.valueOf(key(1, 42))).text);
    }

    private static final class RawDialog {
        final long key; final int topMessage; final int muteUntil;
        RawDialog(long key, int topMessage, int muteUntil) {
            this.key = key; this.topMessage = topMessage; this.muteUntil = muteUntil;
        }
    }

    private static final class Preview {
        final int messageId; final String text;
        Preview(int messageId, String text) { this.messageId = messageId; this.text = text; }
    }

    private static final class PeerInfo {
        final String title; final long avatarKey; final byte[] strippedThumb;
        final long accessHash; final int photoDcId;
        PeerInfo(String title, long avatarKey, byte[] strippedThumb,
                 long accessHash, int photoDcId) {
            this.title = title; this.avatarKey = avatarKey; this.strippedThumb = strippedThumb;
            this.accessHash = accessHash; this.photoDcId = photoDcId;
        }
    }

    private static final class Photo {
        static final Photo NONE = new Photo(0, null, 0);
        final long id; final byte[] bytes; final int dcId;
        Photo(long id, byte[] bytes, int dcId) { this.id = id; this.bytes = bytes; this.dcId = dcId; }
    }
}
