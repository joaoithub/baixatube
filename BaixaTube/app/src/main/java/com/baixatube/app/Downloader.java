package com.baixatube.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Baixa um stream em partes (o YouTube limita a velocidade de pedidos únicos muito grandes). */
final class Downloader {
    interface Progress {
        void onBytes(long added);
        boolean cancelled();
    }

    private static final long CHUNK = 10L * 1024 * 1024;

    static void download(YouTube.Format f, File out, Progress p) throws IOException {
        long total = f.contentLength;
        long done = 0;
        byte[] buf = new byte[64 * 1024];
        try (FileOutputStream fos = new FileOutputStream(out)) {
            while (done < total) {
                if (p.cancelled()) throw new IOException("Cancelado");
                long end = Math.min(done + CHUNK, total) - 1;
                int attempt = 0;
                while (true) {
                    long got = 0;
                    try {
                        HttpURLConnection c = (HttpURLConnection) new URL(f.url + "&range=" + done + "-" + end).openConnection();
                        c.setRequestProperty("User-Agent", f.userAgent);
                        c.setConnectTimeout(15000);
                        c.setReadTimeout(30000);
                        int code = c.getResponseCode();
                        if (code != 200 && code != 206) {
                            c.disconnect();
                            throw new IOException("HTTP " + code);
                        }
                        try (InputStream in = c.getInputStream()) {
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                if (p.cancelled()) throw new IOException("Cancelado");
                                fos.write(buf, 0, n);
                                got += n;
                                p.onBytes(n);
                            }
                        }
                        c.disconnect();
                        if (got == 0) throw new IOException("Resposta vazia");
                        done += got;
                        break;
                    } catch (IOException e) {
                        if ("Cancelado".equals(e.getMessage())) throw e;
                        // descarta o que veio pela metade e tenta de novo
                        fos.getChannel().truncate(done);
                        fos.getChannel().position(done);
                        p.onBytes(-got);
                        if (++attempt >= 4) throw new IOException("Falha no download: " + e.getMessage(), e);
                        try {
                            Thread.sleep(1500L * attempt);
                        } catch (InterruptedException ie) {
                            throw new IOException("Interrompido");
                        }
                    }
                }
            }
        }
    }
}
