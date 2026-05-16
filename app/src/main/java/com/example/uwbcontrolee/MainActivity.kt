package com.example.uwbcontrolee

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.example.uwbcontrolee.databinding.ActivityMainBinding
import com.example.uwbcontrolee.UiState

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: UwbControleeViewModel by viewModels()

    // 필요한 권한 목록 (Android 12 이상 대응)
    private val requiredPermissions = mutableListOf(
        Manifest.permission.UWB_RANGING,
        Manifest.permission.ACCESS_FINE_LOCATION
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
    }.toTypedArray()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupObservers()

        binding.btnStartControlee.setOnClickListener {
            if (checkPermissions()) {
                viewModel.startControleeProcess()
            } else {
                requestPermissions()
            }
        }
    }

    private fun setupObservers() {
        viewModel.uiState.observe(this) { state ->
            when (state) {
                is UiState.Idle -> updateStatus("대기 중")
                is UiState.ServerListening -> updateStatus("서버 대기 중 (광고 송출 중...)")
                is UiState.DeviceFound -> updateStatus("클라이언트 연결됨: ${state.device.address}")
                is UiState.RemoteUwbReady -> updateStatus("상대방 UWB 주소 수신: ${state.address}")
                is UiState.RangingStarted -> updateStatus("UWB 거리 측정 시작!")
                is UiState.RangingResult -> {
                    val info = "거리: ${String.format("%.2fm", state.distanceM ?: 0.0)}\n" +
                            "각도: ${state.azimuthDeg ?: 0.0}°"
                    binding.tvRangingInfo.text = info
                }
                is UiState.Error -> {
                    updateStatus("오류: ${state.message}")
                    Toast.makeText(this, state.message, Toast.LENGTH_SHORT).show()
                }
                else -> {}
            }
        }
    }

    private fun updateStatus(text: String) {
        binding.tvStatus.text = "상태: $text"
    }

    // --- 권한 관련 로직 ---
    private fun checkPermissions(): Boolean = requiredPermissions.all {
        ActivityCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissions() {
        ActivityCompat.requestPermissions(this, requiredPermissions, 1001)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            viewModel.startControleeProcess()
        } else {
            Toast.makeText(this, "권한이 필요합니다.", Toast.LENGTH_SHORT).show()
        }
    }
}
