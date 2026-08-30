package com.mx.gingergram.mtproto;

import com.mx.gingergram.MessageItem;
import com.mx.gingergram.tl.TlReader;
import com.mx.gingergram.tl.TlWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;

/** Extracts the text-only conversation view from a bounded layer-223 history result. */
public final class HistoryParser {
    private static final int MESSAGES = 0x1d73e7ea;
    private static final int MESSAGES_SLICE = 0x5f206716;
    private static final int CHANNEL_MESSAGES = 0xc776ba4e;
    private static final int MESSAGE = 0x3ae56482;
    private static final int MESSAGE_SERVICE = 0x7a800e0a;
    private static final int MAX_BODY = 4 * 1024 * 1024;

    private HistoryParser() { }

    public static Page parse(byte[] body, long peerKey, int requestedLimit) throws IOException {
        if (body == null || body.length < 8 || body.length > MAX_BODY)
            throw new IOException("Invalid history result size");
        int result = new TlReader(body).getInt();
        if (result != MESSAGES && result != MESSAGES_SLICE && result != CHANNEL_MESSAGES)
            throw new IOException("Unexpected history result");

        HashMap<Integer, MessageItem> found = new HashMap<Integer, MessageItem>();
        // ponytail: TL objects are not length-delimited; peer matching bounds the same layer scanner used by dialogs.
        for (int offset = 4; offset <= body.length - 20; offset += 4) {
            int constructor = intAt(body, offset);
            if (constructor != MESSAGE && constructor != MESSAGE_SERVICE) continue;
            try {
                ParsedMessage parsed = constructor == MESSAGE
                        ? regular(new TlReader(body, offset, body.length - offset))
                        : service(new TlReader(body, offset, body.length - offset));
                if (parsed != null && parsed.peerKey == peerKey)
                    found.put(Integer.valueOf(parsed.item.id), parsed.item);
            } catch (IOException ignored) { }
        }
        ArrayList<MessageItem> items = new ArrayList<MessageItem>(found.values());
        Collections.sort(items, new Comparator<MessageItem>() {
            public int compare(MessageItem left, MessageItem right) {
                return left.id < right.id ? -1 : left.id == right.id ? 0 : 1;
            }
        });
        return new Page(items, requestedLimit > 0 && items.size() >= requestedLimit);
    }

    static ParsedMessage regular(TlReader reader) throws IOException {
        reader.getInt();
        int flags = reader.getInt();
        int flags2 = reader.getInt();
        int id = reader.getInt();
        if ((flags & (1 << 8)) != 0) DialogsParser.peer(reader);
        if ((flags & (1 << 29)) != 0) reader.getInt();
        if ((flags2 & (1 << 12)) != 0) reader.skipBytes();
        long peerKey = DialogsParser.peer(reader);
        if ((flags & (1 << 28)) != 0) DialogsParser.peer(reader);
        if ((flags & (1 << 2)) != 0) DialogsParser.skipFwdHeader(reader);
        if ((flags & (1 << 11)) != 0) reader.getLong();
        if ((flags2 & 1) != 0) reader.getLong();
        if ((flags2 & (1 << 19)) != 0) DialogsParser.peer(reader);
        if ((flags & (1 << 3)) != 0) DialogsParser.skipReplyHeader(reader);
        int date = reader.getInt();
        String text = reader.getStringPrefix(4096);
        if (text.length() == 0 && (flags & (1 << 9)) != 0)
            text = DialogsParser.mediaLabel(reader);
        if (text.length() == 0) text = "Messaggio";
        return id <= 0 ? null : new ParsedMessage(peerKey,
                new MessageItem(id, date, (flags & 2) != 0, text));
    }

    static ParsedMessage service(TlReader reader) throws IOException {
        reader.getInt();
        int flags = reader.getInt();
        int id = reader.getInt();
        if ((flags & (1 << 8)) != 0) DialogsParser.peer(reader);
        long peerKey = DialogsParser.peer(reader);
        if ((flags & (1 << 28)) != 0) DialogsParser.peer(reader);
        if ((flags & (1 << 3)) != 0) DialogsParser.skipReplyHeader(reader);
        int date = reader.getInt();
        return id <= 0 ? null : new ParsedMessage(peerKey,
                new MessageItem(id, date, (flags & 2) != 0, "Messaggio di servizio"));
    }

    private static int intAt(byte[] body, int offset) {
        return (body[offset] & 255) | ((body[offset + 1] & 255) << 8)
                | ((body[offset + 2] & 255) << 16) | (body[offset + 3] << 24);
    }

    public static void main(String[] ignored) throws Exception {
        long peer = (1L << 61) | 42;
        TlWriter body = new TlWriter(96).putInt(MESSAGES).putVectorCount(2)
                .putInt(MESSAGE).putInt(0).putInt(0).putInt(8)
                .putInt(0x59511722).putLong(42).putInt(2).putString("secondo")
                .putInt(MESSAGE).putInt(2).putInt(0).putInt(7)
                .putInt(0x59511722).putLong(42).putInt(1).putString("primo");
        Page page = parse(body.bytes(), peer, 2);
        assert page.items.size() == 2 && page.hasMore;
        assert page.items.get(0).id == 7 && page.items.get(0).outgoing;
        assert "secondo".equals(page.items.get(1).text);
    }

    public static final class Page {
        public final ArrayList<MessageItem> items;
        public final boolean hasMore;
        Page(ArrayList<MessageItem> items, boolean hasMore) {
            this.items = items; this.hasMore = hasMore;
        }
    }

    static final class ParsedMessage {
        final long peerKey;
        final MessageItem item;
        ParsedMessage(long peerKey, MessageItem item) { this.peerKey = peerKey; this.item = item; }
    }
}
