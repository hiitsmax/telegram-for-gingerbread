package com.mx.gingergram;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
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
import com.mx.gingergram.mtproto.MtProtoRequests;
import com.mx.gingergram.mtproto.Session;
import com.mx.gingergram.storage.SQLiteSessionStore;

public final class CodeActivity extends Activity {
    private static final String TAG = "TGGB";
    private SQLiteSessionStore store;
    private MtProtoClient client;
    private EditText code;
    private TextView error;
    private Button ok;
    private ProgressBar progress;
    private String phone, hash;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Log.d(TAG, "CodeActivity create");
        phone = getIntent().getStringExtra("phone"); hash = getIntent().getStringExtra("hash");
        if (phone == null || hash == null) { finish(); return; }
        store = new SQLiteSessionStore(this);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setGravity(Gravity.CENTER);
        int padding = (int) (24 * getResources().getDisplayMetrics().density + 0.5f); root.setPadding(padding, padding, padding, padding);
        TextView copy = new TextView(this); copy.setText(R.string.prompt_code); copy.setGravity(Gravity.CENTER);
        code = new EditText(this); code.setHint(R.string.hint_code); code.setSingleLine(true); code.setInputType(InputType.TYPE_CLASS_NUMBER);
        ok = new Button(this); ok.setText(R.string.action_ok);
        progress = new ProgressBar(this); progress.setVisibility(View.GONE);
        error = new TextView(this); error.setTextColor(Color.RED); error.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        root.addView(copy, row); root.addView(code, row); root.addView(ok, row); root.addView(progress); root.addView(error, row);
        ok.setOnClickListener(new View.OnClickListener() { public void onClick(View ignored) { signIn(); }});
        setContentView(root);
    }

    private void signIn() {
        final String value = code.getText().toString().trim();
        if (value.length() == 0) { error.setText(R.string.error_code_required); return; }
        error.setText(null); setBusy(true);
        Log.d(TAG, "sign in requested");
        client = new MtProtoClient(new Handler(getMainLooper()), store);
        client.loadSession(new Callback<Session>() {
            public void onSuccess(final Session session) {
                Log.d(TAG, "session load for signIn found=" + (session != null));
                if (session == null) { showError(new IllegalStateException("Sessione mancante")); return; }
                client.connect(MainActivity.host(session.dcId), 443, new Callback<Void>() {
                    public void onSuccess(Void ignored) {
                        Log.d(TAG, "socket connected for auth.signIn dc=" + session.dcId);
                        client.send(MtProtoRequests.authSignIn(phone, hash, value), new Callback<byte[]>() {
                            public void onSuccess(byte[] response) {
                                Log.d(TAG, "auth.signIn success bytes=" + response.length);
                                try {
                                    if (!MtProtoRequests.isAuthorization(response)) throw new IllegalStateException("Account non autorizzato");
                                    store.setLoggedIn(true, new Callback<Void>() {
                                        public void onSuccess(Void ignored) { runOnUiThread(new Runnable() { public void run() {
                                            TelegramService.start(CodeActivity.this);
                                            startActivity(new Intent(CodeActivity.this, ChatActivity.class)); finish();
                                        }}); }
                                        public void onError(final Throwable failure) { runOnUiThread(new Runnable() { public void run() { showError(failure); }}); }
                                    });
                                } catch (Throwable failure) { showError(failure); }
                            }
                            public void onError(Throwable failure) { showError(failure); }
                        });
                    }
                    public void onError(Throwable failure) { showError(failure); }
                });
            }
            public void onError(Throwable failure) { showError(failure); }
        });
    }

    private void showError(final Throwable failure) { Log.e(TAG, "CodeActivity failure", failure); runOnUiThread(new Runnable() { public void run() {
        error.setText(R.string.error_generic); setBusy(false);
    }}); }

    private void setBusy(boolean busy) {
        ok.setVisibility(busy ? View.GONE : View.VISIBLE);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    @Override protected void onDestroy() {
        if (client != null) client.stop(); else if (store != null) store.close();
        super.onDestroy();
    }
}
