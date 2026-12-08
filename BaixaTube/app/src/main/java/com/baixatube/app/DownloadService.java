package com.baixatube.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Serviço em primeiro plano: baixa, junta/converte e salva na galeria, mesmo com o app fechado. */
public class DownloadService extends Service {

    static final class Job {
        final int id;
        final String title;
        final DownloadOption option;
        final long durationUs;
        volatile boolean cancelled;

        Job(int id, String title, DownloadOption option, long durationUs) {
            this.id = id;
            this.title = title;
            this.option = option;
            this.durationUs = durationUs;
        }
    }

    interface Listener {
        void onUpdate(String text, int percent, boolean finished);
    }

    private static final String CHANNEL = "downloads";
    private static final String ACTION_CANCEL = "com.baixatube.app.CANCEL";
    private static final AtomicInteger NEXT_ID = new AtomicInteger(100);
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile Job pending;
    private static volatile Job current;
    private static volatile Listener listener;
    private static final AtomicInteger queued = new AtomicInteger();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private NotificationManager nm;

    static void setListener(Listener l) {
        listener = l;
    }

    static void enqueue(Context ctx, String title, DownloadOption option, long durationUs) {
        pending = new Job(NEXT_ID.getAndIncrement(), title, option, durationUs);
        Intent i = new Intent(ctx, DownloadService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            Job c = current;
            if (c != null) c.cancelled = true;
            return START_NOT_STICKY;
        }
        Notification n = build("Preparando download…", 0, true, true);
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, n);

        final Job job = pending;
        pending = null;
        if (job != null) {
            queued.incrementAndGet();
            EXECUTOR.execute(() -> {
                current = job;
                try {
                    run(job);
                } finally {
                    current = null;
                    if (queued.decrementAndGet() == 0) MAIN.post(() -> {
                        if (queued.get() == 0) {
                            stopForeground(STOP_FOREGROUND_REMOVE);
                            stopSelf();
                        }
                    });
                }
            });
        }
        return START_NOT_STICKY;
    }

    private Notification build(String text, int percent, boolean indeterminate, boolean ongoing) {
        Notification.Builder b = new Notification.Builder(this, CHANNEL);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        b.setSmallIcon(ongoing ? android.R.drawable.stat_sys_download : android.R.drawable.stat_sys_download_done)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true);
        if (ongoing) {
            b.setProgress(100, percent, indeterminate);
            Intent cancel = new Intent(this, DownloadService.class).setAction(ACTION_CANCEL);
            PendingIntent cpi = PendingIntent.getService(this, 1, cancel, PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(null, "Cancelar", cpi).build());
        } else b.setAutoCancel(true);
        return b.build();
    }

    private long lastUi;

    private void report(String text, int percent, boolean indeterminate) {
        long now = System.currentTimeMillis();
        if (now - lastUi < 400 && percent < 100) return;
        lastUi = now;
        nm.notify(1, build(text, percent, indeterminate, true));
        Listener l = listener;
        if (l != null) MAIN.post(() -> l.onUpdate(text, percent, false));
    }

    private void finish(Job job, String text) {
        nm.notify(job.id, build(text, 100, false, false));
        Listener l = listener;
        if (l != null) MAIN.post(() -> l.onUpdate(text, 100, true));
    }

    private void run(Job job) {
        DownloadOption o = job.option;
        File dir = new File(getCacheDir(), "dl" + job.id);
        dir.mkdirs();
        try {
            File result;
            if (o.kind == DownloadOption.Kind.VIDEO) {
                long total = o.video.contentLength + o.audio.contentLength;
                long[] done = {0};
                Downloader.Progress dp = progress(job, done, total, "Baixando");
                File v = new File(dir, "v");
                File a = new File(dir, "a");
                Downloader.download(o.video, v, dp);
                Downloader.download(o.audio, a, dp);
                result = new File(dir, "out." + o.extension());
                MediaTools.mux(v, a, result, o.webm(), job.durationUs, fraction(job, "Juntando vídeo e áudio"));
                v.delete();
                a.delete();
            } else {
                long[] done = {0};
                File a = new File(dir, "a");
                Downloader.download(o.audio, a, progress(job, done, o.audio.contentLength, "Baixando áudio"));
                if (o.kind == DownloadOption.Kind.MP3) {
                    result = new File(dir, "out.mp3");
                    MediaTools.toMp3(a, result, o.mp3Kbps, fraction(job, "Convertendo para MP3"));
                    a.delete();
                } else result = a;
            }
            report("Salvando…", 100, true);
            String where = save(result, job.title, o);
            finish(job, "Concluído: " + job.title + " (" + where + ")");
        } catch (Exception e) {
            finish(job, job.cancelled ? "Download cancelado" : "Erro: " + e.getMessage());
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    private Downloader.Progress progress(Job job, long[] done, long total, String label) {
        return new Downloader.Progress() {
            @Override
            public void onBytes(long added) {
                done[0] += added;
                int pct = total > 0 ? (int) (done[0] * 100 / total) : 0;
                report(label + "… " + pct + "%  (" + DownloadOption.size(done[0]) + " de " + DownloadOption.size(total) + ")", pct, false);
            }

            @Override
            public boolean cancelled() {
                return job.cancelled;
            }
        };
    }

    private MediaTools.Progress fraction(Job job, String label) {
        return new MediaTools.Progress() {
            @Override
            public void onFraction(float f) {
                int pct = (int) (f * 100);
                report(label + "… " + pct + "%", pct, false);
            }

            @Override
            public boolean cancelled() {
                return job.cancelled;
            }
        };
    }

    /** Copia para Filmes/BaixaTube ou Música/BaixaTube, visível na galeria e no player. */
    private String save(File file, String title, DownloadOption o) throws IOException {
        String name = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.length() > 120) name = name.substring(0, 120);
        if (name.isEmpty()) name = "video";
        String fileName = name + "." + o.extension();
        boolean isVideo = o.kind == DownloadOption.Kind.VIDEO;
        String folder = (isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC) + "/BaixaTube";

        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            Uri collection = isVideo
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, o.mimeType());
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = cr.insert(collection, cv);
            if (uri == null) throw new IOException("Não foi possível criar o arquivo");
            try (InputStream in = new FileInputStream(file); OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException("Sem acesso ao armazenamento");
                copy(in, out);
            } catch (IOException e) {
                cr.delete(uri, null, null);
                throw e;
            }
            cv.clear();
            cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
        } else {
            File dest = new File(Environment.getExternalStoragePublicDirectory(
                    isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC), "BaixaTube");
            dest.mkdirs();
            File target = new File(dest, fileName);
            for (int i = 2; target.exists(); i++) target = new File(dest, name + " (" + i + ")." + o.extension());
            try (InputStream in = new FileInputStream(file); OutputStream out = new FileOutputStream(target)) {
                copy(in, out);
            }
            MediaScannerConnection.scanFile(this, new String[]{target.getPath()}, null, null);
        }
        return folder;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
