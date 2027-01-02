package com.virtus.sozklip

import kotlinx.coroutines.*

/**
 * Süren işin tek sahibi. Ekrandaki "çalışıyor / durdu" bilgisi yalnız buradan gelir:
 * durdurulan eski işin kapanışı, arkasından başlayan yeni işin durumunu değiştiremez.
 * Bütün çağrılar aynı iş parçacığından (uygulamada ana iş parçacığı) yapılır.
 */
class WorkRunner(
    private val scope: CoroutineScope,
    private val onChange: (Boolean) -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    private var current: Job? = null
    private var last: Job? = null
    val busy get() = current != null

    /** Süren iş varsa başlatmaz ve false döner. Durdurulmuş eski iş hâlâ kapanıyorsa önce onun bitmesi beklenir. */
    fun start(block: suspend CoroutineScope.() -> Unit): Boolean {
        if (current != null) return false
        val before = last
        lateinit var me: Job
        me = scope.launch(start = CoroutineStart.LAZY) {
            try {
                before?.let { withTimeoutOrNull(10_000) { it.join() } }
                block()
            } catch (e: CancellationException) { throw e
            } catch (e: Throwable) { if (current === me) onError(e)
            } finally { if (current === me) { current = null; onChange(false) } }
        }
        current = me; last = me
        onChange(true)
        me.start()
        return true
    }

    fun stop() {
        val j = current ?: return
        current = null
        j.cancel()
        onChange(false)
    }
}
