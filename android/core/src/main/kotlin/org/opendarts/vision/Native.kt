package org.opendarts.vision

import java.nio.ByteBuffer

/** The C kernels in core/native. Addresses are plain pointers into memory that [alloc] hands out and that is kept for the life of the app. */
object Native {
    init { System.loadLibrary("opendarts") }

    external fun alloc(bytes: Long): Long
    external fun free(p: Long)
    external fun view(p: Long, bytes: Long): ByteBuffer
    external fun put(p: Long, a: FloatArray)
    external fun get(p: Long, a: FloatArray)
    external fun copy(from: Long, to: Long, bytes: Long)
    /** Copies an RGBA picture whose rows may have padding at the end. */
    external fun frame(src: ByteBuffer, rowStride: Int, w: Int, h: Int, to: Long)

    /** How many processor cores share the work below. */
    external fun cores(): Int
    external fun conv1(i: Long, o: Long, ci: Int, co: Int, n: Int, w: Long, b: Long, relu: Int)
    external fun conv3s2(i: Long, o: Long, ci: Int, co: Int, h: Int, w: Int, wt: Long, b: Long, relu: Int)
    external fun convdw(i: Long, o: Long, c: Int, h: Int, w: Int, k: Int, s: Int, p: Int, wt: Long, b: Long, relu: Int, tmp: Long, pad: Long)
    external fun add(a: Long, b: Long, n: Int)
    external fun upadd(a: Long, b: Long, c: Int, h: Int, w: Int)
    external fun warp(src: Long, sw: Int, sh: Int, m: FloatArray, out: Long, dw: Int, dh: Int, ss: Int)
    external fun thumb(src: Long, sw: Int, sh: Int, tw: Int, th: Int): ByteArray
}
