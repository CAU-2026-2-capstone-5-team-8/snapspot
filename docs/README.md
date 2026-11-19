# docs 안내

| 폴더 | 내용 |
|---|---|
| [feedback/](feedback/) | 중간발표 피드백(`수정사항.pdf`)과 반영 범위·점검·보완 계획·수정 단계 계획 |
| [motion/](motion/) | 걸음 수·속도 판단, 활동 인식(걷기·차량) 조사·버전 관리·실기기 측정 |
| [alerts/](alerts/) | 알림 한도 측정, 실기기 지오펜스 검증, 갱신 반경 실험(`refresh-radius.md`, 그림은 `sim/`) |
| [neighborhood/](neighborhood/) | 동네 묶음 최단 경로(`route.md`, 그림은 `route/`) |
| [recommend/](recommend/) | 취향 추천 정확도·실측(`taste.md`, `taste-live.md`, `taste-human.tsv`, 그림은 `taste/`) |
| [privacy/](privacy/) | 스크린샷 개인정보 처리 설계와 가림률 측정 |
| [widget/](widget/) | 위젯 프로토타입 기록, 동네 위젯에서 정할 것 |
| [superpowers/](superpowers/) | 기능별 설계(specs)와 구현 계획(plans) |
| [screenshots/](screenshots/) | README·문서용 앱 화면 (`widgets/`는 위젯 화면) |
| [samples/](samples/) | 테스트용 합성 기프티콘·장소 이미지와 생성 스크립트 |
| [licenses/](licenses/) | 폰트 라이선스 |

`alerts/refresh-radius.md`, `privacy/redaction.md`, `recommend/taste*.md`, `neighborhood/route.md`와 그 그림 폴더는 `app/build.gradle.kts`의 벤치마크 작업이 다시 써요. 옮길 때는 그 경로도 같이 바꿔야 해요.
