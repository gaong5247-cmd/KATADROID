# KataGo Mobile

Android 10 이상 ARM64용 오프라인 바둑 앱입니다. Jetpack Compose 바둑판과 Kotlin 상태 관리가 JNI로 KataGo 1.18.2의 규칙, 탐색, 신경망 추론을 호출합니다. SGF와 사용자 모델은 Android 파일 선택기로 가져옵니다.

| APK | 기본 모델 | 추가 내장 모델 | 배포 빌드의 백엔드 |
| --- | --- | --- | --- |
| KataGo-Mobile-Full-arm64.apk | tf3-b11c768 Maximum | b10c128, b6c96 | Eigen CPU, OpenCL GPU, Vulkan GPU (clvk), ONNX Runtime CPU |
| KataGo-Mobile-Lite-arm64.apk | b10c128 Lite | b6c96 | Eigen CPU, OpenCL GPU, Vulkan GPU (clvk) |
| KataGo-Mobile-CPU-arm64.apk | b6c96 Ultra Lite | | Eigen CPU |

Full의 Maximum은 APK에 저장된 공식 원본 압축 파일입니다. 앱은 첫 모델 로딩 때 APK 내부 파일을 앱 저장소로 복사한 다음 SHA-256을 검사합니다. 이 작업에 인터넷이 필요하지 않습니다. APK와 추출된 모델이 함께 저장되므로 설치와 첫 모델 로딩에 각각 여유 공간이 필요합니다. High와 Balanced는 모델 화면에서 다운로드할 수 있습니다.

[ARM64 APK 빌드 및 다운로드](https://github.com/gaong5247-cmd/KATADROID/actions/workflows/android.yml)

## 빌드

Linux 또는 WSL에서 JDK 21, Python 3.11 이상, Git, curl, unzip, Android SDK를 준비합니다.

```bash
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;28.2.13676358" "cmake;3.22.1"
bash tools/bootstrap.sh --onnx
python3 tools/prepare_clvk.py
python3 tools/models.py verify-catalog
bash ./gradlew -PenableOnnx=true :app:assembleFullRelease :app:assembleLiteRelease :app:assembleCpuRelease
bash tools/package.sh
```

APK와 해시 목록은 `build/distribution/`에 생성됩니다. 검증용 APK 세 종류는 동일한 패키지 이름으로 빌드되며, 한 번에 하나를 설치합니다. 이 빌드는 Gradle 디버그 키로 서명됩니다. 설치 간 데이터를 보존하려면 같은 서명 키를 사용해야 합니다.

0.1.1은 시작할 때 바둑판과 모델 목록을 먼저 엽니다. 분석, AI 대국, 벤치마크를 시작하거나 모델을 수동으로 선택하면 별도 Android 프로세스가 신경망을 불러옵니다. 기본 모델을 불러오다 실패하면 내장 b6c96으로 한 번 더 시도합니다. 앱의 바둑판과 기보는 엔진 프로세스가 종료되어도 유지됩니다.

0.1.3에서 가중치 → 가중치 선택 → GPU (OpenCL / Vulkan)를 선택하면 시스템 OpenCL을 먼저 시도합니다. 사용할 수 없으면 별도 프로세스에서 clvk로 Vulkan을 사용합니다. System OpenCL GPU와 Vulkan GPU (clvk)를 직접 고르면 해당 드라이버만 시도합니다. 엔진 화면에서 첫 추론을 통과한 실제 백엔드와 기기명을 확인하세요. Auto는 원본 KataGo 가중치에서 CPU를 사용합니다.

GPU는 FP32와 배치 1을 유지합니다. 행렬 곱셈은 8×8 작업 그룹에 나누고, Vulkan에서는 커널 하나가 끝난 뒤 다음 커널을 제출합니다. 이 동기화는 속도에 영향을 줄 수 있습니다. 첫 추론에서 VK_ERROR_DEVICE_LOST가 발생하면 모델 크기와 무관하게 드라이버 연결이 끊긴 상황입니다. 시스템 OpenCL을 먼저 시도하고, 오류가 계속되면 엔진 메시지의 커널 이름과 드라이버 오류를 확인하세요. 시스템 메모리 사전 검사는 사용 가능 용량과 예상 필요량을 별도로 표시합니다.

clvk 바이너리는 ChuiShui233/KataGO_Android v1.0.4 공개 배포본의 라이브러리만 추출하여 SHA-256으로 고정했습니다. 4 KiB ELF 정렬인 배포본이므로 16 KiB 커널에서 Android 호환 모드가 필요하거나 Vulkan 경로가 실패할 수 있습니다. 자체 16 KiB 빌드는 남아 있습니다. [드라이버 고지](licenses/clvk-distribution.md).

## 모델과 QNN

- `.bin.gz`, `.bin`, `.txt.gz`, `.txt`는 원본 KataGo 형식입니다. Full에 ONNX를 활성화하면 공식 KataGo 메타데이터가 있는 `.onnx`와 `.onnx.gz`를 읽을 수 있습니다. 현재 ONNX 입력은 마스킹이 포함된 19×19 버퍼를 사용합니다.
- QNN HTP 실험 빌드에는 별도로 확보한 호환 Qualcomm 런타임이 필요합니다. 해당 런타임의 배포 조건을 확인한 후 `-PenableOnnx=true -PqnnRuntimeDir=/path/to/jni`로 Full을 빌드합니다. 이 폴더에는 `arm64-v8a/libQnnHtp.so`와 기종에 맞는 HTP 런타임 파일이 있어야 합니다. 기본 배포물에는 Qualcomm SDK 바이너리가 포함되지 않습니다.
- HTP는 고정 배치 1, 엄격한 CPU 폴백 금지, 프로파일 출력과 초기 추론을 사용합니다. Transformer의 모든 연산이 위임되는지는 모델 및 펌웨어 조합마다 실기기에서 검증해야 합니다.
- 공식 ONNX 변환은 ONNX 빌드의 `katago dumponnx -model MODEL -out MODEL.onnx`로 수행합니다. SHA-256과 출처는 [모델 잠금 파일](tools/models.lock.json)에 기록됩니다.

## 검증과 범위

대국, 분석, AI 대국, SGF 주 변화 복기, 모델 관리, Round Robin, Gauntlet과 벤치마크는 앱 화면에서 실행합니다. CPU는 규칙과 MCTS를, 선택한 신경망 백엔드는 추론을 담당합니다. 앱 내 벤치마크는 opening/middle/late 세 표본을 사용해 1·5·15분 옵션으로 visits/s, NN rows/s와 프로세스 PSS를 기록합니다.

Linux에서 KataGo의 표준 GTP와 JSON Analysis CLI를 쓸 수 있습니다. 모바일 JNI는 동일한 C++ 엔진 및 `Search::getAnalysisJson`을 사용합니다. APK에서 외부 GTP 스트림에 연결할 서비스는 제공하지 않습니다.

S26 Ultra의 HTP 위임률, Adreno 결과, 장시간 전력과 발열, 실제 설치 용량은 실기기 확인이 필요합니다. GPU와 NPU에 동시 추론을 배분하는 Hybrid 모드, INT4, 양자화 기력 비교는 현재 배포 범위에 포함되지 않습니다. SGF 편집본은 현재 선택한 수순을 저장하며, 원본의 주석과 모든 분기를 왕복 보존하는 SGF 편집 기능은 추가 검증이 필요합니다.

[기술 조사 및 검증 결과](docs/verification.md) · [라이선스](LICENSE) · [외부 소프트웨어 고지](licenses/)
