package com.example.uwbcontrolee

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.uwb.RangingParameters
import androidx.core.uwb.RangingResult
import androidx.core.uwb.UwbComplexChannel
import androidx.core.uwb.UwbDevice
import androidx.core.uwb.UwbManager
import androidx.core.uwb.UwbClientSessionScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class UwbRangingManager(context: Context, private val callback: UwbRangingCallback) {

    interface UwbRangingCallback {
        fun onRangingUpdate(peerAddress: String, distanceMeters: Double?, azimuthDegrees: Double?)
        fun onRangingLost(peerAddress: String?)
        fun onRangingStarted()
        fun onRangingStopped()
    }

    private val TAG = "UwbRangingManager"
    private val uwbManager = UwbManager.createInstance(context)
    private var rangingJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var currentSessionScope: UwbClientSessionScope? = null
    private var isSessionPrepared = false

    // 1초 간격 데이터 출력 쓰로틀링
    private var lastUpdateTime: Long = 0L
    private val updateIntervalMs: Long = 1000L

    /**
     * 로컬 기기의 실제 UWB 주소를 16진수 문자열 포맷(AA:BB:CC...)으로 반환합니다.
     */
    suspend fun getLocalUwbAddress(): String? = withContext(Dispatchers.IO) {
        return@withContext try {
            Log.d(TAG, "🔍 UWB 세션 스코프 획득 시도 중 (주소 조회용)...")
            
            // 이미 prepareSession()이 호출된 스코프는 재사용할 수 없습니다. 새로운 주소를 위해 초기화합니다.
            if (isSessionPrepared) {
                Log.d(TAG, "⚠️ 기존 세션 스코프가 이미 사용되었습니다. 새로운 스코프를 생성합니다.")
                currentSessionScope = null
                isSessionPrepared = false
            }

            // 주소 조회 시에는 임시로 Controlee 스코프를 사용하되,
            // 이미 열려있는 세션이 있다면 그것을 사용합니다.
            val sessionScope = currentSessionScope ?: uwbManager.controleeSessionScope()
            currentSessionScope = sessionScope // [버그 수정] 생성된 스코프를 유지해야 주소가 변경되지 않습니다.
            val addressStr = sessionScope.localAddress.address.joinToString(":") { String.format("%02X", it) }

            Log.d(TAG, "✅ [성공] 로컬 UWB 주소 조회 완료: $addressStr")
            addressStr
        } catch (e: Exception) {
            Log.e(TAG, "❌ [실패] 로컬 UWB 주소 조회 중 오류 발생", e)
            null
        }
    }

    /**
     * UWB 거리 측정을 시작합니다.
     */
    fun startRanging(remoteAddress: String, sessionId: Int, isController: Boolean) {
        Log.d(TAG, "▶ startRanging() 요청 - 주소: $remoteAddress, SessionID: $sessionId, Controller여부: $isController")

        if (isSessionPrepared) {
            Log.w(TAG, "⚠️ 이미 Ranging이 시작된 스코프입니다. 중복 호출을 무시합니다.")
            return
        }

        rangingJob?.cancel()
        // [버그 수정] 기존 세션 스코프를 유지하여 로컬 UWB 주소가 갱신되는 문제를 방지합니다.
        // currentSessionScope = null

        rangingJob = scope.launch {
            try {
                Log.d(TAG, "🔄 하드웨어 ${if (isController) "Controller" else "Controlee"} 세션 스코프 확인 중...")
                val sessionScope = currentSessionScope ?: if (isController) {
                    uwbManager.controllerSessionScope()
                } else {
                    uwbManager.controleeSessionScope()
                }
                currentSessionScope = sessionScope
                isSessionPrepared = true

                // 1. [하드웨어 최적화 수전] 지원 채널 및 칩셋 프리앰블 동적 정렬
                val capabilities = sessionScope.rangingCapabilities
                val targetChannel = if (capabilities.supportedChannels.contains(9)) 9 else 5

                // 갤럭시 S26 울트라와 픽셀 10 프로 간의 물리 세션 드롭 현상을 막기 위해 프리앰블 인덱스를 튜닝합니다.
                // RangingCapabilities에서 supportedPreambleIndexes를 제공하지 않으므로, 채널별 표준 권장 프리앰블을 사용합니다.
                val targetPreamble = if (targetChannel == 9) 11 else 9

                Log.d(TAG, "⚙️ 칩셋 프로필 매칭 완료 - 최종 채널: $targetChannel, 최종 프리앰블: $targetPreamble")

                // 2. 상대방 주소 문자열 -> 바이트 배열 변환
                val addressBytes = remoteAddress.split(":")
                    .map { it.toInt(16).toByte() }
                    .toByteArray()
                val peerDevice = UwbDevice.createForAddress(addressBytes)

                // 3. Static STS 암호화 키 설정
                // androidx.core.uwb 라이브러리는 Static STS에서 sessionKeyInfo를
                // 정확히 8바이트로 강제합니다 (RangingParameters.kt:81 검증).
                // Controller 앱과 반드시 동일한 8바이트 키를 사용해야 합니다.
                val baseStsKey = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)

                val params = RangingParameters(
                    uwbConfigType = RangingParameters.CONFIG_UNICAST_DS_TWR,
                    sessionId = sessionId,
                    subSessionId = 0,
                    sessionKeyInfo = baseStsKey,
                    subSessionKeyInfo = null,
                    complexChannel = UwbComplexChannel(targetChannel, targetPreamble),
                    peerDevices = listOf(peerDevice),
                    updateRateType = RangingParameters.RANGING_UPDATE_RATE_FREQUENT
                )

                Log.d(TAG, "🚀 UWB 파라미터 구성 완료. prepareSession()을 실행하고 물리 스캔을 개시합니다.")
                Log.d(TAG, "     [디버그 사양] 모델: ${Build.MODEL} | 채널: $targetChannel | 프리앰블: $targetPreamble | 세션ID: $sessionId")
                callback.onRangingStarted()

                // 4. 세션 결과 스트림 수신 및 데이터 파싱
                sessionScope.prepareSession(params).collectLatest { event ->
                    when (event) {
                        is RangingResult.RangingResultInitialized -> {
                            Log.d(TAG, "📱 [UWB 하드웨어 동기화 완료] 픽셀과 갤럭시가 무선 링크를 완전히 맺었습니다. 곧 실시간 데이터 수신이 개시됩니다.")
                        }

                        is RangingResult.RangingResultPosition -> {
                            val now = System.currentTimeMillis()
                            if (now - lastUpdateTime >= updateIntervalMs) {
                                lastUpdateTime = now
                                val distance = event.position.distance?.value?.toDouble()
                                val azimuth = event.position.azimuth?.value?.toDouble()
                                Log.d(TAG, "✨ [1초 데이터] 상대방: $remoteAddress | 거리: ${distance?.let { "%.2f".format(it) }}m | 각도: ${azimuth?.let { "%.1f".format(it) }}°")
                                callback.onRangingUpdate(remoteAddress, distance, azimuth)
                            }
                        }

                        is RangingResult.RangingResultPeerDisconnected -> {
                            Log.e(TAG, "❌ [하드웨어 세션 끊김] 상대방 기기($remoteAddress)와의 UWB 하드웨어 동기화가 끊어졌습니다.")
                            callback.onRangingLost(remoteAddress)
                            stopRanging()
                        }
                        else -> {
                            Log.w(TAG, "⚠️ 알 수 없는 UWB 이벤트 수신: $event")
                        }
                    }
                }
            } catch (e: Exception) {
                // 💡 [안전 수정] 타임아웃 종료 등 칩셋 연결 해제 이벤트 전파 시,
                // 외부 스코프가 완전히 파괴되어 재실행이 안 되는 크래시 문제를 차단하기 위해 세션 종료를 정상 정비합니다.
                if (e is kotlinx.coroutines.CancellationException) {
                    Log.d(TAG, "✅ 코루틴 작업이 정상적으로 취소되었습니다 (세션 종료).")
                    return@launch
                }
                Log.e(TAG, "💥 UWB 하드웨어 구동 중 예외 발생 (세션 타임아웃 또는 UCI 하드웨어 리셋)", e)
                currentSessionScope = null
                isSessionPrepared = false
                callback.onRangingStopped()
            }
        }
    }

    fun stopRanging() {
        Log.d(TAG, "■ stopRanging() 호출 - 코루틴 Job을 취소하고 세션을 종료합니다.")
        rangingJob?.cancel()
        rangingJob = null
        currentSessionScope = null
        isSessionPrepared = false
        lastUpdateTime = 0L
        callback.onRangingStopped()
    }

    fun destroy() {
        Log.d(TAG, "☠️ destroy() 호출 - UwbRangingManager의 코루틴 스코프 전체 해제")
        scope.cancel()
    }
}
