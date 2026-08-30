package com.mx.gingergram.mtproto;

import com.mx.gingergram.tl.TlReader;
import com.mx.gingergram.tl.TlWriter;
import java.io.IOException;

public final class MtProtoRequests {
    private static final int INVOKE_WITH_LAYER = 0xda9b0d0d;
    private static final int INIT_CONNECTION = 0xc1cd5ea9;
    private static final int AUTH_SEND_CODE = 0xa677244f;
    private static final int AUTH_SIGN_IN = 0x8d52a951;
    private static final int CODE_SETTINGS = 0xad253d78;
    private static final int AUTH_SENT_CODE = 0x5e002502;
    private static final int AUTH_SENT_CODE_SUCCESS = 0x2390fe44;
    private static final int AUTH_SENT_CODE_PAYMENT_REQUIRED = 0xe0955a3c;
    private static final int AUTH_AUTHORIZATION = 0x2ea2c0d4;
    private static final int MSGS_ACK = 0x62d6b459;
    private static final int MESSAGES_GET_DIALOGS = 0xa0f4cb4f;
    private static final int INPUT_PEER_EMPTY = 0x7f3b18ea;
    private static final int UPDATES_GET_DIFFERENCE = 0x0a041495;
    private static final int UPLOAD_GET_FILE = 0xbe5335be;
    private static final int UPLOAD_FILE = 0x096a18d5;
    private static final int INPUT_PEER_PHOTO_FILE_LOCATION = 0x37257e99;
    private static final int INPUT_PEER_USER = 0xdde8a54c;
    private static final int INPUT_PEER_CHAT = 0x35a95cb9;
    private static final int INPUT_PEER_CHANNEL = 0x27bcbbfc;
    private static final int AUTH_EXPORT_AUTHORIZATION = 0xe5bfffcd;
    private static final int AUTH_EXPORTED_AUTHORIZATION = 0xb434e2b8;
    private static final int AUTH_IMPORT_AUTHORIZATION = 0xa57a7dad;
    private static final int MESSAGES_GET_HISTORY = 0x4423e6c5;
    private static final int MESSAGES_SEND_MESSAGE = 0x545cd15a;
    private static final int FOLDERS_EDIT_PEER_FOLDERS = 0x6847d0ab;
    private static final int INPUT_FOLDER_PEER = 0xfbd2c296;
    private static final int ACCOUNT_UPDATE_NOTIFY_SETTINGS = 0x84be5b93;
    private static final int INPUT_NOTIFY_PEER = 0xb8bc5b0c;
    private static final int INPUT_PEER_NOTIFY_SETTINGS = 0xcacb6ae2;
    private static final int BOOL_TRUE = 0x997275b5;
    private static final long PEER_ID_MASK = (1L << 61) - 1;
    public static final int PROFILE_PHOTO_LIMIT = 128 * 1024;

    private MtProtoRequests() { }

    public static TlRequest initConnection(int layer, int apiId, String deviceModel,
                                           String systemVersion, String appVersion,
                                           String systemLanguage, String language, TlRequest query) {
        final byte[] body = new TlWriter(128).putInt(INVOKE_WITH_LAYER).putInt(layer)
                .putInt(INIT_CONNECTION).putInt(0).putInt(apiId).putString(deviceModel)
                .putString(systemVersion).putString(appVersion).putString(systemLanguage)
                .putString("").putString(language).putRaw(query.encode()).bytes();
        return new RawRequest(body);
    }

    public static TlRequest authSendCode(String phone, int apiId, String apiHash) {
        return new RawRequest(new TlWriter(96).putInt(AUTH_SEND_CODE).putString(phone).putInt(apiId)
                .putString(apiHash).putInt(CODE_SETTINGS).putInt(0).bytes());
    }

    public static TlRequest authSignIn(String phone, String phoneCodeHash, String code) {
        return new RawRequest(new TlWriter(96).putInt(AUTH_SIGN_IN).putInt(1).putString(phone)
                .putString(phoneCodeHash).putString(code).bytes());
    }

    /** Returns null when Telegram reports that this key is already authorized. */
    public static String phoneCodeHash(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        int constructor = reader.getInt();
        if (constructor == AUTH_SENT_CODE_SUCCESS) return null;
        if (constructor == AUTH_SENT_CODE_PAYMENT_REQUIRED) throw new IOException("SMS payment required");
        if (constructor != AUTH_SENT_CODE) throw new IOException("Unexpected auth.sendCode response");
        reader.getInt();
        skipSentCodeType(reader);
        return reader.getString();
    }

    public static boolean isAuthorization(byte[] body) throws IOException {
        return new TlReader(body).getInt() == AUTH_AUTHORIZATION;
    }

    private static void skipSentCodeType(TlReader reader) throws IOException {
        int constructor = reader.getInt();
        if (constructor == 0x3dbb5986 || constructor == 0xc000bba2 || constructor == 0x5353e5a7) { reader.getInt(); return; }
        if (constructor == 0xab03c6d9) { reader.getString(); return; }
        if (constructor == 0x82006484 || constructor == 0xd9565c39) { reader.getString(); reader.getInt(); return; }
        if (constructor == 0xa5491dea) { reader.getInt(); return; }
        if (constructor == 0xf450f59b) {
            int flags = reader.getInt(); reader.getString(); reader.getInt();
            if ((flags & 8) != 0) reader.getInt(); if ((flags & 16) != 0) reader.getInt(); return;
        }
        if (constructor == 0x009fd736) {
            int flags = reader.getInt();
            if ((flags & 1) != 0) reader.getBytes();
            if ((flags & 4) != 0) { reader.getLong(); reader.getBytes(); }
            if ((flags & 2) != 0) { reader.getString(); reader.getInt(); }
            reader.getInt(); return;
        }
        if (constructor == 0xa416ac81 || constructor == 0xb37794af) { if ((reader.getInt() & 1) != 0) reader.getString(); return; }
        throw new IOException("Unsupported confirmation code type");
    }

    public static TlRequest msgsAck(long messageId) {
        return new RawRequest(new TlWriter(20).putInt(MSGS_ACK).putVectorCount(1).putLong(messageId).bytes());
    }

    public static TlRequest messagesGetDialogs(int limit) {
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("limit");
        return new RawRequest(new TlWriter(32).putInt(MESSAGES_GET_DIALOGS).putInt(0)
                .putInt(0).putInt(0).putInt(INPUT_PEER_EMPTY).putInt(limit).putLong(0).bytes());
    }

    public static TlRequest messagesGetDialogs(int folderId, int limit) {
        if (folderId != 0 && folderId != 1) throw new IllegalArgumentException("folderId");
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("limit");
        return new RawRequest(new TlWriter(36).putInt(MESSAGES_GET_DIALOGS).putInt(2).putInt(folderId)
                .putInt(0).putInt(0).putInt(INPUT_PEER_EMPTY).putInt(limit).putLong(0).bytes());
    }

    public static TlRequest updatesGetDifference(UpdateState state) {
        return new RawRequest(new TlWriter(24).putInt(UPDATES_GET_DIFFERENCE).putInt(state.pts).putInt(state.date).putInt(state.qts).bytes());
    }

    public static TlRequest messagesGetHistory(long peerKey, long accessHash, int offsetId, int limit) {
        if (offsetId < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("history page");
        TlWriter body = new TlWriter(64).putInt(MESSAGES_GET_HISTORY);
        putInputPeer(body, peerKey, accessHash);
        return new RawRequest(body.putInt(offsetId).putInt(0).putInt(0).putInt(limit)
                .putInt(0).putInt(0).putLong(0).bytes());
    }

    public static TlRequest messagesSendMessage(long peerKey, long accessHash,
                                                 String message, long randomId) {
        if (message == null || message.trim().length() == 0 || message.length() > 4096)
            throw new IllegalArgumentException("message");
        TlWriter body = new TlWriter(32 + message.length() * 3).putInt(MESSAGES_SEND_MESSAGE).putInt(0);
        putInputPeer(body, peerKey, accessHash);
        return new RawRequest(body.putString(message).putLong(randomId).bytes());
    }

    public static TlRequest foldersEditPeerFolders(long peerKey, long accessHash, int folderId) {
        if (folderId != 0 && folderId != 1) throw new IllegalArgumentException("folderId");
        TlWriter body = new TlWriter(48).putInt(FOLDERS_EDIT_PEER_FOLDERS).putVectorCount(1)
                .putInt(INPUT_FOLDER_PEER);
        putInputPeer(body, peerKey, accessHash);
        return new RawRequest(body.putInt(folderId).bytes());
    }

    public static TlRequest accountUpdateNotifySettings(long peerKey, long accessHash,
                                                         int muteUntil) {
        if (muteUntil < 0) throw new IllegalArgumentException("muteUntil");
        TlWriter body = new TlWriter(48).putInt(ACCOUNT_UPDATE_NOTIFY_SETTINGS)
                .putInt(INPUT_NOTIFY_PEER);
        putInputPeer(body, peerKey, accessHash);
        return new RawRequest(body.putInt(INPUT_PEER_NOTIFY_SETTINGS).putInt(1 << 2)
                .putInt(muteUntil).bytes());
    }

    public static boolean isTrue(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        return reader.getInt() == BOOL_TRUE && reader.remaining() == 0;
    }

    public static TlRequest profilePhoto(long peerKey, long accessHash, long photoId) {
        if (photoId == 0) throw new IllegalArgumentException("photo reference");
        TlWriter location = new TlWriter(40).putInt(INPUT_PEER_PHOTO_FILE_LOCATION).putInt(0);
        putInputPeer(location, peerKey, accessHash);
        location.putLong(photoId);

        return new RawRequest(new TlWriter(64).putInt(UPLOAD_GET_FILE).putInt(0)
                .putRaw(location.bytes()).putLong(0).putInt(PROFILE_PHOTO_LIMIT).bytes());
    }

    public static byte[] profilePhotoBytes(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        if (reader.getInt() != UPLOAD_FILE) throw new IOException("Unsupported upload file");
        reader.getInt();
        reader.getInt();
        byte[] bytes = reader.getBytes(PROFILE_PHOTO_LIMIT);
        if (bytes.length == 0 || reader.remaining() != 0) throw new IOException("Invalid profile photo");
        return bytes;
    }

    public static TlRequest authExportAuthorization(int dcId) {
        if (dcId < 1 || dcId > 5) throw new IllegalArgumentException("dcId");
        return new RawRequest(new TlWriter(8).putInt(AUTH_EXPORT_AUTHORIZATION).putInt(dcId).bytes());
    }

    public static ExportedAuthorization exportedAuthorization(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        if (reader.getInt() != AUTH_EXPORTED_AUTHORIZATION)
            throw new IOException("Unexpected exported authorization");
        long id = reader.getLong();
        byte[] bytes = reader.getBytes(4096);
        if (id == 0 || bytes.length == 0 || reader.remaining() != 0)
            throw new IOException("Invalid exported authorization");
        return new ExportedAuthorization(id, bytes);
    }

    public static TlRequest authImportAuthorization(long id, byte[] bytes) {
        if (id == 0 || bytes == null || bytes.length == 0 || bytes.length > 4096)
            throw new IllegalArgumentException("authorization");
        return new RawRequest(new TlWriter(16 + bytes.length).putInt(AUTH_IMPORT_AUTHORIZATION)
                .putLong(id).putBytes(bytes).bytes());
    }

    public static int fileMigrateDc(Throwable error) {
        if (!(error instanceof RpcResult.RpcException)) return 0;
        String message = error.getMessage();
        String prefix = "FILE_MIGRATE_";
        if (message == null || !message.startsWith(prefix)) return 0;
        try {
            int dc = Integer.parseInt(message.substring(prefix.length()));
            return dc >= 1 && dc <= 5 ? dc : 0;
        } catch (NumberFormatException ignored) { return 0; }
    }

    private static void putInputPeer(TlWriter writer, long peerKey, long accessHash) {
        int type = (int) (peerKey >>> 61);
        long id = peerKey & PEER_ID_MASK;
        if (id == 0) throw new IllegalArgumentException("peer");
        if ((type == 1 || type == 3) && accessHash == 0)
            throw new IllegalArgumentException("access hash");
        if (type == 1) writer.putInt(INPUT_PEER_USER).putLong(id).putLong(accessHash);
        else if (type == 2) writer.putInt(INPUT_PEER_CHAT).putLong(id);
        else if (type == 3) writer.putInt(INPUT_PEER_CHANNEL).putLong(id).putLong(accessHash);
        else throw new IllegalArgumentException("peer type");
    }

    public static void main(String[] ignored) throws Exception {
        TlReader history = new TlReader(messagesGetHistory((1L << 61) | 42, 7, 9, 40).encode());
        assert history.getInt() == MESSAGES_GET_HISTORY && history.getInt() == INPUT_PEER_USER;
        assert history.getLong() == 42 && history.getLong() == 7 && history.getInt() == 9;
        assert history.getInt() == 0 && history.getInt() == 0 && history.getInt() == 40;
        assert history.getInt() == 0 && history.getInt() == 0 && history.getLong() == 0;
        TlReader send = new TlReader(messagesSendMessage((2L << 61) | 8, 0, "ciao", 11).encode());
        assert send.getInt() == MESSAGES_SEND_MESSAGE && send.getInt() == 0;
        assert send.getInt() == INPUT_PEER_CHAT && send.getLong() == 8;
        assert "ciao".equals(send.getString()) && send.getLong() == 11;

        TlReader folder = new TlReader(foldersEditPeerFolders((2L << 61) | 8, 0, 1).encode());
        assert folder.getInt() == FOLDERS_EDIT_PEER_FOLDERS;
        assert folder.getVectorCount() == 1 && folder.getInt() == INPUT_FOLDER_PEER;
        assert folder.getInt() == INPUT_PEER_CHAT && folder.getLong() == 8;
        assert folder.getInt() == 1 && folder.remaining() == 0;

        TlReader mute = new TlReader(accountUpdateNotifySettings(
                (1L << 61) | 42, 7, Integer.MAX_VALUE).encode());
        assert mute.getInt() == ACCOUNT_UPDATE_NOTIFY_SETTINGS && mute.getInt() == INPUT_NOTIFY_PEER;
        assert mute.getInt() == INPUT_PEER_USER && mute.getLong() == 42 && mute.getLong() == 7;
        assert mute.getInt() == INPUT_PEER_NOTIFY_SETTINGS && mute.getInt() == 4;
        assert mute.getInt() == Integer.MAX_VALUE && mute.remaining() == 0;
        assert isTrue(new TlWriter(4).putInt(BOOL_TRUE).bytes());

        TlReader request = new TlReader(profilePhoto((1L << 61) | 42, 7, 9).encode());
        assert request.getInt() == UPLOAD_GET_FILE && request.getInt() == 0;
        assert request.getInt() == INPUT_PEER_PHOTO_FILE_LOCATION && request.getInt() == 0;
        assert request.getInt() == INPUT_PEER_USER && request.getLong() == 42;
        assert request.getLong() == 7 && request.getLong() == 9;
        assert request.getLong() == 0 && request.getInt() == PROFILE_PHOTO_LIMIT;
        assert request.remaining() == 0;

        byte[] bytes = new byte[] { 1, 2, 3 };
        byte[] parsed = profilePhotoBytes(new TlWriter(24).putInt(UPLOAD_FILE)
                .putInt(0x007efe0e).putInt(1).putBytes(bytes).bytes());
        assert parsed.length == 3 && parsed[0] == 1 && parsed[2] == 3;

        ExportedAuthorization exported = exportedAuthorization(new TlWriter(24)
                .putInt(AUTH_EXPORTED_AUTHORIZATION).putLong(5).putBytes(bytes).bytes());
        assert exported.id == 5 && exported.bytes.length == 3;
        assert new TlReader(authImportAuthorization(exported.id, exported.bytes).encode()).getInt()
                == AUTH_IMPORT_AUTHORIZATION;
        assert fileMigrateDc(new RpcResult.RpcException(303, "FILE_MIGRATE_1")) == 1;
        assert fileMigrateDc(new RpcResult.RpcException(303, "FILE_MIGRATE_6")) == 0;
        assert fileMigrateDc(new RpcResult.RpcException(420, "FLOOD_WAIT_1")) == 0;
    }

    public static final class ExportedAuthorization {
        public final long id;
        public final byte[] bytes;
        ExportedAuthorization(long id, byte[] bytes) { this.id = id; this.bytes = bytes; }
    }

    public static final class RawRequest implements TlRequest {
        private final byte[] body;
        public RawRequest(byte[] body) { if (body == null) throw new IllegalArgumentException("body"); this.body = body; }
        public byte[] encode() { return body; }
    }
}
