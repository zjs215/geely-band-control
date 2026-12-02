package com.mario.lynkband.watch;

import android.graphics.Bitmap;
import android.util.AtomicFile;

import com.mario.lynkband.transport.WatchPhotoWire;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A single validated thumbnail. Both operations run on the link worker. */
final class WatchPhotoCache {
    record Entry(String vehicle, String id, Bitmap bitmap) {}
    private static final int MAX_RECORD = WatchPhotoWire.HD_BYTES * 2;
    private final AtomicFile file;

    WatchPhotoCache(File directory) {
        file = new AtomicFile(new File(directory, "last-vehicle-photo.json"));
    }

    Entry read(String phone) {
        synchronized (WatchPhotoCache.class) {
            try (FileInputStream input = file.openRead()) {
                long length = input.getChannel().size();
                if (length <= 0 || length > MAX_RECORD) return null;
                byte[] bytes = new byte[(int) length];
                new java.io.DataInputStream(input).readFully(bytes);
                JSONObject record = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                String vehicle = record.getString("vehicle");
                if (!phone.equals(record.getString("phone")) || vehicle.trim().isEmpty()) return null;
                Bitmap bitmap = WatchPhoto.decode(record);
                return bitmap == null ? null : new Entry(vehicle, record.getString("carPhotoId"), bitmap);
            } catch (IOException | JSONException invalid) { return null; }
        }
    }

    void write(String phone, String vehicle, String id, String encoded) {
        if (vehicle.trim().isEmpty() || encoded.isEmpty()) return;
        synchronized (WatchPhotoCache.class) {
            FileOutputStream output = null;
            try {
                byte[] bytes = new JSONObject().put("phone", phone).put("vehicle", vehicle)
                        .put("carPhotoId", id).put("carPhoto", encoded).toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_RECORD) return;
                output = file.startWrite();
                output.write(bytes);
                file.finishWrite(output);
            } catch (IOException | JSONException failure) {
                if (output != null) file.failWrite(output);
            }
        }
    }
}
