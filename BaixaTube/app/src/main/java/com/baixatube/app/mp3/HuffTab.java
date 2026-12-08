package com.baixatube.app.mp3;

final class HuffTab {
    final int xlen, ylen, linbits, linmax;
    final int[] table;
    final int[] hlen;

    HuffTab(int xlen, int ylen, int linbits, int linmax, int[] table, int[] hlen) {
        this.xlen = xlen;
        this.ylen = ylen;
        this.linbits = linbits;
        this.linmax = linmax;
        this.table = table;
        this.hlen = hlen;
    }
}
