package com.mx.gingergram.avatar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Small single-worker disk cache keyed by Telegram profile photo ID. */
public final class AvatarDiskCache {
    private static final int MAX_FILES = 256;
    private final File directory;
    private int hits;
    private int writes;

    public AvatarDiskCache(Context context) {
        directory = new File(context.getApplicationContext().getCacheDir(), "avatars");
    }

    public Bitmap get(long photoId, int size) {
        File file = file(photoId);
        if (!file.isFile()) return null;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), options);
        if (decoded == null) { file.delete(); return null; }

        hits++;
        file.setLastModified(System.currentTimeMillis());
        if (decoded.getWidth() == size && decoded.getHeight() == size) return decoded;
        Bitmap scaled = Bitmap.createScaledBitmap(decoded, size, size, true);
        decoded.recycle();
        return scaled;
    }

    public void put(long photoId, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        if (!directory.isDirectory() && !directory.mkdirs()) return;

        File target = file(photoId);
        if (target.isFile()) return;
        File temporary = new File(target.getPath() + ".tmp");
        FileOutputStream output = null;
        try {
            output = new FileOutputStream(temporary);
            output.write(bytes);
            output.close();
            output = null;
            if (temporary.renameTo(target)) { writes++; trim(); }
        } catch (IOException error) {
            Log.d("TGGB", "avatar cache write failed type="
                    + error.getClass().getSimpleName());
        } finally {
            if (output != null) try { output.close(); } catch (IOException ignored) { }
            temporary.delete();
        }
    }

    public int hits() { return hits; }
    public int writes() { return writes; }

    private File file(long photoId) {
        return new File(directory, Long.toHexString(photoId) + ".jpg");
    }

    private void trim() {
        File[] files = directory.listFiles();
        if (files == null || files.length <= MAX_FILES) return;
        File oldest = files[0];
        for (int i = 1; i < files.length; i++)
            if (files[i].lastModified() < oldest.lastModified()) oldest = files[i];
        oldest.delete();
    }
}
