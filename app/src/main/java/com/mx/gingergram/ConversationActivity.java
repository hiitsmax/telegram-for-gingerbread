package com.mx.gingergram;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.IBinder;
import android.preference.PreferenceManager;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.mx.gingergram.mtproto.Callback;
import com.mx.gingergram.mtproto.HistoryParser;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;

public final class ConversationActivity extends Activity implements TelegramService.Listener {
    private static final String TAG = "TGGB";
    private static final String EXTRA_PEER = "peer";
    private static final String EXTRA_ACCESS_HASH = "access_hash";
    private static final String EXTRA_TITLE = "title";
    private static final int PAGE_SIZE = 40;
    private long peerKey;
    private long accessHash;
    private TelegramService.LocalBinder service;
    private ListView list;
    private MessageAdapter adapter;
    private TextView status;
    private EditText input;
    private Button send;
    private boolean initialized;
    private boolean loadingOlder;
    private boolean hasMore = true;
    private boolean stopped;
    private boolean bound;
    private boolean binding;

    static Intent intent(Context context, DialogSummary dialog) {
        return new Intent(context, ConversationActivity.class)
                .putExtra(EXTRA_PEER, dialog.peerKey)
                .putExtra(EXTRA_ACCESS_HASH, dialog.peerAccessHash)
                .putExtra(EXTRA_TITLE, dialog.title);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        boolean openKeyboard = PreferenceManager.getDefaultSharedPreferences(this)
                .getBoolean(getString(R.string.pref_open_keyboard_key), true);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (openKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN));
        peerKey = getIntent().getLongExtra(EXTRA_PEER, 0);
        accessHash = getIntent().getLongExtra(EXTRA_ACCESS_HASH, 0);
        if (peerKey == 0) { finish(); return; }
        Log.d(TAG, "conversation create openKeyboard=" + openKeyboard);
        setTitle(getIntent().getStringExtra(EXTRA_TITLE));
        buildUi();
        if (openKeyboard) input.requestFocus();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        FrameLayout transcript = new FrameLayout(this);
        list = new ListView(this); list.setDividerHeight(0); list.setStackFromBottom(true);
        list.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_NORMAL);
        list.setSmoothScrollbarEnabled(false); list.setScrollingCacheEnabled(false);
        status = new TextView(this); status.setText(R.string.status_loading); status.setGravity(Gravity.CENTER);
        transcript.addView(list, new FrameLayout.LayoutParams(-1, -1));
        transcript.addView(status, new FrameLayout.LayoutParams(-1, -1));
        root.addView(transcript, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout composer = new LinearLayout(this); composer.setGravity(Gravity.BOTTOM);
        TypedArray panel = obtainStyledAttributes(new int[] { android.R.attr.panelFullBackground });
        composer.setBackgroundDrawable(panel.getDrawable(0)); panel.recycle();
        int composerPadding = dp(this, 5);
        composer.setPadding(composerPadding, composerPadding, composerPadding, composerPadding);
        input = new EditText(this); input.setHint(R.string.hint_message); input.setMaxLines(4);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        send = new Button(this); send.setText(R.string.action_send); send.setEnabled(false);
        composer.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        composer.addView(send, new LinearLayout.LayoutParams(-2, -2));
        root.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        adapter = new MessageAdapter(this); list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            public void onScrollStateChanged(AbsListView view, int state) { }
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (first == 0 && total > 0 && !loadingOlder && hasMore) loadOlder();
            }
        });
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View ignored) { sendMessage(); }
        });
    }

    private void loadCachedLatest() {
        if (service == null) return;
        service.loadMessages(peerKey, 0, PAGE_SIZE, new Callback<ArrayList<MessageItem>>() {
            public void onSuccess(final ArrayList<MessageItem> cached) { runOnUiThread(new Runnable() {
                public void run() {
                    if (stopped || cached.isEmpty()) return;
                    boolean wasEmpty = adapter.getCount() == 0;
                    boolean atBottom = list.getLastVisiblePosition() >= adapter.getCount() - 1;
                    adapter.merge(cached);
                    Log.d(TAG, "conversation cache shown count=" + cached.size());
                    status.setVisibility(View.GONE);
                    if (wasEmpty || atBottom) list.setSelection(adapter.getCount() - 1);
                }
            }); }
            public void onError(final Throwable error) { showError(error); }
        });
    }

    private void loadOlder() {
        if (adapter.getCount() == 0) return;
        loadingOlder = true;
        final int beforeId = adapter.oldestId();
        if (service == null) { loadingOlder = false; return; }
        service.loadMessages(peerKey, beforeId, PAGE_SIZE, new Callback<ArrayList<MessageItem>>() {
            public void onSuccess(final ArrayList<MessageItem> cached) { runOnUiThread(new Runnable() {
                public void run() {
                    if (stopped) return;
                    if (!cached.isEmpty()) preserveScrollPrepend(cached);
                    Log.d(TAG, "conversation older cache count=" + cached.size());
                    if (cached.size() == PAGE_SIZE) { loadingOlder = false; return; }
                    if (!initialized) { loadingOlder = false; return; }
                    requestHistory(adapter.oldestId(), true, null);
                }
            }); }
            public void onError(final Throwable error) { loadingOlder = false; showError(error); }
        });
    }

    private void requestHistory(final int offsetId, final boolean older,
                                final MessageItem pending) {
        if (service == null || !service.isReady()) { loadingOlder = false; return; }
        service.loadHistory(peerKey, accessHash, offsetId, PAGE_SIZE, new Callback<HistoryParser.Page>() {
            public void onSuccess(HistoryParser.Page page) {
                Log.d(TAG, "conversation history page older=" + older + " count=" + page.items.size());
                initialized = true; send.setEnabled(true);
                if (older) {
                    preserveScrollPrepend(page.items);
                    hasMore = page.hasMore;
                    loadingOlder = false;
                } else {
                    boolean atBottom = list.getLastVisiblePosition() >= adapter.getCount() - 1;
                    if (pending != null) adapter.remove(pending);
                    adapter.merge(page.items);
                    hasMore = page.hasMore;
                    status.setVisibility(adapter.getCount() == 0 ? View.VISIBLE : View.GONE);
                    if (adapter.getCount() == 0) status.setText(R.string.empty_messages);
                    else if (atBottom) list.setSelection(adapter.getCount() - 1);
                }
            }
            public void onError(Throwable error) { loadingOlder = false; showError(error); }
        });
    }

    private void preserveScrollPrepend(ArrayList<MessageItem> messages) {
        if (messages.isEmpty()) return;
        int first = list.getFirstVisiblePosition();
        View child = list.getChildAt(0);
        int top = child == null ? 0 : child.getTop();
        int added = adapter.prepend(messages);
        if (added > 0) list.setSelectionFromTop(first + added, top);
    }

    private void sendMessage() {
        final String text = input.getText().toString();
        if (text.trim().length() == 0) return;
        Log.d(TAG, "conversation send requested chars=" + text.length());
        // ponytail: one in-flight RAM bubble; add a persistent outbox only for offline/retry sends.
        final MessageItem pending = new MessageItem(Integer.MAX_VALUE,
                (int) (System.currentTimeMillis() / 1000L), true, text);
        input.setText(null);
        adapter.add(pending);
        list.setSelection(adapter.getCount() - 1);
        send.setEnabled(false);
        try {
            service.sendMessage(peerKey, accessHash, text, new Callback<Void>() {
                public void onSuccess(Void ignored) {
                    send.setEnabled(true);
                    requestHistory(0, false, pending);
                }
                public void onError(Throwable error) { sendFailed(pending, text, error); }
            });
        } catch (Throwable error) { sendFailed(pending, text, error); }
    }

    private void sendFailed(MessageItem pending, String text, Throwable error) {
        adapter.remove(pending);
        String draft = input.getText().toString();
        input.setText(draft.length() == 0 ? text : text + "\n" + draft);
        input.setSelection(input.length());
        send.setEnabled(true);
        showError(error);
    }

    private void showError(final Throwable error) {
        Log.e(TAG, "ConversationActivity failure", error);
        runOnUiThread(new Runnable() { public void run() {
            if (stopped) return;
            String message = getString(R.string.error_generic);
            if (adapter == null || adapter.getCount() == 0) { status.setText(message); status.setVisibility(View.VISIBLE); }
            else Toast.makeText(ConversationActivity.this, message, Toast.LENGTH_SHORT).show();
        }});
    }

    @Override protected void onStart() {
        super.onStart(); stopped = false;
        TelegramService.start(this);
        binding = bindService(new Intent(this, TelegramService.class), connection, BIND_AUTO_CREATE);
    }

    @Override protected void onStop() {
        stopped = true;
        if (service != null) { service.setVisiblePeer(0); service.removeListener(this); }
        if (binding) unbindService(connection);
        binding = false; bound = false; service = null;
        super.onStop();
    }

    public void onConnectionChanged(boolean connected) {
        initialized = connected; send.setEnabled(connected);
        if (connected) requestHistory(0, false, null);
    }

    public void onMessagesChanged(long changedPeer) {
        if (changedPeer == peerKey) loadCachedLatest();
    }

    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder value) {
            service = (TelegramService.LocalBinder) value; bound = true;
            service.setVisiblePeer(peerKey); service.addListener(ConversationActivity.this);
            loadCachedLatest();
        }
        public void onServiceDisconnected(ComponentName name) {
            bound = false; service = null; initialized = false; send.setEnabled(false);
        }
    };

    @Override protected void onDestroy() {
        stopped = true;
        if (adapter != null) Log.d(TAG, "conversation destroy messages=" + adapter.getCount()
                + " rows=" + adapter.rowsCreated);
        super.onDestroy();
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static final class MessageAdapter extends BaseAdapter {
        private static final Comparator<MessageItem> BY_ID = new Comparator<MessageItem>() {
            public int compare(MessageItem left, MessageItem right) {
                return left.id < right.id ? -1 : left.id == right.id ? 0 : 1;
            }
        };
        private final Context context;
        private final ArrayList<MessageItem> items = new ArrayList<MessageItem>();
        private int rowsCreated;

        MessageAdapter(Context context) { this.context = context; }
        public int getCount() { return items.size(); }
        public MessageItem getItem(int position) { return items.get(position); }
        public long getItemId(int position) { return getItem(position).id; }
        public boolean hasStableIds() { return true; }
        public int getViewTypeCount() { return 2; }
        public int getItemViewType(int position) { return getItem(position).outgoing ? 1 : 0; }

        int oldestId() { return items.get(0).id; }

        void merge(ArrayList<MessageItem> page) {
            HashMap<Integer, MessageItem> all = new HashMap<Integer, MessageItem>(items.size() + page.size());
            for (MessageItem item : items) all.put(Integer.valueOf(item.id), item);
            for (MessageItem item : page) all.put(Integer.valueOf(item.id), item);
            items.clear(); items.addAll(all.values()); Collections.sort(items, BY_ID); notifyDataSetChanged();
        }

        int prepend(ArrayList<MessageItem> page) {
            int before = items.size(); merge(page); return items.size() - before;
        }

        void add(MessageItem item) { items.add(item); notifyDataSetChanged(); }

        void remove(MessageItem item) { items.remove(item); notifyDataSetChanged(); }

        public View getView(int position, View recycled, ViewGroup parent) {
            MessageRow row;
            if (recycled instanceof MessageRow) row = (MessageRow) recycled;
            else { row = new MessageRow(context); rowsCreated++; }
            row.bind(getItem(position)); return row;
        }
    }

    private static final class MessageRow extends FrameLayout {
        private final TextView bubble;
        private final GradientDrawable incoming;
        private final GradientDrawable outgoing;

        MessageRow(Context context) {
            super(context); setPadding(dp(context, 6), dp(context, 3), dp(context, 6), dp(context, 3));
            bubble = new TextView(context); bubble.setTextColor(Color.WHITE); bubble.setTextSize(16);
            bubble.setMaxWidth(dp(context, 220)); bubble.setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6));
            incoming = background(context, 0xff333333); outgoing = background(context, 0xff365f36);
            addView(bubble, new FrameLayout.LayoutParams(-2, -2));
        }

        void bind(MessageItem item) {
            bubble.setText(item.text); bubble.setBackgroundDrawable(item.outgoing ? outgoing : incoming);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) bubble.getLayoutParams();
            params.gravity = item.outgoing ? Gravity.RIGHT : Gravity.LEFT; bubble.setLayoutParams(params);
        }

        private static GradientDrawable background(Context context, int color) {
            GradientDrawable value = new GradientDrawable(); value.setColor(color); value.setCornerRadius(dp(context, 5)); return value;
        }
    }
}
