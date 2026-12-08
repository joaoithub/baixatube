package com.baixatube.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import com.baixatube.app.mp3.Mp3Encoder;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/** Junção de vídeo + áudio e conversão para MP3, usando só o que o Android já tem. */
final class MediaTools {
    interface Progress {
        void onFraction(float f);
        boolean cancelled();
    }

    private static int findTrack(MediaExtractor ex, String prefix) throws IOException {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        throw new IOException("Faixa " + prefix + " não encontrada");
    }

    /** Junta o vídeo e o áudio baixados separadamente num único arquivo (WebM ou MP4). */
    static void mux(File video, File audio, File out, boolean webm, long durationUs, Progress p) throws IOException {
        MediaExtractor ve = new MediaExtractor();
        MediaExtractor ae = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            ve.setDataSource(video.getPath());
            ae.setDataSource(audio.getPath());
            int vt = findTrack(ve, "video/");
            int at = findTrack(ae, "audio/");
            ve.selectTrack(vt);
            ae.selectTrack(at);
            MediaFormat vf = ve.getTrackFormat(vt);
            MediaFormat af = ae.getTrackFormat(at);

            muxer = new MediaMuxer(out.getPath(), webm
                    ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vi = muxer.addTrack(vf);
            int ai = muxer.addTrack(af);
            muxer.start();

            int size = 16 * 1024 * 1024;
            if (vf.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                size = Math.max(size, vf.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            ByteBuffer buf = ByteBuffer.allocateDirect(size);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean vDone = false, aDone = false;
            while (!vDone || !aDone) {
                if (p.cancelled()) throw new IOException("Cancelado");
                long vtime = vDone ? Long.MAX_VALUE : ve.getSampleTime();
                long atime = aDone ? Long.MAX_VALUE : ae.getSampleTime();
                if (vtime < 0) { vDone = true; continue; }
                if (atime < 0) { aDone = true; continue; }
                boolean useVideo = vtime <= atime;
                MediaExtractor ex = useVideo ? ve : ae;
                buf.clear();
                int n = ex.readSampleData(buf, 0);
                if (n < 0) {
                    if (useVideo) vDone = true; else aDone = true;
                    continue;
                }
                info.offset = 0;
                info.size = n;
                info.presentationTimeUs = useVideo ? vtime : atime;
                info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(useVideo ? vi : ai, buf, info);
                ex.advance();
                if (useVideo && durationUs > 0) p.onFraction(Math.min(1f, vtime / (float) durationUs));
            }
            muxer.stop();
        } finally {
            ve.release();
            ae.release();
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Decodifica o áudio (AAC/Opus) e recodifica em MP3 com o codificador próprio. */
    static void toMp3(File input, File out, int bitrateKbps, Progress p) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            ex.setDataSource(input.getPath());
            int t = findTrack(ex, "audio/");
            ex.selectTrack(t);
            MediaFormat fmt = ex.getTrackFormat(t);
            long durationUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            int inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int inCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            Pcm pcm = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEos = false, outEos = false;
            while (!outEos) {
                if (p.cancelled()) throw new IOException("Cancelado");
                if (!inEos) {
                    int ii = codec.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 10000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    inRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    inCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (oi >= 0) {
                    if (pcm == null) pcm = new Pcm(inRate, inCh, bitrateKbps, os);
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (info.size > 0 && ob != null) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ShortBuffer sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer();
                        pcm.feed(sb);
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if (durationUs > 0) p.onFraction(Math.min(1f, info.presentationTimeUs / (float) durationUs));
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEos = true;
                }
            }
            if (pcm != null) pcm.finish();
        } finally {
            ex.release();
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                codec.release();
            }
        }
    }

    /** Converte para estéreo/mono 16 bits na taxa certa e alimenta o codificador quadro a quadro. */
    private static final class Pcm {
        final int inCh, outCh, inRate, outRate;
        final Mp3Encoder enc;
        final OutputStream os;
        final short[] frame;
        int filled;
        // reamostragem linear (só usada se a taxa não for 32/44,1/48 kHz)
        double srcPos;
        short[] lastFrame;
        final short[] cur;

        Pcm(int inRate, int inCh, int kbps, OutputStream os) {
            this.inRate = inRate;
            this.inCh = inCh;
            this.outCh = Math.min(inCh, 2);
            this.outRate = (inRate == 44100 || inRate == 48000 || inRate == 32000) ? inRate : 44100;
            this.enc = new Mp3Encoder(outRate, outCh, kbps);
            this.os = os;
            this.frame = new short[enc.samplesPerFrame() * outCh];
            this.cur = new short[outCh];
            this.lastFrame = new short[outCh];
        }

        void feed(ShortBuffer sb) throws IOException {
            while (sb.remaining() >= inCh) {
                // mixagem para até 2 canais
                if (inCh <= 2) {
                    for (int c = 0; c < inCh; c++) cur[c] = sb.get();
                } else {
                    int l = 0, r = 0;
                    for (int c = 0; c < inCh; c++) {
                        int s = sb.get();
                        if (c % 2 == 0) l += s; else r += s;
                    }
                    cur[0] = clamp(l / ((inCh + 1) / 2));
                    cur[1] = clamp(r / (inCh / 2));
                }
                if (outRate == inRate) push(cur);
                else {
                    double step = (double) inRate / outRate;
                    while (srcPos < 1.0) {
                        short[] o = new short[outCh];
                        for (int c = 0; c < outCh; c++)
                            o[c] = (short) (lastFrame[c] + (cur[c] - lastFrame[c]) * srcPos);
                        push(o);
                        srcPos += step;
                    }
                    srcPos -= 1.0;
                    System.arraycopy(cur, 0, lastFrame, 0, outCh);
                }
            }
        }

        private void push(short[] s) throws IOException {
            for (int c = 0; c < outCh; c++) frame[filled++] = s[c];
            if (filled == frame.length) {
                os.write(enc.encodeFrame(frame));
                filled = 0;
            }
        }

        void finish() throws IOException {
            if (filled > 0) {
                for (int i = filled; i < frame.length; i++) frame[i] = 0;
                os.write(enc.encodeFrame(frame));
                filled = 0;
            }
        }

        private static short clamp(int v) {
            return (short) Math.max(-32768, Math.min(32767, v));
        }
    }
}
