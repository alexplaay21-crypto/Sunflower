package com.sunflower.utilityproxy.tunnel

interface TunnelEngine {
    /**
     * @param protect Callback, защищающий сокет исходящего соединения Xray от
     * попадания обратно в сам TUN (обычно `VpnService.protect(fd)`). Реализация
     * обязана зарегистрировать его в libXray ДО запуска Xray — без этого при
     * full-tunnel маршруте (0.0.0.0/0) исходящий трафик Xray зациклится сам на
     * себя. См. doc-комментарий LibXrayBridge.
     */
    suspend fun start(tunFd: Int, xrayConfigJson: String, protect: (fd: Int) -> Boolean): LibXrayResult
    suspend fun stop(): LibXrayResult
    suspend fun isRunning(): Boolean
    suspend fun version(): String?
}
