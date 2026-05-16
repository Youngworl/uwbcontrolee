# UWB Controlee

> Android UWB(Ultra-Wideband) Controlee 앱 — BLE 광고를 통해 Controller와 페어링하고, 실시간 거리·각도 측정을 수행합니다.

---

## 📋 목차

- [프로젝트 개요](#프로젝트-개요)
- [시스템 아키텍처](#시스템-아키텍처)
- [동작 원리](#동작-원리)
- [요구 사항](#요구-사항)
- [권한](#권한)
- [프로젝트 구조](#프로젝트-구조)
- [주요 컴포넌트](#주요-컴포넌트)
- [세션 핸드셰이크 순서](#세션-핸드셰이크-순서)
- [UWB 파라미터 설정](#uwb-파라미터-설정)
- [빌드 및 실행](#빌드-및-실행)
- [알려진 이슈 및 해결 방법](#알려진-이슈-및-해결-방법)

---

## 프로젝트 개요

**UWBControlee**는 Android UWB API(`androidx.core.uwb`)를 활용하여 UWB **Controlee** 역할을 수행하는 앱입니다.  
상대방 Controller 기기와 Bluetooth Low Energy(BLE) L2CAP 채널을 통해 UWB 세션 파라미터를 교환한 뒤, UWB 하드웨어로 **정밀 거리(cm 단위)** 와 **방위각(°)** 을 실시간으로 측정합니다.

| 항목 | 값 |
|------|-----|
| 패키지명 | `com.example.uwbcontrolee` |
| 최소 SDK | API 36 (Android 16) |
| 대상 SDK | API 36 (Android 16) |
| 언어 | Kotlin |
| 아키텍처 | MVVM (ViewModel + LiveData) |

---

## 시스템 아키텍처

```
┌─────────────────────────────────────────────────────┐
│                   UWBControlee App                  │
│                                                     │
│  ┌──────────────┐      ┌──────────────────────────┐ │
│  │ MainActivity │◄────►│ UwbControleeViewModel    │ │
│  │  (View)      │      │  ├─ BLE L2CAP Server     │ │
│  └──────────────┘      │  └─ BLE Advertiser       │ │
│                        └────────────┬─────────────┘ │
│                                     │               │
│                        ┌────────────▼─────────────┐ │
│                        │   UwbRangingManager      │ │
│                        │  ├─ controleeSessionScope│ │
│                        │  ├─ prepareSession()     │ │
│                        │  └─ RangingResult Flow   │ │
│                        └──────────────────────────┘ │
└─────────────────────────────────────────────────────┘
           ▲ BLE (L2CAP)               ▲ UWB RF
           │                           │
┌──────────┴───────────────────────────┴──────────────┐
│                  UWB Controller App                 │
└─────────────────────────────────────────────────────┘
```

---

## 동작 원리

1. **BLE 광고 송출**: Controlee가 L2CAP 서버 소켓을 열고, 할당받은 PSM 번호를 BLE 광고 패킷(Service Data)에 포함하여 브로드캐스트합니다.
2. **Controller 연결**: Controller 앱이 BLE 스캔으로 Controlee를 발견하고 L2CAP 채널로 연결합니다.
3. **UWB 주소 교환**: 양 기기가 각자의 UWB 로컬 주소를 교환합니다. (**Controlee가 먼저 UWB 세션을 준비한 뒤** 주소를 전송하여 Race Condition을 방지합니다.)
4. **UWB 세션 시작**: 양쪽 모두 `prepareSession()`을 호출하여 UWB 하드웨어 링크를 수립합니다.
5. **실시간 측정**: `RangingResultPosition` 이벤트를 수신하여 거리(m)와 방위각(°)을 UI에 표시합니다. (1초 인터벌 쓰로틀링 적용)

---

## 요구 사항

- **Android 기기**: UWB 하드웨어 탑재 모델 (예: Samsung Galaxy S26 Ultra, Google Pixel 10 Pro 등)
- **Android 버전**: Android 16 (API 36) 이상
- **Bluetooth**: BLE 지원 필요
- **Android Studio**: Meerkat (2024.3.1) 이상 권장

### 의존성

```kotlin
// build.gradle.kts (app)
implementation("androidx.core.uwb:uwb:1.0.0-alpha08")
implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.0")
implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.x.x")
implementation("com.google.code.gson:gson:2.x.x")
```

---

## 권한

앱이 동작하기 위해 다음 권한이 필요합니다.

| 권한 | 용도 | 최소 API |
|------|------|----------|
| `UWB_RANGING` | UWB 거리 측정 | 31 |
| `ACCESS_FINE_LOCATION` | 위치 기반 UWB 제어 | - |
| `BLUETOOTH_SCAN` | BLE 스캔 | 31 (S) |
| `BLUETOOTH_ADVERTISE` | BLE 광고 송출 | 31 (S) |
| `BLUETOOTH_CONNECT` | BLE 기기 연결 | 31 (S) |
| `NEARBY_WIFI_DEVICES` | 근거리 Wi-Fi 기기 | 33 (T) |

> **주의**: 권한 요청 팝업에서 모든 권한을 허용해야 앱이 정상 작동합니다.

---

## 프로젝트 구조

```
UWBControlee/
├── app/
│   └── src/main/
│       ├── java/com/example/uwbcontrolee/
│       │   ├── MainActivity.kt             # UI 진입점, 권한 요청 처리
│       │   ├── UwbControleeViewModel.kt    # BLE 서버·광고 및 세션 오케스트레이션
│       │   ├── UwbRangingManager.kt        # UWB 세션 생명주기 및 데이터 수신
│       │   ├── UiState.kt                  # UI 상태 sealed class
│       │   └── Const.kt                    # 공유 상수 (UUID, SessionID 등)
│       ├── res/
│       │   └── layout/activity_main.xml    # 메인 레이아웃
│       └── AndroidManifest.xml
├── build.gradle.kts
└── README.md
```

---

## 주요 컴포넌트

### `MainActivity`
- **역할**: UI 렌더링, 권한 요청
- `btnStartControlee` 버튼 클릭 시 권한을 확인하고 `ViewModel.startControleeProcess()` 호출
- `uiState` LiveData를 구독하여 상태 텍스트 및 측정 결과를 화면에 표시

### `UwbControleeViewModel`
- **역할**: BLE L2CAP 서버 관리, BLE 광고 송출, UWB 세션 오케스트레이션
- `startControleeProcess()` → L2CAP 서버 시작 → BLE 광고 → Controller 접속 대기
- Controller 연결 후 `handleClientConnection()`에서 UWB 주소 교환 수행

### `UwbRangingManager`
- **역할**: UWB 세션 스코프 관리 및 거리·각도 데이터 수신
- `getLocalUwbAddress()`: 로컬 UWB 주소를 `AA:BB:CC:DD` 형식으로 반환
- `startRanging(remoteAddress, sessionId, isController)`: UWB 세션 시작
- `stopRanging()`: 세션 종료 및 상태 초기화
- `destroy()`: CoroutineScope 전체 해제 (ViewModel `onCleared()` 시 호출)

---

## 세션 핸드셰이크 순서

Race Condition 없는 안정적인 UWB 세션 수립을 위해 아래 순서를 따릅니다.

```
Controlee (이 앱)                    Controller (상대방 앱)
     │                                      │
     │◄──── [BLE L2CAP 연결 수락] ──────────│
     │                                      │
     │◄──── ① Controller UWB 주소 수신 ────│
     │                                      │
     │ ② getLocalUwbAddress() 호출          │
     │   (controleeSessionScope 획득)        │
     │                                      │
     │ ③ startRanging() 호출                │
     │   (Controlee UWB 세션 준비 완료)      │
     │                                      │
     │──── ④ Controlee UWB 주소 전송 ──────►│
     │                                      │ ⑤ startRanging() 호출
     │                                      │   (Controller UWB 세션 준비)
     │                                      │
     │◄══════ UWB 하드웨어 링크 수립 ════════│
     │         (실시간 거리·각도 측정)        │
```

> **핵심**: Controlee가 `startRanging()`을 완료한 후 자신의 주소를 전송합니다.  
> 이를 통해 Controller가 주소를 받는 시점에 Controlee가 이미 준비 완료 상태임을 보장합니다.

---

## UWB 파라미터 설정

```kotlin
// UwbRangingManager.kt 내 파라미터 설정
RangingParameters(
    uwbConfigType   = RangingParameters.CONFIG_UNICAST_DS_TWR,  // 단방향 양방향 ToF
    sessionId       = Const.UWB_SESSION_ID,                     // Controller와 동일 값 사용
    subSessionId    = 0,
    sessionKeyInfo  = byteArrayOf(0x01, ..., 0x08),             // 8바이트 Static STS 키
    complexChannel  = UwbComplexChannel(채널, 프리앰블),          // 동적 채널 선택 (ch9 우선)
    peerDevices     = listOf(peerDevice),
    updateRateType  = RANGING_UPDATE_RATE_FREQUENT
)
```

| 파라미터 | 값 | 비고 |
|---------|-----|------|
| Config Type | `CONFIG_UNICAST_DS_TWR` | DS-TWR 방식 |
| Channel | 9 (지원 시) / 5 (폴백) | 하드웨어 Capabilities 동적 조회 |
| Preamble | 11 (ch9) / 9 (ch5) | IEEE 802.15.4z 표준 권장값 |
| STS Key | 8바이트 고정 | Controller와 반드시 동일해야 함 |
| Update Rate | Frequent | 1초 쓰로틀링 후 콜백 전달 |

---

## 빌드 및 실행

1. **Android Studio에서 프로젝트 열기**
   ```
   File > Open > UWBControlee/
   ```

2. **Gradle 동기화**
   ```
   Tools > Android > Sync Project with Gradle Files
   ```

3. **기기 연결 및 실행**
   - UWB 지원 Android 기기를 USB 또는 Wi-Fi 디버깅으로 연결합니다.
   - `Run > Run 'app'` 또는 ▶ 버튼을 클릭합니다.

4. **사용법**
   - 앱 실행 후 **"Controlee 시작"** 버튼을 탭합니다.
   - 권한 요청 팝업에서 모든 항목을 **허용**합니다.
   - Controller 앱에서 스캔을 시작하면 자동으로 연결되고 거리·각도 측정이 시작됩니다.

---

## 알려진 이슈 및 해결 방법

### 1. `IllegalStateException: Ranging has already started`
- **원인**: 기존 세션 스코프가 이미 `prepareSession()` 호출된 상태에서 재사용 시도
- **해결**: `stopRanging()` 호출 시 `currentSessionScope = null`, `isSessionPrepared = false`로 완전 초기화 후 재시작

### 2. UWB 하드웨어 링크 드롭 (`RangingResultPeerDisconnected`)
- **원인**: 칩셋 UCI 타임아웃, 물리 환경 장애
- **해결**: `onRangingLost()` 콜백 수신 시 Controller 측에서 재연결 프로세스 시작

### 3. BLE 광고 실패 (Error Code 3: `ADVERTISE_FAILED_ALREADY_STARTED`)
- **원인**: 이전 광고가 완전히 중단되지 않은 상태에서 재시작 시도
- **해결**: `startBleAdvertisement()` 호출 전 `stopBleAdvertisement()`를 무조건 선행 호출

### 4. UWB 주소 불일치로 인한 세션 실패
- **원인**: `getLocalUwbAddress()` 호출마다 새로운 세션 스코프가 생성되어 주소가 변경됨
- **해결**: 첫 번째 조회 후 `currentSessionScope`를 캐시하여 주소 일관성 보장

---

## 라이선스

```
Copyright 2026 Wylie

Licensed under the Apache License, Version 2.0
```
