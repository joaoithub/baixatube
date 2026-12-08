package com.baixatube.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Uma opção de download mostrada na tela (resolução de vídeo, M4A ou MP3). */
final class DownloadOption {
    enum Kind { VIDEO, AUDIO, MP3 }

    final Kind kind;
    final YouTube.Format video;
    final YouTube.Format audio;
    final int mp3Kbps;
    final String label;

    private DownloadOption(Kind kind, YouTube.Format video, YouTube.Format audio, int mp3Kbps, String label) {
        this.kind = kind;
        this.video = video;
        this.audio = audio;
        this.mp3Kbps = mp3Kbps;
        this.label = label;
    }

    boolean webm() {
        return video != null && "webm".equals(video.container);
    }

    String extension() {
        switch (kind) {
            case VIDEO: return webm() ? "webm" : "mp4";
            case AUDIO: return "m4a";
            default: return "mp3";
        }
    }

    String mimeType() {
        switch (kind) {
            case VIDEO: return webm() ? "video/webm" : "video/mp4";
            case AUDIO: return "audio/mp4";
            default: return "audio/mpeg";
        }
    }

    static List<DownloadOption> build(YouTube.VideoInfo info) {
        YouTube.Format opus = null, m4a = null;
        for (YouTube.Format f : info.formats) {
            if (!f.isAudio()) continue;
            if (f.container.equals("webm") && f.codec.startsWith("opus")) {
                if (opus == null || f.bitrate > opus.bitrate) opus = f;
            } else if (f.container.equals("mp4") && f.codec.startsWith("mp4a")) {
                if (m4a == null || f.bitrate > m4a.bitrate) m4a = f;
            }
        }

        List<DownloadOption> list = new ArrayList<>();
        // melhor vídeo para cada altura: VP9 (WebM) junta com Opus, H.264 (MP4) junta com AAC
        List<Integer> heights = new ArrayList<>();
        for (YouTube.Format f : info.formats)
            if (f.isVideo() && !heights.contains(f.height)) heights.add(f.height);
        heights.sort((a, b) -> b - a);
        for (int h : heights) {
            YouTube.Format bestVp9 = null, bestAvc = null;
            for (YouTube.Format f : info.formats) {
                if (!f.isVideo() || f.height != h) continue;
                if (f.container.equals("webm") && f.codec.startsWith("vp")) {
                    if (better(f, bestVp9)) bestVp9 = f;
                } else if (f.container.equals("mp4") && f.codec.startsWith("avc")) {
                    if (better(f, bestAvc)) bestAvc = f;
                }
            }
            YouTube.Format v = null, a = null;
            if (bestVp9 != null && opus != null) { v = bestVp9; a = opus; }
            else if (bestAvc != null && m4a != null) { v = bestAvc; a = m4a; }
            if (v == null) continue;
            String name = h + "p" + (v.fps > 30 ? String.valueOf(v.fps) : "");
            if (h >= 2160) name += " (4K)";
            else if (h >= 1440) name += " (2K)";
            else if (h >= 1080) name += " (Full HD)";
            String label = name + "  •  " + v.container.toUpperCase(Locale.ROOT) + "  •  " + size(v.contentLength + a.contentLength);
            list.add(new DownloadOption(Kind.VIDEO, v, a, 0, label));
        }
        YouTube.Format src = m4a != null ? m4a : opus;
        if (src != null) {
            list.add(new DownloadOption(Kind.MP3, null, src, 320, "MP3 320 kbps  •  melhor qualidade"));
            list.add(new DownloadOption(Kind.MP3, null, src, 192, "MP3 192 kbps"));
            list.add(new DownloadOption(Kind.MP3, null, src, 128, "MP3 128 kbps  •  arquivo menor"));
        }
        if (m4a != null)
            list.add(new DownloadOption(Kind.AUDIO, null, m4a, 0, "Áudio M4A original  •  " + size(m4a.contentLength)));
        return list;
    }

    private static boolean better(YouTube.Format f, YouTube.Format cur) {
        if (cur == null) return true;
        if (f.fps != cur.fps) return f.fps > cur.fps;
        return f.bitrate > cur.bitrate;
    }

    static String size(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024 * 1024));
        return String.format(Locale.ROOT, "%.0f MB", Math.max(1, bytes / (1024.0 * 1024)));
    }
}
