package com.mx.gingergram;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.mx.gingergram.mtproto.Callback;
import com.mx.gingergram.mtproto.MtProtoClient;
import com.mx.gingergram.mtproto.MtProtoHandshakeEngine;
import com.mx.gingergram.mtproto.MtProtoRequests;
import com.mx.gingergram.mtproto.RsaKeyResolver;
import com.mx.gingergram.mtproto.Session;
import com.mx.gingergram.storage.SQLiteSessionStore;
import java.math.BigInteger;

public final class MainActivity extends Activity {
    private static final String TAG = "TGGB";
    static final int LAYER = 223;
    private static final int DEFAULT_DC = 4;
    private static final BigInteger RSA_MODULUS = new BigInteger(
            "e8bb3305c0b52c6cf2afdf7637313489e63e05268e5badb601af417786472e5f93b85438968e20e6729a301c0afc121bf7151f834436f7fda680847a66bf64accec78ee21c0b316f0edafe2f41908da7bd1f4a5107638eeb67040ace472a14f90d9f7c2b7def99688ba3073adb5750bb02964902a359fe745d8170e36876d4fd8a5d41b2a76cbff9a13267eb9580b2d06d10357448d20d9da2191cb5d8c93982961cdfdeda629e37f1fb09a0722027696032fe61ed663db7a37f6f263d370f69db53a0dc0a1748bdaaff6209d5645485e6e001d1953255757e4b8e42813347b11da6ab500fd0ace7e6dfa3736199ccaf9397ed0745a427dcfa6cd67bcb1acff3", 16);
    private static final RsaKeyResolver RSA_KEYS = new RsaKeyResolver() {
        public RsaKey resolve(long fingerprint) {
            return fingerprint == 0xd09d1d85de64fd85L
                    ? new RsaKey(RSA_MODULUS, BigInteger.valueOf(65537)) : null;
        }
    };

    private SQLiteSessionStore store;
    private MtProtoClient client;
    private EditText phone;
    private TextView error;
    private Button next;
    private ProgressBar progress;
    private int dcId = DEFAULT_DC;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Log.d(TAG, "MainActivity create");
        TextView loading = new TextView(this); loading.setText(R.string.status_loading); loading.setGravity(Gravity.CENTER);
        setContentView(loading);
        store = new SQLiteSessionStore(this);
        store.isLoggedIn(new Callback<Boolean>() {
            public void onSuccess(final Boolean loggedIn) { runOnUiThread(new Runnable() { public void run() {
                Log.d(TAG, "bootstrap loggedIn=" + loggedIn);
                if (loggedIn.booleanValue()) openChats(); else showPhone();
            }}); }
            public void onError(final Throwable failure) { runOnUiThread(new Runnable() { public void run() { showPhone(); showError(failure); }}); }
        });
    }

    private void showPhone() {
        Log.d(TAG, "show phone screen");
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER); root.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView copy = new TextView(this); copy.setText(R.string.prompt_phone); copy.setGravity(Gravity.CENTER);
        phone = new EditText(this); phone.setHint(R.string.hint_phone); phone.setSingleLine(true); phone.setInputType(InputType.TYPE_CLASS_PHONE);
        next = new Button(this); next.setText(R.string.action_continue);
        progress = new ProgressBar(this); progress.setVisibility(View.GONE);
        error = new TextView(this); error.setTextColor(Color.RED); error.setGravity(Gravity.CENTER);
        root.addView(copy, row()); root.addView(phone, row()); root.addView(next, row()); root.addView(progress); root.addView(error, row());
        next.setOnClickListener(new View.OnClickListener() { public void onClick(View ignored) { sendCode(); }});
        setContentView(root);
    }

    private void sendCode() {
        final String number = phone.getText().toString().trim();
        if (number.length() == 0) { error.setText(R.string.error_phone_required); return; }
        error.setText(null); setBusy(true);
        Log.d(TAG, "send code requested");
        client = new MtProtoClient(new Handler(getMainLooper()), store);
        client.loadSession(new Callback<Session>() {
            public void onSuccess(Session session) {
                Log.d(TAG, "session load for sendCode found=" + (session != null));
                if (session == null) {
                    dcId = DEFAULT_DC;
                    Log.d(TAG, "starting handshake dc=" + dcId + " host=" + host(dcId));
                    client.connectHandshake(host(dcId), 443, new MtProtoHandshakeEngine(RSA_KEYS, dcId), new Callback<MtProtoHandshakeEngine.Result>() {
                        public void onSuccess(MtProtoHandshakeEngine.Result ignored) { requestCode(number); }
                        public void onError(Throwable failure) { showError(failure); }
                    });
                } else {
                    dcId = session.dcId;
                    Log.d(TAG, "reusing auth key dc=" + dcId + " host=" + host(dcId));
                    client.connect(host(dcId), 443, new Callback<Void>() {
                        public void onSuccess(Void ignored) { requestCode(number); }
                        public void onError(Throwable failure) { showError(failure); }
                    });
                }
            }
            public void onError(Throwable failure) { showError(failure); }
        });
    }

    private void requestCode(final String number) {
        Log.d(TAG, "sending auth.sendCode layer=" + LAYER + " dc=" + dcId);
        client.sendInitConnection(LAYER, BuildConfig.TELEGRAM_API_ID, Build.MODEL, Build.VERSION.RELEASE,
                BuildConfig.VERSION_NAME,
                MtProtoRequests.authSendCode(number, BuildConfig.TELEGRAM_API_ID, BuildConfig.TELEGRAM_API_HASH),
                new Callback<byte[]>() {
                    public void onSuccess(byte[] response) {
                        Log.d(TAG, "auth.sendCode success bytes=" + response.length);
                        try {
                            String hash = MtProtoRequests.phoneCodeHash(response);
                            if (hash == null) { markLoggedIn(); return; }
                            Intent intent = new Intent(MainActivity.this, CodeActivity.class);
                            intent.putExtra("phone", number); intent.putExtra("hash", hash); intent.putExtra("dc", dcId);
                            startActivity(intent); finish();
                        } catch (Throwable failure) { showError(failure); }
                    }
                    public void onError(Throwable failure) { showError(failure); }
                });
    }

    private void markLoggedIn() {
        Log.d(TAG, "marking login complete");
        store.setLoggedIn(true, new Callback<Void>() {
            public void onSuccess(Void ignored) { runOnUiThread(new Runnable() { public void run() { openChats(); }}); }
            public void onError(final Throwable failure) { runOnUiThread(new Runnable() { public void run() { showError(failure); }}); }
        });
    }

    private void showError(final Throwable failure) {
        Log.e(TAG, "MainActivity failure", failure);
        runOnUiThread(new Runnable() { public void run() {
            if (error != null) error.setText(R.string.error_generic);
            setBusy(false);
        }});
    }

    private void setBusy(boolean busy) {
        if (next != null) next.setVisibility(busy ? View.GONE : View.VISIBLE);
        if (progress != null) progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void openChats() {
        TelegramService.start(this);
        startActivity(new Intent(this, ChatActivity.class)); finish();
    }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }
    private LinearLayout.LayoutParams row() { return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); }

    static String host(int dc) {
        if (dc == 1) return "149.154.175.50";
        if (dc == 2) return "149.154.167.51";
        if (dc == 3) return "149.154.175.100";
        if (dc == 5) return "91.108.56.130";
        return "149.154.167.91";
    }

    static RsaKeyResolver rsaKeys() { return RSA_KEYS; }

    @Override protected void onDestroy() {
        if (client != null) client.stop(); else if (store != null) store.close();
        super.onDestroy();
    }
}
