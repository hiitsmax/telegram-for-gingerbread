package com.mx.gingergram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Build;
import android.util.Base64;
import android.util.Log;
import android.widget.ImageView;
import com.mx.gingergram.avatar.AvatarDiskCache;
import com.mx.gingergram.mtproto.Callback;
import com.mx.gingergram.mtproto.MtProtoClient;
import com.mx.gingergram.mtproto.MtProtoHandshakeEngine;
import com.mx.gingergram.mtproto.MtProtoRequests;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Replaces inline stripped thumbnails with bounded Telegram profile photos. */
final class AvatarLoader {
    private static final byte[] JPEG_HEADER = Base64.decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDACgcHiMeGSgjISMtKygwPGRBPDc3PHtYXUlkkYCZlo+AjIqgtObDoKrarYqMyP/L2u71////m8H////6/+b9//j/2wBDASstLTw1PHZBQXb4pYyl+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj/wAARCAAeACgDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwA=",
            Base64.NO_WRAP);
    private final HandlerThread worker = new HandlerThread("tggb-avatars");
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler work;
    private final TelegramService.LocalBinder service;
    private final AvatarDiskCache diskCache;
    private final ArrayDeque<Job> remoteJobs = new ArrayDeque<Job>();
    private final int size;
    private final Drawable placeholder;
    private final HashSet<Long> requested = new HashSet<Long>();
    private final LinkedHashMap<Long, Bitmap> cache = new LinkedHashMap<Long, Bitmap>(20, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<Long, Bitmap> eldest) { return size() > 20; }
    };
    private volatile boolean paused;
    private volatile boolean stopped;
    private volatile int mainDcId;
    private volatile MtProtoClient mediaClient;
    private Job activeRemote;
    private int mediaDcId;
    private boolean mediaStarting;
    private boolean mediaReady;
    private int rows, binds, hits, misses, inlineDecodes, realDecodes, stale, downloadErrors, migrate;

    AvatarLoader(Context context, TelegramService.LocalBinder service) {
        this.service = service;
        diskCache = new AvatarDiskCache(context);
        placeholder = context.getApplicationContext().getResources().getDrawable(R.drawable.ic_contact_picture);
        size = (int) (48 * context.getResources().getDisplayMetrics().density + 0.5f);
        worker.start(); work = new Handler(worker.getLooper());
    }

    void rowCreated() { rows++; }

    void bind(final ImageView view, final DialogSummary item) {
        binds++;
        if (item.avatarKey == 0) {
            view.setTag(null); view.setImageDrawable(placeholder); return;
        }
        final Long key = Long.valueOf(item.avatarKey);
        final WeakReference<ImageView> target = new WeakReference<ImageView>(view);
        view.setTag(key);
        Bitmap ready = cache.get(key);
        if (ready != null) { hits++; view.setImageBitmap(ready); }
        else { misses++; view.setImageDrawable(placeholder); }
        if (paused || stopped || !requested.add(key)) return;
        work.post(new Runnable() { public void run() {
            if (stopped) return;
            Bitmap saved = diskCache.get(item.avatarKey, size);
            if (saved != null) { publish(key, target, saved, true); return; }
            Bitmap preview = item.strippedThumb == null ? null : decode(item.strippedThumb, size);
            if (preview != null) publish(key, target, preview, false);
            Job job = new Job(item, key, target, item.photoDcId);
            if (job.dcId != 0 && job.dcId != mainDcId) enqueueRemote(job, false);
            else sendMainPhoto(job);
        }});
    }

    void setPaused(boolean value) { paused = value; }
    void setMainDcId(int value) { mainDcId = value; }

    void shutdown() {
        stopped = true;
        if (mediaClient != null) mediaClient.stop();
        worker.quit();
        logStats();
    }

    private void sendPhoto(final MtProtoClient target, final Job job, final boolean remote) {
        try {
            target.send(MtProtoRequests.profilePhoto(job.item.peerKey, job.item.peerAccessHash,
                    job.item.avatarKey), new Callback<byte[]>() {
                public void onSuccess(final byte[] body) { work.post(new Runnable() { public void run() {
                    if (stopped) return;
                    try { acceptPhoto(job, body, remote); }
                    catch (Throwable error) { handlePhotoError(job, error, remote); }
                }}); }
                public void onError(final Throwable error) { work.post(new Runnable() { public void run() {
                    if (!stopped) handlePhotoError(job, error, remote);
                }}); }
            });
        } catch (Throwable error) { handlePhotoError(job, error, remote); }
    }

    private void sendMainPhoto(final Job job) {
        try {
            service.send(MtProtoRequests.profilePhoto(job.item.peerKey, job.item.peerAccessHash,
                    job.item.avatarKey), new Callback<byte[]>() {
                public void onSuccess(final byte[] body) { work.post(new Runnable() { public void run() {
                    if (stopped) return;
                    try { acceptPhoto(job, body, false); }
                    catch (Throwable error) { handlePhotoError(job, error, false); }
                }}); }
                public void onError(final Throwable error) { work.post(new Runnable() { public void run() {
                    if (!stopped) handlePhotoError(job, error, false);
                }}); }
            });
        } catch (Throwable error) { handlePhotoError(job, error, false); }
    }

    private void acceptPhoto(Job job, byte[] body, boolean remote) throws java.io.IOException {
        byte[] bytes = MtProtoRequests.profilePhotoBytes(body);
        Bitmap bitmap = decodeImage(bytes, size);
        if (bitmap == null) throw new java.io.IOException("Profile photo decode failed");
        diskCache.put(job.item.avatarKey, bytes);
        publish(job.key, job.target, bitmap, true);
        if (remote) finishRemote();
    }

    private void handlePhotoError(Job job, Throwable error, boolean remote) {
        int movedDc = MtProtoRequests.fileMigrateDc(error);
        if (movedDc != 0 && job.migrations++ == 0) {
            job.dcId = movedDc;
            noteMigration();
            if (remote) activeRemote = null;
            enqueueRemote(job, true);
            return;
        }
        logDownloadFailure(error);
        if (remote) finishRemote();
    }

    private void enqueueRemote(Job job, boolean first) {
        if (first) remoteJobs.addFirst(job); else remoteJobs.addLast(job);
        drainRemote();
    }

    private void drainRemote() {
        if (stopped || activeRemote != null || mediaStarting || remoteJobs.isEmpty()) return;
        Job next = remoteJobs.peekFirst();
        if (mediaReady && mediaClient != null && mediaDcId == next.dcId) {
            activeRemote = remoteJobs.removeFirst();
            sendPhoto(mediaClient, activeRemote, true);
            return;
        }
        if (mediaClient != null) mediaClient.stop();
        mediaClient = null; mediaReady = false;
        startMedia(next.dcId);
    }

    private void startMedia(final int dcId) {
        mediaStarting = true; mediaDcId = dcId;
        service.send(MtProtoRequests.authExportAuthorization(dcId), new Callback<byte[]>() {
            public void onSuccess(final byte[] body) { work.post(new Runnable() { public void run() {
                try {
                    final MtProtoRequests.ExportedAuthorization exported =
                            MtProtoRequests.exportedAuthorization(body);
                    final MtProtoClient candidate = new MtProtoClient(null, null);
                    mediaClient = candidate;
                    candidate.connectHandshake(MainActivity.host(dcId), 443,
                            new MtProtoHandshakeEngine(MainActivity.rsaKeys(), dcId),
                            new Callback<MtProtoHandshakeEngine.Result>() {
                        public void onSuccess(MtProtoHandshakeEngine.Result ignored) {
                            candidate.sendInitConnection(MainActivity.LAYER, BuildConfig.TELEGRAM_API_ID,
                                    Build.MODEL, Build.VERSION.RELEASE, BuildConfig.VERSION_NAME,
                                    MtProtoRequests.authImportAuthorization(
                                            exported.id, exported.bytes), new Callback<byte[]>() {
                                public void onSuccess(final byte[] imported) { work.post(new Runnable() { public void run() {
                                    try {
                                        if (!MtProtoRequests.isAuthorization(imported))
                                            throw new java.io.IOException("Media authorization rejected");
                                        mediaStarting = false; mediaReady = true;
                                        Log.d("TGGB", "avatar media authorized dc=" + dcId);
                                        drainRemote();
                                    } catch (Throwable error) { failMedia(error); }
                                }}); }
                                public void onError(final Throwable error) { work.post(new Runnable() { public void run() {
                                    failMedia(error);
                                }}); }
                            });
                        }
                        public void onError(final Throwable error) { work.post(new Runnable() { public void run() {
                            failMedia(error);
                        }}); }
                    });
                } catch (Throwable error) { failMedia(error); }
            }}); }
            public void onError(final Throwable error) { work.post(new Runnable() { public void run() {
                failMedia(error);
            }}); }
        });
    }

    private void failMedia(Throwable error) {
        int failedDc = mediaDcId;
        mediaStarting = false; mediaReady = false;
        if (mediaClient != null) mediaClient.stop();
        mediaClient = null;
        for (Iterator<Job> jobs = remoteJobs.iterator(); jobs.hasNext(); )
            if (jobs.next().dcId == failedDc) jobs.remove();
        logDownloadFailure(error);
        drainRemote();
    }

    private void finishRemote() {
        activeRemote = null;
        drainRemote();
    }

    private void noteMigration() {
        main.post(new Runnable() { public void run() { migrate++; logStats(); }});
    }

    private void publish(final Long key, final WeakReference<ImageView> target,
                         final Bitmap bitmap, final boolean real) {
        main.post(new Runnable() { public void run() {
            if (stopped) { if (bitmap != null) bitmap.recycle(); logStats(); return; }
            if (real) realDecodes++; else inlineDecodes++;
            cache.put(key, bitmap);
            ImageView view = target.get();
            if (view != null && key.equals(view.getTag())) view.setImageBitmap(bitmap); else stale++;
            logStats();
        }});
    }

    private void logDownloadFailure(final Throwable error) {
        main.post(new Runnable() { public void run() {
            if (stopped) return;
            downloadErrors++;
            Log.d("TGGB", "avatar download failed type=" + error.getClass().getSimpleName()
                    + " migrate=" + (MtProtoRequests.fileMigrateDc(error) != 0));
            logStats();
        }});
    }

    void logStats() {
        Log.d("TGGB", "avatar stats rows=" + rows + " binds=" + binds + " hits=" + hits
                + " misses=" + misses + " inlineDecoded=" + inlineDecodes
                + " realDecoded=" + realDecodes + " downloadErrors=" + downloadErrors
                + " migrate=" + migrate + " stale=" + stale + " cache=" + cache.size()
                + " diskHits=" + diskCache.hits() + " diskWrites=" + diskCache.writes());
    }

    static Bitmap decode(byte[] stripped, int size) {
        if (stripped.length < 3 || stripped[1] == 0 || stripped[2] == 0) return null;
        try {
            int length = JPEG_HEADER.length + stripped.length - 3 + 2;
            byte[] jpeg = new byte[length];
            System.arraycopy(JPEG_HEADER, 0, jpeg, 0, JPEG_HEADER.length);
            System.arraycopy(stripped, 3, jpeg, JPEG_HEADER.length, stripped.length - 3);
            jpeg[164] = stripped[1]; jpeg[166] = stripped[2];
            jpeg[length - 2] = (byte) 0xff; jpeg[length - 1] = (byte) 0xd9;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
            if (decoded == null || decoded.getWidth() == size && decoded.getHeight() == size) return decoded;
            Bitmap scaled = Bitmap.createScaledBitmap(decoded, size, size, true);
            decoded.recycle(); return scaled;
        } catch (Throwable ignored) { return null; }
    }

    private static Bitmap decodeImage(byte[] bytes, int size) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (decoded == null || decoded.getWidth() == size && decoded.getHeight() == size) return decoded;
        Bitmap scaled = Bitmap.createScaledBitmap(decoded, size, size, true);
        decoded.recycle(); return scaled;
    }

    private static final class Job {
        final DialogSummary item;
        final Long key;
        final WeakReference<ImageView> target;
        int dcId;
        int migrations;

        Job(DialogSummary item, Long key, WeakReference<ImageView> target, int dcId) {
            this.item = item; this.key = key; this.target = target; this.dcId = dcId;
        }
    }
}
