package com.mx.gingergram;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.ContextMenu;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.AdapterView;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.mx.gingergram.mtproto.Callback;
import java.util.ArrayList;
import java.util.HashSet;

public final class ChatActivity extends Activity implements TelegramService.Listener {
    private static final String TAG = "TGGB";
    private static final String EXTRA_FOLDER_ID = "folder_id";
    private static final int MENU_ARCHIVE = 1;
    private static final int MENU_SETTINGS = 2;
    private static final int CONTEXT_ARCHIVE = 10;
    private static final int CONTEXT_MUTE = 11;
    private static final int CONTEXT_SOUND = 12;
    private static final int CONTEXT_VIBRATION = 13;
    private static final int REQUEST_SOUND = 20;
    private static final String STATE_SOUND_PEER = "sound_peer";
    private static final String STATE_SOUND_READY = "sound_ready";
    private static final String STATE_SOUND = "sound";
    private static HashSet<Long> debugMainPeers;
    private TelegramService.LocalBinder service;
    private DialogAdapter adapter;
    private AvatarLoader avatars;
    private ListView list;
    private TextView status;
    private int folderId;
    private int mainDcId;
    private boolean bound;
    private boolean binding;
    private long pendingSoundPeer;
    private boolean pendingSoundReady;
    private String pendingSound;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (BuildConfig.DEBUG) getWindow().addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        folderId = getIntent().getIntExtra(EXTRA_FOLDER_ID, 0);
        if (state != null) {
            pendingSoundPeer = state.getLong(STATE_SOUND_PEER);
            pendingSoundReady = state.getBoolean(STATE_SOUND_READY);
            pendingSound = state.getString(STATE_SOUND);
        }
        setTitle(folderId == 1 ? R.string.title_archive : R.string.app_name);
        if (BuildConfig.DEBUG) Log.d(TAG, "dialogs activity create folder=" + folderId);
        FrameLayout root = new FrameLayout(this);
        list = new ListView(this);
        status = new TextView(this); status.setText(R.string.status_loading); status.setGravity(Gravity.CENTER);
        root.addView(list, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(status, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        list.setEmptyView(status);
        registerForContextMenu(list);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                startActivity(ConversationActivity.intent(ChatActivity.this, adapter.getItem(position)));
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            public void onScrollStateChanged(AbsListView view, int state) {
                boolean moving = state != SCROLL_STATE_IDLE;
                if (avatars != null) avatars.setPaused(moving);
                if (!moving && adapter != null && avatars != null) { adapter.bindVisible((ListView) view); avatars.logStats(); }
            }
            public void onScroll(AbsListView view, int first, int visible, int total) { }
        });
        setContentView(root);
    }

    private void loadDialogs() {
        if (service == null || !service.isReady()) return;
        service.loadDialogs(folderId, new Callback<ArrayList<DialogSummary>>() {
            public void onSuccess(ArrayList<DialogSummary> dialogs) { showDialogs(dialogs); }
            public void onError(Throwable error) { showError(error); }
        });
    }

    private void showDialogs(final ArrayList<DialogSummary> dialogs) {
        runOnUiThread(new Runnable() { public void run() {
            if (!bound) return;
            int withAvatar = 0;
            int photoRefs = 0;
            int remotePhotoRefs = 0;
            long signature = 1;
            long contentSignature = 1;
            for (DialogSummary dialog : dialogs) {
                if (dialog.strippedThumb != null) withAvatar++;
                if (dialog.avatarKey != 0) {
                    photoRefs++;
                    if (dialog.photoDcId != 0 && dialog.photoDcId != mainDcId) remotePhotoRefs++;
                }
                if (BuildConfig.DEBUG) {
                    signature = signature * 31 + dialog.peerKey;
                    contentSignature = (contentSignature * 31 + dialog.title.hashCode()) * 31
                            + dialog.preview.hashCode();
                }
            }
            int overlap = 0;
            if (BuildConfig.DEBUG && folderId == 0) {
                debugMainPeers = new HashSet<Long>(dialogs.size() * 2 + 1);
                for (DialogSummary dialog : dialogs) debugMainPeers.add(Long.valueOf(dialog.peerKey));
            } else if (BuildConfig.DEBUG && debugMainPeers != null) {
                for (DialogSummary dialog : dialogs)
                    if (debugMainPeers.contains(Long.valueOf(dialog.peerKey))) overlap++;
            }
            if (BuildConfig.DEBUG) Log.d(TAG, "dialogs shown activityFolder=" + folderId
                    + " count=" + dialogs.size() + " inlineAvatars=" + withAvatar
                    + " photoRefs=" + photoRefs + " remotePhotoRefs=" + remotePhotoRefs
                    + " peerSignature=" + Long.toHexString(signature)
                    + " contentSignature=" + Long.toHexString(contentSignature)
                    + " overlapWithMain=" + overlap);
            status.setText(folderId == 1 ? R.string.empty_archive : R.string.empty_chats);
            adapter.replace(dialogs);
        }});
    }

    @Override public boolean onCreateOptionsMenu(Menu menu) {
        if (folderId != 0) return super.onCreateOptionsMenu(menu);
        menu.add(0, MENU_ARCHIVE, 0, R.string.title_archive).setIcon(R.drawable.ic_menu_archive);
        menu.add(0, MENU_SETTINGS, 1, R.string.title_settings)
                .setIcon(android.R.drawable.ic_menu_manage);
        return true;
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_ARCHIVE) {
            if (BuildConfig.DEBUG) Log.d(TAG, "dialogs menu archive selected fromFolder=" + folderId);
            startActivity(new Intent(this, ChatActivity.class).putExtra(EXTRA_FOLDER_ID, 1));
            return true;
        }
        if (item.getItemId() == MENU_SETTINGS) {
            if (BuildConfig.DEBUG) Log.d(TAG, "dialogs menu settings selected");
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override public void onCreateContextMenu(ContextMenu menu, View view,
                                               ContextMenu.ContextMenuInfo menuInfo) {
        super.onCreateContextMenu(menu, view, menuInfo);
        if (adapter == null || service == null
                || !(menuInfo instanceof AdapterView.AdapterContextMenuInfo)) return;
        AdapterView.AdapterContextMenuInfo info =
                (AdapterView.AdapterContextMenuInfo) menuInfo;
        DialogSummary dialog = adapter.find(info.id);
        if (dialog == null) return;
        menu.setHeaderTitle(dialog.title);
        menu.add(0, CONTEXT_ARCHIVE, 0,
                folderId == 0 ? R.string.action_archive : R.string.action_unarchive);
        menu.add(0, CONTEXT_MUTE, 1, service.isMuted(dialog.peerKey)
                ? R.string.action_unmute : R.string.action_mute);
        menu.add(0, CONTEXT_SOUND, 2, R.string.action_notification_sound);
        menu.add(0, CONTEXT_VIBRATION, 3, R.string.action_vibration);
        if (BuildConfig.DEBUG) Log.d(TAG, "dialog context shown peer=" + dialog.peerKey
                + " folder=" + folderId + " muted=" + service.isMuted(dialog.peerKey));
    }

    @Override public boolean onContextItemSelected(MenuItem item) {
        if (!(item.getMenuInfo() instanceof AdapterView.AdapterContextMenuInfo)
                || adapter == null || service == null)
            return super.onContextItemSelected(item);
        AdapterView.AdapterContextMenuInfo info =
                (AdapterView.AdapterContextMenuInfo) item.getMenuInfo();
        final DialogSummary dialog = adapter.find(info.id);
        if (dialog == null) return true;
        if (item.getItemId() == CONTEXT_ARCHIVE) {
            final int targetFolder = folderId == 0 ? 1 : 0;
            service.moveDialog(dialog, targetFolder, new Callback<Void>() {
                public void onSuccess(Void ignored) { if (bound) loadDialogs(); }
                public void onError(Throwable error) { showActionError("folder edit", error); }
            });
            return true;
        }
        if (item.getItemId() == CONTEXT_MUTE) {
            service.setMuted(dialog, !service.isMuted(dialog.peerKey), new Callback<Void>() {
                public void onSuccess(Void ignored) { }
                public void onError(Throwable error) { showActionError("mute", error); }
            });
            return true;
        }
        if (item.getItemId() == CONTEXT_SOUND) { pickSound(dialog.peerKey); return true; }
        if (item.getItemId() == CONTEXT_VIBRATION) { pickVibration(dialog.peerKey); return true; }
        return super.onContextItemSelected(item);
    }

    private void pickSound(long peerKey) {
        PeerNotificationSettings settings = service.notificationSettings(peerKey);
        Uri existing = settings.sound == null ? Settings.System.DEFAULT_NOTIFICATION_URI
                : settings.sound.length() == 0 ? null : Uri.parse(settings.sound);
        pendingSoundPeer = peerKey; pendingSoundReady = false; pendingSound = null;
        Intent picker = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
        picker.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,
                RingtoneManager.TYPE_NOTIFICATION);
        picker.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);
        picker.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true);
        picker.putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI,
                Settings.System.DEFAULT_NOTIFICATION_URI);
        picker.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing);
        startActivityForResult(picker, REQUEST_SOUND);
    }

    private void pickVibration(final long peerKey) {
        int selected = service.notificationSettings(peerKey).vibration;
        String[] choices = { getString(R.string.vibration_default),
                getString(R.string.vibration_off), getString(R.string.vibration_short),
                getString(R.string.vibration_double) };
        new AlertDialog.Builder(this).setTitle(R.string.action_vibration)
                .setSingleChoiceItems(choices, selected,
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        if (service != null) service.setVibration(peerKey, which);
                        dialog.dismiss();
                    }
                }).show();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SOUND) return;
        if (resultCode != RESULT_OK) { pendingSoundPeer = 0; return; }
        Uri picked = data == null ? null
                : (Uri) data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
        pendingSound = picked == null ? "" : Settings.System.DEFAULT_NOTIFICATION_URI.equals(picked)
                ? null : picked.toString();
        pendingSoundReady = true;
        applyPendingSound();
    }

    private void applyPendingSound() {
        if (!pendingSoundReady || pendingSoundPeer == 0 || service == null) return;
        service.setSound(pendingSoundPeer, pendingSound);
        pendingSoundPeer = 0; pendingSoundReady = false; pendingSound = null;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putLong(STATE_SOUND_PEER, pendingSoundPeer);
        state.putBoolean(STATE_SOUND_READY, pendingSoundReady);
        state.putString(STATE_SOUND, pendingSound);
        super.onSaveInstanceState(state);
    }

    private void showActionError(String action, final Throwable error) {
        Log.e(TAG, "dialog action failed action=" + action, error);
        runOnUiThread(new Runnable() { public void run() {
            Toast.makeText(ChatActivity.this, R.string.error_generic, Toast.LENGTH_SHORT).show();
        }});
    }

    private void showError(final Throwable error) {
        Log.e(TAG, "ChatActivity failure", error);
        runOnUiThread(new Runnable() { public void run() {
            if (bound) status.setText(R.string.error_generic);
        }});
    }

    @Override protected void onStart() {
        super.onStart();
        TelegramService.start(this);
        binding = bindService(new Intent(this, TelegramService.class), connection, BIND_AUTO_CREATE);
    }

    @Override protected void onStop() {
        bound = false;
        if (service != null) service.removeListener(this);
        if (avatars != null) { avatars.shutdown(); avatars = null; }
        if (binding) unbindService(connection);
        binding = false; service = null;
        super.onStop();
    }

    public void onConnectionChanged(boolean connected) {
        if (connected) loadDialogs(); else status.setText(R.string.status_connecting);
    }

    public void onMessagesChanged(long peerKey) { if (folderId == 0) loadDialogs(); }

    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder value) {
            service = (TelegramService.LocalBinder) value; bound = true;
            mainDcId = service.mainDcId();
            avatars = new AvatarLoader(ChatActivity.this, service);
            avatars.setMainDcId(mainDcId);
            adapter = new DialogAdapter(ChatActivity.this, avatars);
            list.setAdapter(adapter);
            service.addListener(ChatActivity.this);
            applyPendingSound();
        }
        public void onServiceDisconnected(ComponentName name) {
            bound = false; service = null; status.setText(R.string.status_connecting);
        }
    };

    @Override protected void onDestroy() {
        super.onDestroy();
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static final class DialogAdapter extends BaseAdapter {
        private final Context context;
        private final AvatarLoader avatars;
        private ArrayList<DialogSummary> items = new ArrayList<DialogSummary>();

        DialogAdapter(Context context, AvatarLoader avatars) { this.context = context; this.avatars = avatars; }
        public int getCount() { return items.size(); }
        public DialogSummary getItem(int position) { return items.get(position); }
        public long getItemId(int position) { return getItem(position).peerKey; }
        public boolean hasStableIds() { return true; }

        DialogSummary find(long peerKey) {
            for (DialogSummary item : items) if (item.peerKey == peerKey) return item;
            return null;
        }

        void replace(ArrayList<DialogSummary> value) {
            items = value; notifyDataSetChanged();
        }

        public View getView(int position, View recycled, ViewGroup parent) {
            DialogRow row;
            if (recycled instanceof DialogRow) row = (DialogRow) recycled;
            else { row = new DialogRow(context); avatars.rowCreated(); }
            row.bind(getItem(position), avatars);
            return row;
        }

        void bindVisible(ListView list) {
            int first = list.getFirstVisiblePosition();
            for (int i = 0; i < list.getChildCount() && first + i < items.size(); i++)
                ((DialogRow) list.getChildAt(i)).bind(items.get(first + i), avatars);
        }
    }

    private static final class DialogRow extends LinearLayout {
        private final ImageView avatar;
        private final TextView title;
        private final TextView preview;

        DialogRow(Context context) {
            super(context);
            setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            int gap = dp(context, 8); setPadding(gap, gap / 2, gap, gap / 2);
            avatar = new ImageView(context); avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(avatar, new LayoutParams(dp(context, 48), dp(context, 48)));
            LinearLayout copy = new LinearLayout(context); copy.setOrientation(VERTICAL); copy.setPadding(gap, 0, 0, 0);
            title = line(context);
            preview = line(context);
            copy.addView(title); copy.addView(preview);
            addView(copy, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        }

        void bind(DialogSummary item, AvatarLoader avatars) {
            title.setText(item.title); preview.setText(item.preview); avatars.bind(avatar, item);
        }

        private static TextView line(Context context) {
            TextView view = new TextView(context); view.setSingleLine(true); view.setEllipsize(TextUtils.TruncateAt.END); return view;
        }
    }
}
