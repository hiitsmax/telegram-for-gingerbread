package com.mx.gingergram.mtproto;

import com.mx.gingergram.tl.TlReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.zip.GZIPInputStream;

/** Unwraps the two server-side containers needed by the minimal RPC client. */
public final class MtProtoInbound {
    private static final int MSG_CONTAINER = 0x73f1f8dc;
    private static final int GZIP_PACKED = 0x3072cfa1;
    private static final int MAX_NESTING = 8;
    private static final int MAX_UNPACKED = 4 * 1024 * 1024;
    private MtProtoInbound() { }

    public static ArrayList<Message> unwrap(byte[] body) throws IOException {
        ArrayList<Message> result = new ArrayList<Message>(1);
        unwrapInto(body, 0, result, 0);
        return result;
    }

    private static void unwrapInto(byte[] body, long messageId, ArrayList<Message> result, int depth) throws IOException {
        if (depth > MAX_NESTING) throw new IOException("Inbound nesting limit");
        TlReader reader = new TlReader(body);
        int constructor = reader.getInt();
        if (constructor == MSG_CONTAINER) {
            int count = reader.getInt();
            if (count < 0 || count > 256) throw new IOException("Invalid message container");
            for (int i = 0; i < count; i++) {
                long id = reader.getLong(); reader.getInt(); int length = reader.getInt();
                if (length < 0 || length > reader.remaining()) throw new IOException("Invalid contained message");
                unwrapInto(reader.getRaw(length), id, result, depth + 1);
            }
        } else if (constructor == GZIP_PACKED) {
            byte[] packed = reader.getBytes();
            GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(packed));
            // ponytail: don't preallocate from attacker-controlled compressed size; grow up to MAX_UNPACKED.
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(packed.length, 4096));
            byte[] buffer = new byte[1024]; int count;
            while ((count = gzip.read(buffer)) != -1) {
                if (out.size() > MAX_UNPACKED - count) throw new IOException("Inbound gzip limit");
                out.write(buffer, 0, count);
            }
            gzip.close(); unwrapInto(out.toByteArray(), messageId, result, depth + 1);
        } else result.add(new Message(messageId, body));
    }

    public static final class Message {
        public final long messageId;
        public final byte[] body;
        private Message(long messageId, byte[] body) { this.messageId = messageId; this.body = body; }
    }
}
