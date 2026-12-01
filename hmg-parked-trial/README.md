# 싼타페 TM 정차 동시 출력 시험 0.1.0

한국형 더 뉴 싼타페 TM 디젤 `V039.001.260902`와 HMG-API `1.1.0-rc.10`을 위한 정차 진단 모드입니다. 모노(22.05 kHz)와 스테레오(44.1 kHz)에서 같은 1 kHz 시험음을 재생합니다. −24, −18, −12 dBFS를 각각 1초씩 보내고 단계 사이에 0.5초씩 무음을 넣습니다. 전체 재생 시간은 4초입니다.

## USB 설치 및 시험

1. USB용 ZIP을 풀어서 `HMGAPI`와 `SantaFeBtTrial` 폴더를 USB의 최상단에 복사합니다. `HMGAPI/updates/`의 내부 ZIP은 압축된 그대로 둡니다.
2. 주차 후 HMG-API에서 **Check USB updates**를 누릅니다. **싼타페 TM 정차 동시 출력 시험**을 선택하고 설치를 확인합니다. 모드 스위치를 켜고 **Apply changes**를 누릅니다.
3. P단에서 휴대폰 블루투스 음악이 차 스피커로 들리게 합니다. 정식 e-ASD, TM Lab과 기존 HMG 엔진음 모드의 엔진음 출력을 끕니다.
4. 새 모드 설정에서 **끔 · 다음 시험 준비**를 선택합니다. 이미 꺼져 있으면 그 상태에서 **모노 4초 · 한 번 재생**을 고릅니다. 약 4초간 들리는 소리를 확인합니다. 다음 시험은 **끔**으로 돌아가 1초 정도 기다린 뒤 **스테레오 4초 · 한 번 재생**을 고릅니다.
5. USB의 `SantaFeBtTrial/audio-*.txt` 또는 HMG-API의 해당 모드 **Log**를 확인합니다. 음악이 끊겼는지, 어느 세기로 시험음이 들렸는지, 두 소리가 같은 순간에 들렸는지를 결과와 함께 기록합니다.

다음 시동에 앞서 마지막으로 **끔**을 선택할 수 있습니다. 서비스 시작 시 이미 선택되어 있던 포맷은 자동 재생하지 않습니다. `PCM 재생 완료`는 Android 재생 위치의 확인 결과입니다. 실제 혼합은 차 스피커에서 들은 결과로 판정합니다.

P단·정차·차량 신호 상태와 블루투스 소스 15를 확인한 후 시험합니다. 별도 효과음 채널을 확보하고 Android 스트림 12에 PCM을 보냅니다. 소스 변경, 통화·안내·알림, 채널 소유권 미확인 또는 차량 신호의 변화·중단이 감지되면 시험을 중단합니다. 로그에 경로 잠김이 표시되면 먼저 시험 설정을 **끔**으로 바꾸고 모드 스위치를 껐다가 적용한 뒤 다시 켜서 적용합니다.

HMG-API용 서명된 Java 서비스입니다. 시험음은 런타임에 생성하며 실차 설치와 스피커 재생은 미확인입니다.

## 빌드

[Open-HMG/HMG-API v1.1.0-rc.10](https://github.com/Open-HMG/HMG-API/tree/v1.1.0-rc.10), Android API 19 JAR, JADX 1.5.5, JDK, Bash, Python 3, zip 및 unzip이 필요합니다. `HmgApi.java`는 HMG-API의 AGPL-3.0 라이선스를 따릅니다. 같은 모드의 업데이트는 같은 작성자 키로 서명합니다.

```bash
HMGAPI_SOURCE_DIR=/path/to/HMG-API \
ANDROID_PLATFORM_JAR=/path/to/android-19.jar \
JADX_TOOLS_JAR=/path/to/jadx-1.5.5-all.jar \
HMG_MOD_SIGNING_KEY=/path/to/author.key \
bash build.sh /path/to/output
```
