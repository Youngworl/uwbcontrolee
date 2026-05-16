package com.example.uwbcontrolee

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.ParcelUuid
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UwbControleeViewModel(app: Application) : AndroidViewModel(app) {

    private val tag = "UwbControlee"
    private val bluetoothAdapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter

    private var serverSocket: BluetoothServerSocket? = null
    private var clientSocket: BluetoothSocket? = null

    private val _uiState = MutableLiveData<UiState>(UiState.Idle)
    val uiState: LiveData<UiState> = _uiState

    // UWB 매니저 (수정된 역할 통합형 클래스 활용)
    private val uwbMgr = UwbRangingManager(app, object : UwbRangingManager.UwbRangingCallback {
        override fun onRangingUpdate(peerAddress: String, distanceMeters: Double?, azimuthDegrees: Double?) {
            _uiState.postValue(UiState.RangingResult(peerAddress, distanceMeters, azimuthDegrees))
        }
        override fun onRangingLost(peerAddress: String?) {
            _uiState.postValue(UiState.RangingLost(peerAddress))
        }
        override fun onRangingStarted() { _uiState.postValue(UiState.RangingStarted) }
        override fun onRangingStopped() { _uiState.postValue(UiState.RangingStopped) }
    })

    fun startControleeProcess() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            _uiState.value = UiState.Error("블루투스가 비활성화되어 있습니다.")
            return
        }

        // 기존 진행 중인 세션이나 통신을 모두 초기화합니다.
        uwbMgr.stopRanging()
        stopBleAdvertisement()
        try { clientSocket?.close() } catch (e: Exception) {}
        try { serverSocket?.close() } catch (e: Exception) {}
        clientSocket = null
        serverSocket = null

        startL2capServer()
    }

    private fun startL2capServer() {
        // [수정] thread 대신 viewModelScope를 활용해 입출력 블로킹 작업 및 suspend 연동 환경을 확보합니다.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 1. 동적 PSM을 사용하는 L2CAP 서버 소켓 생성
                serverSocket = try {
                    bluetoothAdapter?.listenUsingL2capChannel()
                } catch (e: SecurityException) {
                    Log.e(tag, "L2CAP 서버 소켓 생성 실패 (권한 없음)", e)
                    _uiState.postValue(UiState.Error("블루투스 권한이 필요합니다."))
                    return@launch
                }
                val psm = serverSocket?.psm ?: throw Exception("PSM 할당 실패")

                Log.d(tag, "L2CAP 서버 시작됨. 할당된 PSM: $psm")
                _uiState.postValue(UiState.ServerListening)

                // 2. 할당받은 PSM을 BLE 광고에 포함하여 송출
                startBleAdvertisement(psm)

                // 3. 클라이언트 접속 대기 (Blocking call)
                clientSocket = serverSocket?.accept()
                stopBleAdvertisement() // 연결되었으므로 광고 중단

                clientSocket?.let { socket ->
                    handleClientConnection(socket)
                }
            } catch (e: Exception) {
                Log.e(tag, "서버 오류: ${e.message}")
                _uiState.postValue(UiState.Error("서버 오류: ${e.message}"))
            }
        }
    }

    private fun startBleAdvertisement(psm: Int) {
        val advertiser = bluetoothAdapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            Log.e(tag, "BLE Advertiser를 사용할 수 없습니다.")
            return
        }

        // 💡 [핵심 수정] 에러 코드 3번을 방지하기 위해, 새 광고 시작 전 무조건 기존 광고를 중단시킵니다.
        stopBleAdvertisement()
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        val psmUuid = ParcelUuid(Const.SERVICE_UUID)
        val psmData = ByteBuffer.allocate(2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(psm.toShort())
            .array()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            //.addServiceUuid(psmUuid)
            .addServiceData(psmUuid, psmData)
            .build()

        Log.d(tag, "BLE 광고 시작 시도 - PSM: $psm, UUID: $psmUuid")
        try {
            advertiser?.startAdvertising(settings, data, advertiseCallback)
        } catch (e: SecurityException) {
            Log.e(tag, "BLE 광고 시작 실패 (권한 없음): ${e.message}")
            _uiState.postValue(UiState.Error("블루투스 권한이 필요합니다."))
        }
    }

    // [버그 수정] 기존 순서: 내 주소 전송 → Controller 주소 수신 → startRanging()
    // 문제: Controller는 Controlee 주소 수신 즉시 startRanging()을 호출하지만,
    //       그 시점에 Controlee는 아직 startRanging() 전 상태 → RangingResultFailure 발생.
    //
    // 수정된 순서:
    //   1. Controller 주소 수신 (Controller가 먼저 전송)
    //   2. Controlee startRanging() 호출 (UWB 세션 준비 완료)
    //   3. Controlee 자신의 주소 전송 (Controller는 이를 받은 후 startRanging() 호출)
    // → Controller가 startRanging()을 호출하는 시점에 Controlee는 이미 준비 완료 ✅
    private suspend fun handleClientConnection(socket: BluetoothSocket) {
        val input = socket.inputStream
        val output = socket.outputStream
        val remoteDevice = socket.remoteDevice

        _uiState.postValue(UiState.DeviceFound(remoteDevice))

        // Step 1: Controller의 UWB 주소를 먼저 수신
        val buf = ByteArray(256)
        val len = try {
            input.read(buf)
        } catch (e: Exception) {
            Log.e(tag, "Controller UWB 주소 수신 오류", e)
            return
        }
        if (len <= 0) {
            Log.e(tag, "Controller UWB 주소 수신 실패 (빈 데이터)")
            return
        }
        val controllerUwbAddr = Const.parseUwbMsg(String(buf, 0, len).trim()) ?: run {
            Log.e(tag, "Controller UWB 주소 파싱 실패")
            return
        }
        _uiState.postValue(UiState.RemoteUwbReady(controllerUwbAddr))
        Log.d(tag, "Controller UWB 주소 수신: $controllerUwbAddr")

        // Step 2: 내 UWB 주소 획득 (세션 스코프 생성)
        val localAddr = uwbMgr.getLocalUwbAddress() ?: run {
            Log.e(tag, "로컬 UWB 주소 획득 실패")
            return
        }

        // Step 3: startRanging() 먼저 호출 → Controlee가 UWB 세션 준비 완료
        withContext(Dispatchers.Main) {
            uwbMgr.startRanging(
                remoteAddress = controllerUwbAddr,
                sessionId = Const.UWB_SESSION_ID,
                isController = false
            )
        }
        Log.d(tag, "Controlee UWB 세션 준비 완료. 내 주소($localAddr)를 Controller에 전송합니다.")

        // Step 4: 내 주소를 Controller에 전송 (Controller는 이 시점에 startRanging() 호출)
        try {
            val msg = Const.makeUwbMsg(localAddr)
            output.write(msg.toByteArray())
            output.flush()
        } catch (e: Exception) {
            Log.e(tag, "UWB 주소 전송 오류", e)
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.d(tag, "BLE 광고 시작 성공")
        }
        override fun onStartFailure(errorCode: Int) {
            Log.e(tag, "BLE 광고 실패: $errorCode")
        }
    }

    private fun stopBleAdvertisement() {
        try {
            bluetoothAdapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        } catch (e: SecurityException) {
            Log.e(tag, "BLE 광고 중단 실패 (권한 없음)", e)
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopBleAdvertisement()
        uwbMgr.destroy()
        serverSocket?.close()
        clientSocket?.close()
    }
}
