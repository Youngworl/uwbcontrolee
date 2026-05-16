package com.example.uwbcontrolee

import android.bluetooth.BluetoothDevice

sealed class UiState {
    object Idle: UiState()
    object Scanning: UiState()
    data class DeviceFound(val device: BluetoothDevice): UiState()
    data class AttemptingClient(val device: BluetoothDevice): UiState()
    object ServerListening: UiState()
    data class L2capConnected(val device: BluetoothDevice): UiState()
    data class WaitingForBond(val device: BluetoothDevice): UiState()
    data class Bonded(val device: BluetoothDevice): UiState()
    data class SentLocalUwb(val address: String): UiState()
    data class RemoteUwbReady(val address: String): UiState()
    object RangingStarted: UiState()
    data class RangingResult(
        val peerAddress: String,
        val distanceM: Double?,
        val azimuthDeg: Double?
    ): UiState()
    data class RangingLost(val peerAddress: String?): UiState()
    object RangingStopped: UiState()
    data class Error(val message: String): UiState()
}