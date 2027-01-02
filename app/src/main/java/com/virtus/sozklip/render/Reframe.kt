package com.virtus.sozklip.render

/** Yatay görseli dik videoya yerleştirir: kişi her zaman bütünüyle kadrajda kalır (Android'den bağımsız, birim testli). */
object Reframe {
    /**
     * left/right: kişinin görseldeki sol ve sağ sınırı (yüzde); kişi yoksa ikisi 50, bilinmiyorsa negatif.
     * Dönen: ölçek, x ve y kayması. Kişi dar yer kaplıyorsa görsel ekranı doldurur, geniş yer kaplıyorsa
     * onu kesmeyecek kadar küçülür (üst ve alt boşluğu çizen taraf doldurur); bilinmiyorsa hiç kırpılmaz.
     */
    fun place(bw: Int, bh: Int, w: Int, h: Int, left: Int, right: Int): FloatArray {
        val known = left in 0..100 && right in left..100
        val full = w.toFloat() * bh / (h.toFloat() * bw) // ekranı dolduran dilimin genişliği (görselin oranı olarak)
        val need = if (known) (right - left) / 100f + 0.08f else 1f
        val seen = need.coerceAtLeast(full).coerceAtMost(1f)
        val s = w / (bw * seen)
        val x = (w / 2f - (if (known) (left + right) / 200f else 0.5f) * bw * s).coerceIn(w - bw * s, 0f)
        return floatArrayOf(s, x, (h - bh * s) / 2f)
    }
}
