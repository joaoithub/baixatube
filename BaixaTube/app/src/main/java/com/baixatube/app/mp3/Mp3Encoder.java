package com.baixatube.app.mp3;

import java.util.Arrays;

/**
 * Codificador MP3 (MPEG-1 Layer III) em Java puro, sem bibliotecas nativas.
 * Port do encoder "shine" 3.1.1 (LGPL-2.0), aritmética de ponto fixo.
 * Aceita 44100, 48000 ou 32000 Hz, mono ou estéreo, PCM 16 bits.
 */
public final class Mp3Encoder {
    private static final int GRANULE = 576;
    private static final int HAN = 512;
    private static final int[] SAMPLERATES = {44100, 48000, 32000};
    private static final int[] BITRATES = {-1, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, -1};

    private static final double PI = 3.14159265358979;
    private static final double PI36 = 0.087266462599717;
    private static final double PI64 = 0.049087385212;
    private static final double GAIN_FIX = 1.0 / 1.1248;

    private static final int[] CA = new int[8];
    private static final int[] CS = new int[8];

    static {
        double[] c = {-0.6, -0.535, -0.33, -0.185, -0.095, -0.041, -0.0142, -0.0037};
        for (int i = 0; i < 8; i++) {
            CA[i] = (int) (c[i] / Math.sqrt(1.0 + c[i] * c[i]) * 0x7fffffff);
            CS[i] = (int) (1.0 / Math.sqrt(1.0 + c[i] * c[i]) * 0x7fffffff);
        }
    }

    private static final class GrInfo {
        int part2_3_length, big_values, count1, global_gain, scalefac_compress;
        final int[] table_select = new int[3];
        int region0_count, region1_count, preflag, scalefac_scale, count1table_select;
        int part2_length, address1, address2, address3, quantizerStepSize;
    }

    private final int channels;
    private final int srIndex;
    private final int brIndex;
    private final int mode;
    private final int sideinfoLen;
    private final int wholeSlots;
    private final double fracSlots;
    private double slotLag;
    private int padding;
    private int meanBits;
    private int resvSize;
    private int resvDrain;

    private final int[][] fl = new int[32][64];
    private final int[][] x = new int[2][HAN];
    private final int[] off = new int[2];
    private final int[][] cosL = new int[18][36];
    private final double[] steptab = new double[128];
    private final int[] steptabi = new int[128];
    private final int[] int2idx = new int[10000];

    private final int[][][][] sb = new int[2][3][18][32];
    private final int[][][] mdctFreq = new int[2][2][GRANULE];
    private final int[][][] enc = new int[2][2][GRANULE];
    private final GrInfo[][] gi = new GrInfo[2][2];

    private int[] xr;
    private final int[] xrabs = new int[GRANULE];
    private int xrmax;

    private final int[] y = new int[64];
    private final int[] mdctIn = new int[36];
    private final BitWriter bs = new BitWriter();

    private short[] pcm;
    private final int[] pos = new int[2];
    private int stride;

    public Mp3Encoder(int sampleRate, int channels, int bitrateKbps) {
        int sr = -1;
        for (int i = 0; i < 3; i++) if (SAMPLERATES[i] == sampleRate) sr = i;
        int br = -1;
        for (int i = 0; i < 16; i++) if (BITRATES[i] == bitrateKbps) br = i;
        if (sr < 0) throw new IllegalArgumentException("Taxa de amostragem não suportada: " + sampleRate);
        if (br < 0) throw new IllegalArgumentException("Bitrate não suportado: " + bitrateKbps);
        if (channels != 1 && channels != 2) throw new IllegalArgumentException("Canais: " + channels);
        this.channels = channels;
        this.srIndex = sr;
        this.brIndex = br;
        this.mode = channels == 2 ? 0 : 3;
        for (int g = 0; g < 2; g++) for (int c = 0; c < 2; c++) gi[g][c] = new GrInfo();

        for (int i = 0; i < 32; i++)
            for (int j = 0; j < 64; j++) {
                double f = 1e9 * Math.cos((double) ((2 * i + 1) * (16 - j)) * PI64);
                f = f >= 0 ? Math.floor(f + 0.5) : Math.ceil(f - 0.5);
                // GAIN_FIX compensa o ganho de +1 dB do shine original (medido: 1,1248x)
                fl[i][j] = (int) (f * (0x7fffffff * 1e-9) * GAIN_FIX);
            }
        for (int m = 0; m < 18; m++)
            for (int k = 0; k < 36; k++)
                cosL[m][k] = (int) (Math.sin(PI36 * (k + 0.5)) * Math.cos((PI / 72) * (2 * k + 19) * (2 * m + 1)) * 0x7fffffff);
        for (int i = 0; i < 128; i++) {
            steptab[i] = Math.pow(2.0, (double) (127 - i) / 4);
            if (steptab[i] * 2 > 0x7fffffff) steptabi[i] = 0x7fffffff;
            else steptabi[i] = (int) (steptab[i] * 2 + 0.5);
        }
        for (int i = 0; i < 10000; i++)
            int2idx[i] = (int) (Math.sqrt(Math.sqrt((double) i) * (double) i) - 0.0946 + 0.5);

        double avgSlots = (2.0 * GRANULE / sampleRate) * (1000.0 * bitrateKbps / 8.0);
        wholeSlots = (int) avgSlots;
        fracSlots = avgSlots - wholeSlots;
        slotLag = -fracSlots;
        sideinfoLen = 8 * (channels == 1 ? 4 + 17 : 4 + 32);
    }

    /** Amostras por canal em cada quadro. */
    public int samplesPerFrame() {
        return 2 * GRANULE;
    }

    /** Codifica um quadro (1152 amostras por canal, intercaladas). */
    public byte[] encodeFrame(short[] interleaved) {
        pcm = interleaved;
        stride = channels;
        pos[0] = 0;
        pos[1] = 1;
        if (fracSlots != 0) {
            padding = slotLag <= fracSlots - 1.0 ? 1 : 0;
            slotLag += padding - fracSlots;
        } else padding = 0;
        int bitsPerFrame = 8 * (wholeSlots + padding);
        meanBits = (bitsPerFrame - sideinfoLen) / 2;
        mdctSub();
        iterationLoop();
        formatBitstream();
        return bs.take();
    }

    // ---------------- banco de filtros ----------------

    private static int mul(int a, int b) {
        return (int) (((long) a * (long) b) >> 32);
    }

    private static int mulr(int a, int b) {
        return (int) (((long) a * (long) b + 0x80000000L) >> 32);
    }

    private void windowFilter(int ch, int[] s) {
        int[] xc = x[ch];
        int o = off[ch];
        for (int i = 31; i >= 0; i--) {
            xc[i + o] = ((int) pcm[pos[ch]]) << 16;
            pos[ch] += stride;
        }
        int[] ew = Tables.ENWINDOW;
        for (int i = 63; i >= 0; i--) {
            int v = 0;
            for (int k = 0; k < 8; k++)
                v += mul(xc[(o + i + (k << 6)) & (HAN - 1)], ew[i + (k << 6)]);
            y[i] = v;
        }
        off[ch] = (o + 480) & (HAN - 1);
        for (int i = 31; i >= 0; i--) {
            int[] f = fl[i];
            int v = 0;
            for (int j = 0; j < 64; j++) v += mul(f[j], y[j]);
            s[i] = v;
        }
    }

    private void mdctSub() {
        for (int ch = channels - 1; ch >= 0; ch--) {
            for (int gr = 0; gr < 2; gr++) {
                int[] me = mdctFreq[ch][gr];
                int[][] cur = sb[ch][gr + 1];
                int[][] prev = sb[ch][gr];
                for (int k = 0; k < 18; k += 2) {
                    windowFilter(ch, cur[k]);
                    windowFilter(ch, cur[k + 1]);
                    for (int band = 1; band < 32; band += 2) cur[k + 1][band] = -cur[k + 1][band];
                }
                for (int band = 0; band < 32; band++) {
                    for (int k = 0; k < 18; k++) {
                        mdctIn[k] = prev[k][band];
                        mdctIn[k + 18] = cur[k][band];
                    }
                    for (int k = 0; k < 18; k++) {
                        int[] c = cosL[k];
                        int vm = 0;
                        for (int j = 0; j < 36; j++) vm += mul(mdctIn[j], c[j]);
                        me[band * 18 + k] = vm;
                    }
                    if (band != 0) {
                        for (int k = 0; k < 8; k++) {
                            int a = band * 18 + k;
                            int b = (band - 1) * 18 + 17 - k;
                            long are = me[a], aim = me[b];
                            int tre = (int) ((are * CS[k] - aim * CA[k]) >> 31);
                            me[b] = (int) ((are * CA[k] + aim * CS[k]) >> 31);
                            me[a] = tre;
                        }
                    }
                }
            }
            for (int k = 0; k < 18; k++) System.arraycopy(sb[ch][2][k], 0, sb[ch][0][k], 0, 32);
        }
    }

    // ---------------- quantização ----------------

    private void iterationLoop() {
        for (int ch = channels - 1; ch >= 0; ch--) {
            for (int gr = 0; gr < 2; gr++) {
                int[] ix = enc[ch][gr];
                xr = mdctFreq[ch][gr];
                xrmax = 0;
                for (int i = 0; i < GRANULE; i++) {
                    int a = Math.abs(xr[i]);
                    if (a < 0) a = Integer.MAX_VALUE;
                    xrabs[i] = a;
                    if (a > xrmax) xrmax = a;
                }
                GrInfo g = gi[gr][ch];
                int maxBits = Math.min(meanBits / channels, 4095);
                g.part2_3_length = 0;
                g.big_values = 0;
                g.count1 = 0;
                g.scalefac_compress = 0;
                g.table_select[0] = g.table_select[1] = g.table_select[2] = 0;
                g.region0_count = 0;
                g.region1_count = 0;
                g.part2_length = 0;
                g.preflag = 0;
                g.scalefac_scale = 0;
                g.count1table_select = 0;
                if (xrmax != 0) {
                    g.quantizerStepSize = binSearchStepSize(maxBits, ix, g);
                    g.part2_3_length = innerLoop(ix, maxBits, g);
                } else {
                    Arrays.fill(ix, 0);
                }
                resvSize += meanBits / channels - g.part2_3_length;
                g.global_gain = g.quantizerStepSize + 210;
            }
        }
        resvFrameEnd();
    }

    private void resvFrameEnd() {
        resvDrain = 0;
        if (channels == 2 && (meanBits & 1) != 0) resvSize += 1;
        int over = Math.max(resvSize, 0);
        resvSize -= over;
        int stuffing = over;
        int rem = resvSize % 8;
        if (rem != 0) {
            stuffing += rem;
            resvSize -= rem;
        }
        if (stuffing != 0) {
            GrInfo g0 = gi[0][0];
            if (g0.part2_3_length + stuffing < 4095) g0.part2_3_length += stuffing;
            else {
                for (int gr = 0; gr < 2 && stuffing > 0; gr++)
                    for (int ch = 0; ch < channels && stuffing > 0; ch++) {
                        GrInfo g = gi[gr][ch];
                        int extra = Math.min(4095 - g.part2_3_length, stuffing);
                        g.part2_3_length += extra;
                        stuffing -= extra;
                    }
                resvDrain = stuffing;
            }
        }
    }

    private int countAll(int[] ix, GrInfo g) {
        calcRunlen(ix, g);
        int bits = count1Bitcount(ix, g);
        subdivide(g);
        bigvTabSelect(ix, g);
        return bits + bigvBitcount(ix, g);
    }

    private int innerLoop(int[] ix, int maxBits, GrInfo g) {
        int bits;
        if (maxBits < 0) g.quantizerStepSize--;
        do {
            if (g.quantizerStepSize >= 0) {
                // passo máximo atingido: descarta coeficientes altos até caber
                quantize(ix, 0);
                bits = countAll(ix, g);
                int end = GRANULE;
                while (bits > maxBits && end > 0) {
                    ix[--end] = 0;
                    bits = countAll(ix, g);
                }
                g.quantizerStepSize = 0;
                return bits;
            }
            while (quantize(ix, ++g.quantizerStepSize) > 8192 && g.quantizerStepSize < 0) { }
            bits = countAll(ix, g);
        } while (bits > maxBits);
        return bits;
    }

    private int binSearchStepSize(int desired, int[] ix, GrInfo g) {
        int next = -120, count = 120;
        do {
            int half = count / 2;
            int bit;
            if (quantize(ix, next + half) > 8192) bit = 100000;
            else bit = countAll(ix, g);
            if (bit < desired) count = half;
            else {
                next += half;
                count -= half;
            }
        } while (count > 1);
        return next;
    }

    private int quantize(int[] ix, int stepsize) {
        int scalei = steptabi[stepsize + 127];
        if (mulr(xrmax, scalei) > 165140) return 16384;
        int max = 0;
        for (int i = 0; i < GRANULE; i++) {
            int ln = mulr(xrabs[i], scalei);
            int v;
            if (ln < 10000) v = int2idx[ln];
            else {
                double dbl = ((double) xrabs[i]) * steptab[stepsize + 127] * 4.656612875e-10;
                v = (int) Math.sqrt(Math.sqrt(dbl) * dbl);
            }
            ix[i] = v;
            if (max < v) max = v;
        }
        return max;
    }

    private static void calcRunlen(int[] ix, GrInfo g) {
        int i;
        for (i = GRANULE; i > 1; i -= 2)
            if (ix[i - 1] != 0 || ix[i - 2] != 0) break;
        g.count1 = 0;
        for (; i > 3; i -= 4)
            if (ix[i - 1] <= 1 && ix[i - 2] <= 1 && ix[i - 3] <= 1 && ix[i - 4] <= 1) g.count1++;
            else break;
        g.big_values = i >> 1;
    }

    private static int count1Bitcount(int[] ix, GrInfo g) {
        int sum0 = 0, sum1 = 0;
        int[] h0 = Tables.HT[32].hlen, h1 = Tables.HT[33].hlen;
        for (int i = g.big_values << 1, k = 0; k < g.count1; i += 4, k++) {
            int v = ix[i], w = ix[i + 1], xx = ix[i + 2], yy = ix[i + 3];
            int p = v + (w << 1) + (xx << 2) + (yy << 3);
            int sign = (v != 0 ? 1 : 0) + (w != 0 ? 1 : 0) + (xx != 0 ? 1 : 0) + (yy != 0 ? 1 : 0);
            sum0 += sign + h0[p];
            sum1 += sign + h1[p];
        }
        if (sum0 < sum1) {
            g.count1table_select = 0;
            return sum0;
        }
        g.count1table_select = 1;
        return sum1;
    }

    private static final int[][] SUBDV = {
            {0, 0}, {0, 0}, {0, 0}, {0, 0}, {0, 0}, {0, 1}, {1, 1}, {1, 1}, {1, 2}, {2, 2}, {2, 3}, {2, 3},
            {3, 4}, {3, 4}, {3, 4}, {4, 5}, {4, 5}, {4, 6}, {5, 6}, {5, 6}, {5, 7}, {6, 7}, {6, 7}};

    private void subdivide(GrInfo g) {
        if (g.big_values == 0) {
            g.region0_count = 0;
            g.region1_count = 0;
            g.address1 = g.address2 = g.address3 = 0;
            return;
        }
        int[] sfb = Tables.SFB_LONG[srIndex];
        int region = 2 * g.big_values;
        int anz = 0;
        while (sfb[anz] < region) anz++;
        int c;
        for (c = SUBDV[anz][0]; c != 0; c--) if (sfb[c + 1] <= region) break;
        g.region0_count = c;
        g.address1 = sfb[c + 1];
        int base = g.region0_count + 1;
        for (c = SUBDV[anz][1]; c != 0; c--) if (sfb[base + c + 1] <= region) break;
        g.region1_count = c;
        g.address2 = sfb[base + c + 1];
        g.address3 = region;
    }

    private void bigvTabSelect(int[] ix, GrInfo g) {
        g.table_select[0] = g.table_select[1] = g.table_select[2] = 0;
        if (g.address1 > 0) g.table_select[0] = chooseTable(ix, 0, g.address1);
        if (g.address2 > g.address1) g.table_select[1] = chooseTable(ix, g.address1, g.address2);
        if ((g.big_values << 1) > g.address2) g.table_select[2] = chooseTable(ix, g.address2, g.big_values << 1);
    }

    private static int chooseTable(int[] ix, int begin, int end) {
        int max = 0;
        for (int i = begin; i < end; i++) if (max < ix[i]) max = ix[i];
        if (max == 0) return 0;
        int choice0 = 0, choice1 = 0;
        if (max < 15) {
            for (int i = 1; i < 16; i++)
                if (Tables.HT[i].table != null && Tables.HT[i].xlen > max) {
                    choice0 = i;
                    break;
                }
            int best = countBit(ix, begin, end, choice0);
            for (int i = choice0 + 1; i < 16; i++) {
                if (Tables.HT[i].table == null) continue;
                int s = countBit(ix, begin, end, i);
                if (s < best) {
                    best = s;
                    choice0 = i;
                }
            }
        } else {
            max -= 15;
            for (int i = 15; i < 24; i++) if (Tables.HT[i].linmax >= max) {
                choice0 = i;
                break;
            }
            for (int i = 24; i < 32; i++) if (Tables.HT[i].linmax >= max) {
                choice1 = i;
                break;
            }
            int s0 = countBit(ix, begin, end, choice0);
            int s1 = countBit(ix, begin, end, choice1);
            if (s1 < s0) choice0 = choice1;
        }
        return choice0;
    }

    private static int bigvBitcount(int[] ix, GrInfo g) {
        int bits = 0;
        if (g.table_select[0] != 0) bits += countBit(ix, 0, g.address1, g.table_select[0]);
        if (g.table_select[1] != 0) bits += countBit(ix, g.address1, g.address2, g.table_select[1]);
        if (g.table_select[2] != 0) bits += countBit(ix, g.address2, g.address3, g.table_select[2]);
        return bits;
    }

    private static int countBit(int[] ix, int start, int end, int table) {
        if (table == 0) return 0;
        HuffTab h = Tables.HT[table];
        int sum = 0, ylen = h.ylen, linbits = h.linbits;
        if (table > 15) {
            for (int i = start; i < end; i += 2) {
                int xx = ix[i], yy = ix[i + 1];
                if (xx > 14) {
                    xx = 15;
                    sum += linbits;
                }
                if (yy > 14) {
                    yy = 15;
                    sum += linbits;
                }
                sum += h.hlen[xx * ylen + yy];
                if (xx != 0) sum++;
                if (yy != 0) sum++;
            }
        } else {
            for (int i = start; i < end; i += 2) {
                int xx = ix[i], yy = ix[i + 1];
                sum += h.hlen[xx * ylen + yy];
                if (xx != 0) sum++;
                if (yy != 0) sum++;
            }
        }
        return sum;
    }

    // ---------------- escrita do bitstream ----------------

    private void formatBitstream() {
        for (int ch = 0; ch < channels; ch++)
            for (int gr = 0; gr < 2; gr++) {
                int[] pi = enc[ch][gr];
                int[] pr = mdctFreq[ch][gr];
                for (int i = 0; i < GRANULE; i++) if (pr[i] < 0 && pi[i] > 0) pi[i] = -pi[i];
            }
        // cabeçalho
        bs.put(0x7ff, 11);
        bs.put(3, 2); // MPEG-1
        bs.put(1, 2); // Layer III
        bs.put(1, 1); // sem CRC
        bs.put(brIndex, 4);
        bs.put(srIndex % 3, 2);
        bs.put(padding, 1);
        bs.put(0, 1);
        bs.put(mode, 2);
        bs.put(0, 2);
        bs.put(0, 1); // copyright
        bs.put(1, 1); // original
        bs.put(0, 2); // ênfase
        // side info
        bs.put(0, 9); // main_data_begin
        bs.put(0, channels == 2 ? 3 : 5);
        for (int ch = 0; ch < channels; ch++) bs.put(0, 4); // scfsi
        for (int gr = 0; gr < 2; gr++)
            for (int ch = 0; ch < channels; ch++) {
                GrInfo g = gi[gr][ch];
                bs.put(g.part2_3_length, 12);
                bs.put(g.big_values, 9);
                bs.put(g.global_gain, 8);
                bs.put(g.scalefac_compress, 4);
                bs.put(0, 1);
                for (int r = 0; r < 3; r++) bs.put(g.table_select[r], 5);
                bs.put(g.region0_count, 4);
                bs.put(g.region1_count, 3);
                bs.put(g.preflag, 1);
                bs.put(g.scalefac_scale, 1);
                bs.put(g.count1table_select, 1);
            }
        // dados principais (fatores de escala têm 0 bits: slen1 = slen2 = 0)
        for (int gr = 0; gr < 2; gr++)
            for (int ch = 0; ch < channels; ch++) huffmanCodeBits(enc[ch][gr], gi[gr][ch]);
        for (int d = resvDrain; d > 0; ) {
            int n = Math.min(d, 31);
            bs.put((1 << n) - 1, n);
            d -= n;
        }
    }

    private void huffmanCodeBits(int[] ix, GrInfo g) {
        int[] sfb = Tables.SFB_LONG[srIndex];
        int start = bs.count();
        int bigvalues = g.big_values << 1;
        int idx = g.region0_count + 1;
        int region1Start = sfb[idx];
        idx += g.region1_count + 1;
        int region2Start = sfb[idx];
        for (int i = 0; i < bigvalues; i += 2) {
            int r = (i >= region1Start ? 1 : 0) + (i >= region2Start ? 1 : 0);
            int t = g.table_select[r];
            if (t != 0) huffmanCode(t, ix[i], ix[i + 1]);
        }
        HuffTab h = Tables.HT[g.count1table_select + 32];
        int count1End = bigvalues + (g.count1 << 2);
        for (int i = bigvalues; i < count1End; i += 4) count1Code(h, ix[i], ix[i + 1], ix[i + 2], ix[i + 3]);
        int bits = g.part2_3_length - g.part2_length - (bs.count() - start);
        while (bits > 0) {
            int n = Math.min(bits, 31);
            bs.put((1 << n) - 1, n);
            bits -= n;
        }
    }

    private void count1Code(HuffTab h, int v, int w, int xx, int yy) {
        int sv = v < 0 ? 1 : 0, sw = w < 0 ? 1 : 0, sx = xx < 0 ? 1 : 0, sy = yy < 0 ? 1 : 0;
        v = Math.abs(v);
        w = Math.abs(w);
        xx = Math.abs(xx);
        yy = Math.abs(yy);
        int p = v + (w << 1) + (xx << 2) + (yy << 3);
        bs.put(h.table[p], h.hlen[p]);
        int code = 0, cbits = 0;
        if (v != 0) {
            code = sv;
            cbits = 1;
        }
        if (w != 0) {
            code = (code << 1) | sw;
            cbits++;
        }
        if (xx != 0) {
            code = (code << 1) | sx;
            cbits++;
        }
        if (yy != 0) {
            code = (code << 1) | sy;
            cbits++;
        }
        bs.put(code, cbits);
    }

    private void huffmanCode(int table, int xx, int yy) {
        int signx = xx < 0 ? 1 : 0, signy = yy < 0 ? 1 : 0;
        xx = Math.abs(xx);
        yy = Math.abs(yy);
        HuffTab h = Tables.HT[table];
        int ylen = h.ylen;
        if (table > 15) {
            int linx = 0, liny = 0, linbits = h.linbits;
            boolean bx = xx > 14, by = yy > 14;
            if (bx) {
                linx = xx - 15;
                xx = 15;
            }
            if (by) {
                liny = yy - 15;
                yy = 15;
            }
            int idx = xx * ylen + yy;
            bs.put(h.table[idx], h.hlen[idx]);
            if (bx) bs.put(linx, linbits);
            if (xx != 0) bs.put(signx, 1);
            if (by) bs.put(liny, linbits);
            if (yy != 0) bs.put(signy, 1);
        } else {
            int idx = xx * ylen + yy;
            int code = h.table[idx], cbits = h.hlen[idx];
            if (xx != 0) {
                code = (code << 1) | signx;
                cbits++;
            }
            if (yy != 0) {
                code = (code << 1) | signy;
                cbits++;
            }
            bs.put(code, cbits);
        }
    }

    private static final class BitWriter {
        private byte[] buf = new byte[4096];
        private int len;
        private long cache;
        private int bits;

        void put(int val, int n) {
            if (n == 0) return;
            cache = (cache << n) | (val & ((1L << n) - 1));
            bits += n;
            while (bits >= 8) {
                bits -= 8;
                if (len == buf.length) buf = Arrays.copyOf(buf, len * 2);
                buf[len++] = (byte) (cache >>> bits);
            }
            cache &= (1L << bits) - 1;
        }

        int count() {
            return len * 8 + bits;
        }

        byte[] take() {
            byte[] r = Arrays.copyOf(buf, len);
            len = 0;
            return r;
        }
    }
}
