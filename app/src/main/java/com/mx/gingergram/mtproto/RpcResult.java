package com.mx.gingergram.mtproto;

import com.mx.gingergram.tl.TlReader;
import java.io.IOException;
import java.util.ArrayList;
import android.util.Log;

public final class RpcResult {
    private static final int RPC_RESULT = 0xf35c6d01;
    private static final int RPC_ERROR = 0x2144ca19;

    private RpcResult() { }

    public static Parsed parse(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        int constructor = reader.getInt();
        if (constructor != RPC_RESULT) return new Parsed(0, body, null);
        long requestId = reader.getLong();
        byte[] result = reader.getRaw(reader.remaining());
        ArrayList<MtProtoInbound.Message> unpacked = MtProtoInbound.unwrap(result);
        if (unpacked.size() != 1) throw new IOException("Invalid nested RPC result");
        result = unpacked.get(0).body;
        if (result.length >= 4) {
            TlReader errorReader = new TlReader(result);
            if (errorReader.getInt() == RPC_ERROR) {
                int code = errorReader.getInt(); String message = errorReader.getString();
                Log.e("TGGB", "RPC error code=" + code + " message=" + message);
                return new Parsed(requestId, null, new RpcException(code, message));
            }
        }
        return new Parsed(requestId, result, null);
    }

    public static final class Parsed {
        public final long requestId;
        public final byte[] result;
        public final RpcException error;
        public Parsed(long requestId, byte[] result, RpcException error) { this.requestId = requestId; this.result = result; this.error = error; }
    }

    public static final class RpcException extends IOException {
        public final int code;
        public RpcException(int code, String message) { super(message); this.code = code; }
    }
}
