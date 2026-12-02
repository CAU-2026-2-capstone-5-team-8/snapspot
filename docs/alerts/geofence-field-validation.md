# 실기기 지오펜스 검증

목표는 **출발 목록에 없던 지점 ID가 이동 중 계획에 포함되고, OS 등록 요청을 마친 뒤 매장 통과 전에 알림을 확인했는지** 구분하는 거예요. 로그의 `geofence_received`는 앱이 이벤트를 받은 시각이며 실제 반경 진입 시각이 아니에요. `request_accepted`도 게시 API 호출 성공일 뿐, 표시·소리·사용자의 확인을 보장하지 않아요.

## 준비와 출발 자료

디버그 APK를 설치하고 위치 ‘항상 허용’, 정확한 위치, Google 위치 정확도, 알림 권한과 ‘근처 저장 장소 알림’ 채널을 확인해 주세요. 여러 기기가 연결돼 있으면 `ANDROID_SERIAL`을 지정해 주세요.

```bash
./gradlew installDebug
adb devices -l
mkdir -p field-run
adb shell date '+%Y-%m-%dT%H:%M:%S%z'
adb exec-out run-as com.capstone.snapspot cat files/store/window.json > field-run/departure-window.json
adb exec-out run-as com.capstone.snapspot cat files/store/registration.json > field-run/departure-registration.json
```

앱의 현황 화면에서 **등록 요청을 마쳤는지** 확인하고 출발 자료를 확보해 주세요. `window.json`은 계획·지점 조회용이며 성공 증거가 아니에요. `registration.json`의 `latest.phase=REGISTERED`, `regionIds`, `addCompletedAt`을 함께 확인해 주세요. 빈 목록은 제거만 완료되므로 `addCompletedAt`이 없어요. 출발 계획에 목표 지점이 이미 포함돼 있다면 이번 실험의 조건에 맞지 않아요.

그다음 **홈으로 나가 앱을 화면에서 내리고** 이동해 주세요. 앱을 열어 두면 알림을 억제해요(`app_on_screen`, 2026-12-02부터는 열어 둬도 알려요). 강제 종료·데이터 삭제·재설치·재부팅은 실험 중 피해주세요. 지속 위치 수집은 추가하지 않았으며, 기존 갱신 구역 EXIT에서 한 번 위치를 확인해 다시 계획해요. 차량 속도에서는 최대 30분 보류하고 3분마다 재확인하므로 도보 실험과 구분해 주세요.

## 도착 후 이력 추출

앱을 다시 열면 새 계획이 생길 수 있으니 먼저 ADB로 자료를 확보해 주세요.

```bash
adb exec-out run-as com.capstone.snapspot cat files/store/registration.json > field-run/arrival-registration.json
adb exec-out run-as com.capstone.snapspot tar -cf - files/geofence-debug > field-run/history.tar
# macOS/Linux 호스트에서 실행해요.
tar -xf field-run/history.tar -C field-run
```

`files/geofence-debug/events.jsonl`과 `events.previous.jsonl`은 각각 최대 1MiB예요. 과거 파일은 없을 수도 있어요. 장시간 실험은 중간에도 추출해 주세요. 회전·기록 실패·프로세스 강제 종료로 이력이 빠질 수 있으므로 로그 부재만으로 ‘OS가 이벤트를 보내지 않았다’고 단정하지 않아요. 릴리스 빌드는 이력 파일을 만들지 않아요. 로그에는 이벤트 시점 위치가 있으니 공유 전 확인해 주세요. API 키·바코드·스크린샷·원문 응답은 기록하지 않아요.

## 지점 ID 하나로 추적

쿠폰 지점 ID는 `b|브랜드키|카카오지점ID` 형식이에요. 목표 ID를 그대로 넣어 주세요.

```bash
TARGET='b|브랜드키|카카오지점ID'
jq --arg id "$TARGET" '.latest | {id, phase, plannedAt, addCompletedAt, included: (.regionIds | index($id) != null)}' field-run/departure-registration.json
# 목표 지점 및 같은 등록 시도/이벤트에 연결된 Worker 기록까지 조회해요.
jq -s --arg id "$TARGET" '
  def hit: (.trace.regionId == $id or ((.regionIds // []) | index($id) != null));
  map(select(hit)) as $hits |
  ($hits | map(.trace.attemptId) | map(select(. != null)) | unique) as $attempts |
  ($hits | map(.trace.eventId) | map(select(. != null)) | unique) as $events |
  ($hits | map(.trace.workerId) | map(select(. != null)) | unique) as $workers |
  map(select(hit or (.trace.attemptId as $a | $a != null and ($attempts | index($a) != null))
                 or (.trace.eventId as $e | $e != null and ($events | index($e) != null))
                 or (.trace.workerId as $w | $w != null and ($workers | index($w) != null)))) |
  sort_by(.bootCount, .elapsedMs)[]
' field-run/files/geofence-debug/*.jsonl
```

검색이 실패해 목표 지점이 한 번도 계획에 포함되지 않았다면 위 ID 조회로는 원인을 찾지 못해요. 아래 명령으로 **쿠폰에 표시된 브랜드명**의 검색 실패를 출발 계획 생성부터 추출한 마지막 기록까지 별도로 확인해 주세요. 실패의 `trace.attemptId`와 `timeMs`를 같은 시간대의 계획·등록 기록 및 현장 기록과 대조해요. 브랜드 검색 실패만으로 그 특정 지점이 검색됐을 것이라고 단정하지는 않아요.

```bash
BRAND='쿠폰에 표시된 브랜드명'
FROM_MS=$(jq '.latest.plannedAt' field-run/departure-registration.json)
TO_MS=$(jq -s 'map(.timeMs) | max' field-run/files/geofence-debug/*.jsonl)
jq -s --arg brand "$BRAND" --argjson from "$FROM_MS" --argjson to "$TO_MS" '
  map(select(.type == "branch_search_failed" and .brand == $brand
             and .timeMs >= $from and .timeMs <= $to)) |
  sort_by(.bootCount, .elapsedMs)[]
' field-run/files/geofence-debug/*.jsonl
```

`plan_created → registration_attempt → remove_request/remove_result → add_request → registration_result → geofence_received → worker_start → notification_request → notification_result → worker_result`를 확인해 주세요. 차량 이동은 `vehicle_hold → vehicle_recheck → vehicle_settled/vehicle_discarded`도 확인해요. `branch_search_failed`에는 실패한 브랜드가 남아요.

공통 필드는 `version`, `timeMs`(Unix ms), `elapsedMs`(부팅 후 ms), `bootCount`, `sessionId`, `trace`의 `attemptId/eventId/regionId/reason/retry/workerId/attribution/location`이에요. 위치의 `timeMs/elapsedMs/accuracyM/speedMps`는 위치 측정값이고 null은 미제공이에요. 계획 중심만 있는 UI 동기화에는 위치 측정 시각·정확도·속도를 추정해서 넣지 않아요. 시간 차이는 같은 부팅의 `elapsedMs`로 비교하고, 사람이 기록한 시각과는 휴대폰 벽시계를 맞춰 주세요.

OS request ID에는 등록 시도 ID와 원래 지점 ID를 함께 넣고, 수신 시 복원해요(`trace.attribution=request_id`). 그래서 재등록 직후 지연 이벤트도 해당 시도에 연결돼요. 업데이트 전 앱이 등록한 구형 request ID의 이벤트만 수신 시점 상태로 추정해요(`legacy_best_effort`). 이런 구형 이벤트로 등록 세대가 불명확하면 측정 불가로 남겨 주세요. 초기 ENTER는 add 완료 전에 올 수 있으므로 지점 조회 정보를 먼저 저장하고, 이 시점에는 ‘등록 완료’로 표시하지 않아요.

실패한 등록은 `latest.phase=FAILED`와 `removal/addition`으로 구분해요. 제거 성공 후 추가 실패는 현재 새 목록이 등록되지 않은 상태예요. 제거 실패·취소·처리 중 프로세스 종료는 현재 OS 상태를 확정하지 않아요. 이전 성공 기록을 현재 성공으로 대신 쓰지 않아요. 부팅·업데이트·OS 지오펜스 오류는 기존 성공 표시를 무효화해요. 일시 오류는 최초 시도 뒤 최대 3회 재시도하고, 권한·등록 한도 오류는 자동 재시도 없이 사용자 조치를 기다려요. 위치 서비스 일시 불가는 최대 3회 재시도하고, 계속 실패하면 Google 위치 정확도 등 설정을 확인해 주세요. 재시도는 새 시도 ID로 현재 위치/저장 자료를 다시 계획해 전체 목록을 교체해요.

## 반복 실험과 현장 기록

같은 브랜드는 **성공한 게시 요청부터 3시간**, 저장 장소는 6시간 쿨다운이에요. 다른 지점으로 바꿔도 같은 브랜드면 억제돼요. 반복하려면 3시간 이상 기다리거나 다른 브랜드를 선택해 주세요. 실패·차단·화면 표시 중 억제와 미리보기는 새 쿨다운을 만들지 않지만, 이전 실험의 쿨다운을 지우지는 않아요. 알림 차단/게시 실패로 끝난 차량 보류 건은 반복 게시하지 않고 정리해요.

사람이 **알림을 실제 확인한 시각**과 **매장을 통과한 시각**은 별도로 기록해 주세요. 두 시각을 모두 정확히 확인할 수 없으면 순서를 추정하지 않아요.

| 실험/기기/앱 커밋 | 목표 지점 ID | 출발 목록에 없음 | OS 등록 시도 ID/완료 시각 | 앱 이벤트 수신 시각 | 게시 요청 결과/시각 | 사람이 알림을 확인한 시각 | 매장 통과 시각 | 판정/근거 |
|---|---|---|---|---|---|---|---|---|
| | | | | | | | | |

- **통과 전 수신**: 사람이 통과 전에 알림을 확인했어요.
- **통과 후 수신**: 사람이 통과 후 처음 알림을 확인했어요. 실제 표시가 더 빨랐을 가능성은 별도로 적어요.
- **미수신**: 통과 후 미리 정한 관찰 종료 시각까지 사람이 알림을 확인하지 못했어요. 종료 시각과 차단·쿨다운·차량 보류 등 로그 근거도 적어요.
- **측정 불가**: 출발 목록에 이미 포함, 쿨다운/앱 표시 조건 위반, 시각 누락, 이력 유실, 등록 세대 불명확 등으로 이번 목표를 판정할 수 없어요.
