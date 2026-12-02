# 기술 조사와 검증

## 엔진과 공식 가중치

- KataGo v1.18.2, 커밋 `fd0723fdbc0e9d82cf269c9630af8c27c57c07c4`를 고정했다. 공식 소스에서 CPU Eigen, OpenCL, ONNX 모델 변환과 추론 코드를 사용한다. Android 패치는 가속기 초기화 단계의 예외를 JNI 호출 쪽으로 전달하고 QNN HTP 공급자를 추가한다. [KataGo 소스](https://github.com/lightvector/KataGo/tree/v1.18.2) · [릴리스](https://github.com/lightvector/KataGo/releases/tag/v1.18.2)
- 2026-12-01 공식 사이트의 strongest confidently-rated network는 `kata1-tf3-b11c768-s12382M-d6533M`이다. 평가 14,637.6 ± 16.1, 4,310국이며 해당 학습 런 내부 평가다. 262,041,254바이트 압축 파일을 내려받아 공식 API와 SHA-256 `956c98c653825131233ca63ffe39f2a2270db957faf8650cddc8a60165b438a1`을 대조했다. [공식 순위](https://katagotraining.org/networks/) · [모델 메타데이터](https://katagotraining.org/api/networks/kata1-tf3-b11c768-s12382M-d6533M/) · [가중치 라이선스](https://katagotraining.org/network_license/)
- KataGo ONNX 그래프는 외부 네트워크가 KataGo 모델 버전, 특징 채널, 보드 마스킹, 정책 및 점수 후처리를 명시해야 한다. Android ONNX는 Maven의 1.29.0 QNN 빌드를 고정했다. [KataGo ONNX 계약](https://github.com/lightvector/KataGo/blob/v1.18.2/docs/ONNX_Model_Files.md) · [ONNX Runtime 패키지](https://central.sonatype.com/artifact/com.microsoft.onnxruntime/onnxruntime-android-qnn/1.29.0)
- QNN HTP는 고정 입력 크기와 연산별 타입 제약이 있다. Qualcomm LiteRT는 SM8850 지원을 명시한다. KataDroid v1.0.1은 공개 안정 릴리스다. MIT 라이선스의 v1.1.0-rc.1 소스에서 ARM64/LiteRT, 작업 취소, 모델 테스트를 참고했다. KataDroid가 공개한 Snapdragon 8 Elite의 소형 모델 시험 결과는 이 앱의 S26 Ultra 검증 결과와 별개다. [QNN EP](https://onnxruntime.ai/docs/execution-providers/QNN-ExecutionProvider.html) · [LiteRT Qualcomm](https://developers.google.com/edge/litert/next/qualcomm) · [KataDroid](https://github.com/zhzy0077/KataDroid/tree/3d01346)
- Apache-2.0 라이선스의 clvk는 Vulkan 기반 OpenCL로 Android NDK 빌드 경로를 제공한다. KaTrain v1.20.0의 후보수와 기보 탐색 화면을 비교했다. KaTrain 소스의 기본 코드는 MIT 조건이며, 내장 바이너리·아이콘·글꼴은 별도 고지로 관리된다. 이 앱의 UI와 GPU 로더는 별도로 구현했다. [clvk](https://github.com/kpet/clvk) · [KaTrain](https://github.com/sanderland/katrain)

## 실행 결과

동일 Linux x86-64 호스트에서 9×9의 세 수가 놓인 포지션으로 측정했다. 엔진은 보드 마스킹을 포함하는 19×19 신경망 버퍼를 사용했다. 아래 수치는 단일 검색의 관측치이며 Galaxy 성능 수치로 사용할 수 없다.

| 모델 | 파라미터 | 로딩 벽시계 시간 | 방문 | Visits/s |
| --- | ---: | ---: | ---: | ---: |
| b6c96 Ultra Lite | 1,027,911 | 0.40초 | 17 | 75.8 |
| tf3-b11c768 Maximum | 70,442,025 | 6.16초 | 4 | 0.43 |

두 Eigen 모델에서 포획, 무르기, 계가, 접바둑, SGF 수순 왕복, Policy/Value/Ownership, 탐색 트리 재사용과 두 번째 플레이어의 독립 탐색 상태를 확인했다.

b6c96과 tf3-b11c768을 공식 KataGo ONNX 그래프 생성기로 변환했다. Linux에서 9×9, 13×13, 19×19의 9개 포지션을 각각 Eigen FP32와 ONNX Runtime CPU에서 비교했다. [비교 도구](../tools/compare_backends.py)

| 모델 | Policy 최대 오차 | Value 최대 오차 | Score 최대 오차 | Ownership 최대 오차 |
| --- | ---: | ---: | ---: | ---: |
| b6c96 Ultra Lite | 1.58e−6 | 5.37e−7 | 1.05e−5 | 2.33e−6 |
| tf3-b11c768 Maximum | 1.88e−6 | 6.56e−7 | 1.20e−5 | 3.04e−6 |

High 512와 Balanced 384의 원본 가중치도 공식 해시와 대조한 뒤 9×9 CPU 평가를 실행했다. b6c96은 압축된 ONNX 파일에서도 재검증했다.

- Linux x86-64에서 공식 GTP로 9×9 설정, D4 착수, 백 응수 F6을 확인했다. 공식 JSON Analysis 쿼리에서 8 visits와 81개 Ownership, 패스를 포함한 82개 Policy 값을 확인했다. 공식 GTP CLI의 Android AArch64 교차 빌드도 통과했다.
- GitHub Actions는 실제 ARM64 APK 서명, 16 KiB 정렬과 내장 모델 해시를 검사하며 CPU 빌드의 가속 라이브러리 제외를 검사한다.
- Android 실기기는 연결되지 않았다. API 30 소프트웨어 에뮬레이터는 ADB에서 감지됐으나 Android 부팅 완료 신호가 제한 시간 안에 나오지 않았다. APK 설치와 Compose 상호작용, S Pen, GPU 및 QNN 실제 위임, 장시간 발열과 전력 등은 기기에서 검증해야 한다.

| 로컬 ARM64 APK | 다운로드 크기 |
| --- | ---: |
| Full | 313,312,117 바이트 |
| Lite | 25,887,270 바이트 |
| CPU | 9,613,209 바이트 |

세 APK에서 서명, 16 KiB ZIP 정렬과 내장 원본 모델 해시를 검사했다. 파일 크기는 APK 기준으로, 설치 및 모델 추출 후 사용량과 별도로 기록한다.

## 0.1.2 GPU 초기화 수정판 (2026-12-03)

- Full 및 Lite에 별도의 ARM64 clvk/Vulkan 드라이버와 KataGo OpenCL JNI 백엔드를 추가했다. Android 시스템 OpenCL과 각각 별도 프로세스를 사용한다.
- `tools/check_gpu.py`: clvk 동적 링커 기호 25종 확인, 업스트림 기본 FP32 OpenCL 파라미터 유효성 검증 통과. 실제 GPU 실행 시험은 아니다.
- 로컬 Android SDK 36 / NDK r28c로 세 배포판 빌드 완료. APK 서명, 16 KiB ZIP 정렬, 모델 SHA-256, GPU 드라이버 SHA-256, CPU 전용 구성의 GPU 라이브러리 제외를 확인했다.
- KataGo 공식 strongest confidently-rated network 및 해시를 다시 확인했다. Full APK에 원본 262,041,254바이트 파일을 그대로 포함했다.
- APK Manifest에서 선택적 시스템 OpenCL 라이브러리와 별도 Vulkan 서비스를 확인했다. Vulkan 엔진 JNI 함수 4종도 확인했다.

| 0.1.2 로컬 ARM64 APK | 다운로드 크기 |
| --- | ---: |
| Full | 393,707,600 바이트 |
| Lite | 106,296,289 바이트 |
| CPU | 9,710,704 바이트 |

clvk의 ELF LOAD 정렬은 4 KiB이며, 새로 빌드한 KataGo JNI 엔진은 16 KiB이다. ZIP 정렬 통과를 16 KiB ELF 호환성 또는 Galaxy 설치 성공으로 간주하지 않는다. S26 Ultra에서 실제 Vulkan 신경망 추론, GPU 성능과 발열을 검증해야 한다. 첫 추론을 통과하기 전에는 활성 GPU로 표시하지 않는다.
