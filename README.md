# line-lock

공장 설비를 시간대별로 예약하는 시스템. 여러 작업지시가 **같은 설비의 같은 시간**을 동시에 예약하려 할 때 이중 예약이 생기지 않도록 하는 것이 핵심 과제다.

- 백엔드: Spring Boot (REST API, JWT 인증, MySQL, Redis)
- 프론트엔드: 순수 HTML/CSS/JS (빌드 도구 없음)
- 개인 프로젝트이며 아직 배포하지 않았다. 로컬에서 실행한다.

## 주요 기능

| 기능 | 설명 |
|---|---|
| 회원가입, 로그인 | BCrypt로 해시한 비밀번호, JWT(유효 1시간) 발급. 가입하면 항상 일반 사용자(`USER`)다 |
| 역할 | `USER`, `ADMIN`. `ADMIN`만 `/api/users/{id}`를 쓸 수 있다 |
| 설비 목록 | 설비 번호와 상태(`RUNNING`, `IDLE`, `MAINTENANCE`) 조회 |
| 시간대 예약 | 설비와 시간 범위를 정해 예약한다. 같은 설비의 확정된 예약과 겹치면 거절하고, 점검 중인 설비, 과거 시간, 최대 시간(기본 24시간)을 넘는 예약도 거절한다. 가동 중(`RUNNING`)인 설비는 곧바로 시작하는 예약만 거절한다 |
| 예약 현황 | 설비의 날짜별 예약 목록(누가 예약했는지, 내 예약인지 표시) |
| 내 작업지시 | 내 예약 목록(페이지 나누기, 최대 50건씩) |
| 예약 취소, 조기 종료 | 시작 전의 확정 예약은 취소, 사용 중인 확정 예약은 조기 종료. 본인 또는 `ADMIN`만 가능 |

## 기술 스택

| 영역 | 사용 기술 |
|---|---|
| 언어, 프레임워크 | Java 21, Spring Boot 4.1.1, Spring Web MVC, Spring Data JPA |
| 인증, 보안 | Spring Security, JWT(jjwt 0.13.0), BCrypt |
| 데이터 | MySQL 9, Redis 7, Redisson 4.7.0(분산락) |
| 테스트 | JUnit 5, Spring Boot Test, Testcontainers(MySQL, Redis), k6(부하 테스트) |
| 빌드, CI | Gradle, GitHub Actions |
| 프론트엔드 | 순수 HTML/CSS/JS(ES modules), `fetch` |

## 동시성 설계

### 문제

예약은 "겹치는 예약이 없는지 조회한 뒤, 없으면 새 행을 추가"하는 두 단계다. 이 사이에 다른 요청이 끼어들면 둘 다 "없다"고 읽고 둘 다 저장해서 같은 시간이 이중으로 예약된다(check-then-act). 같은 설비의 예약을 한 번에 하나씩만 처리하게 만드는 것이 목표다.

### 비교한 방법

처음에는 설비 상태(`IDLE` → `RUNNING`)를 바꾸는 단순한 예약으로 다섯 가지 방식을 만들어 비교했다. 코드는 `concurrencydemo` 패키지에 남아 있고 `demo` 프로필에서만 켜진다.

| 방식 | 동작 | 특징 |
|---|---|---|
| 락 없음 | 확인하고 바로 저장 | 이중 예약이 재현된다 (버그를 보이기 위한 기준선) |
| 메모리 락 | 서버 메모리의 `Set`으로 설비별 잠금 | 서버 한 대 안에서만 통한다. 서버가 여러 대면 서로의 락을 모른다 |
| 비관적 락 | `SELECT ... FOR UPDATE`로 설비 행을 잠금 | 정확하지만 잠금을 기다리는 동안 DB 커넥션을 쥐고 있다 |
| 낙관적 락 | `@Version`으로 저장 시점에 충돌을 감지하고 재시도 | 충돌하면 다시 읽고 다시 시도해야 해서 재시도 로직이 필요하다 |
| Redis 분산락 | 설비별 락을 Redis에서 잡음 | 서버가 여러 대여도 같은 락을 본다. Redis가 추가로 필요하다 |

그 뒤 예약 방식을 "설비 상태 변경"에서 **시간대 겹침 검사**로 바꾸면서 정식 예약 API는 아래 방식으로 새로 구성했다. 그래서 위 비교 코드는 현재 예약 로직과 다르다(부하 테스트 결과는 아직 정리하지 않았다).

### 지금 쓰는 방식: 두 겹

`WorkOrderService.reserve`는 방어선을 두 겹으로 둔다.

1. **Redis 분산락 (설비별).** 키는 `equipment-lock:{설비 id}`다. 설비 1번을 잠가도 설비 2번 예약은 막지 않는다. 락을 5초 기다려도 못 얻으면 `409 LOCK_ACQUISITION_FAILED`로 응답한다. 유지 시간은 정하지 않아서 Redisson이 처리하는 동안 자동으로 연장하고(watchdog), 서버가 죽으면 연장이 끊겨 잠시 뒤 락이 풀린다.
2. **DB 설비 행 잠금.** 트랜잭션 안에서 설비 행을 `SELECT ... FOR UPDATE`로 읽고 버전을 올린다. 예약은 작업지시 "새 행 추가"라서 `@Version`만으로는 충돌이 감지되지 않는다. 그래서 Redis 락이 뚫려도(락 만료 등) DB에서 차례로 처리되게 하는 두 번째 방어선이다. 이 잠금에는 `OPTIMISTIC_FORCE_INCREMENT` 대신 `PESSIMISTIC_FORCE_INCREMENT`를 쓴다. 앞의 것은 버전을 커밋 시점에 올려서, 작업지시 INSERT 뒤에 설비 행을 갱신하다 데드락이 났다(실험으로 확인).

### 트랜잭션 경계

순서는 **락 획득 → 트랜잭션 시작 → 검사와 저장 → 커밋 → 락 해제**다. 메서드에 `@Transactional`을 붙이면 커밋이 메서드가 끝난 뒤에 일어나서 락 해제보다 늦어진다. 그러면 다음 요청이 아직 커밋되지 않은 예약을 보지 못하고 통과한다. 그래서 `TransactionTemplate`으로 검사와 저장 구간만 묶어, `execute()`가 커밋까지 마치고 돌아온 뒤에 `finally`에서 락을 푼다.

### 취소와 조기 종료는 행 잠금만 쓴다

취소와 종료는 새 행을 만드는 일이 아니라 **작업지시 한 건의 상태를 바꾸는 일**이다. 경쟁하는 대상이 그 한 행뿐이라 Redis 락 없이 `@Transactional`과 `SELECT ... FOR UPDATE`(`findWithLockById`)로 충분하다. 잠금은 커밋 때 풀리고, 뒤에 온 요청은 앞 요청이 끝난 뒤 **바뀐 상태**를 읽어서 `409`를 받는다. 취소는 시작 전, 종료는 사용 중일 때만 되므로 둘은 서로 경쟁하지 않는다. 막아야 하는 것은 같은 동작의 중복 요청이다.

### 테스트로 확인하는 것

`WorkOrderIntegrationTest`가 Testcontainers의 실제 MySQL과 Redis로 확인한다.

- 같은 시간대를 동시에 예약하면 한 건만 성공한다.
- 겹치지 않는 시간대를 동시에 예약하면 모두 성공한다.
- 같은 예약을 동시에 취소하거나 종료하면 한 번만 성공한다.

## API

로그인 후 받은 토큰을 `Authorization: Bearer <토큰>` 헤더에 넣어 호출한다. 날짜와 시간은 시간대 없는 `yyyy-MM-ddTHH:mm` 형식이다.

| 메서드 | 경로 | 설명 | 권한 |
|---|---|---|---|
| POST | `/api/auth/signup` | 회원가입 (`loginId`, `password` 8자 이상, `name`) | 공개 |
| POST | `/api/auth/login` | 로그인, `token` 반환 | 공개 |
| GET | `/api/users/me` | 내 정보 | 로그인 |
| GET | `/api/users/{id}` | 사용자 조회 | `ADMIN` |
| GET | `/api/equipments` | 설비 목록 | 로그인 |
| GET | `/api/equipments/{id}` | 설비 한 건 | 로그인 |
| GET | `/api/equipments/{id}/reservations?date=2026-12-11` | 설비의 날짜별 예약 현황 (`date`를 빼면 오늘) | 로그인 |
| POST | `/api/workorders/{equipmentId}/reserve` | 예약 (`description`, `startTime`, `endTime`) | 로그인 |
| GET | `/api/workorders/mine?status=CONFIRMED&page=0&size=20` | 내 작업지시 목록 (`status`는 선택: `CONFIRMED`, `COMPLETED`, `CANCELLED` 등, 생략하면 전체) | 로그인 |
| GET | `/api/workorders/{id}` | 작업지시 한 건 | 본인 또는 `ADMIN` |
| POST | `/api/workorders/{id}/cancel` | 예약 취소 | 본인 또는 `ADMIN` |
| POST | `/api/workorders/{id}/complete` | 조기 종료 | 본인 또는 `ADMIN` |

### 에러 응답

실패하면 항상 같은 모양으로 응답한다. 입력값 검증 실패(400)일 때만 `fieldErrors`(틀린 필드와 사유)가 붙는다. 화면은 `message`가 아니라 `code`로 분기한다.

```json
{"status": 409, "code": "RESERVATION_TIME_CONFLICT", "message": "선택한 시간에 이미 예약이 있습니다."}
```

| 상태 | `code` | 상황 |
|---|---|---|
| 400 | `INVALID_REQUEST` | 요청 형식이나 입력값이 틀림 |
| 400 | `RESERVATION_IN_PAST`, `RESERVATION_TOO_LONG` | 과거 시간, 최대 예약 시간 초과 |
| 401 | `UNAUTHORIZED`, `LOGIN_FAILED` | 토큰이 없거나 유효하지 않음, 로그인 정보가 틀림 |
| 403 | `FORBIDDEN` | 권한 없음 (남의 작업지시, `ADMIN` 전용 경로) |
| 404 | `EQUIPMENT_NOT_FOUND`, `WORK_ORDER_NOT_FOUND`, `USER_NOT_FOUND`, `RESOURCE_NOT_FOUND` | 대상이 없음 |
| 409 | `RESERVATION_TIME_CONFLICT`, `EQUIPMENT_UNDER_MAINTENANCE`, `EQUIPMENT_IN_USE` | 시간이 겹침, 점검 중인 설비, 가동 중인 설비에 곧바로 시작하는 예약 |
| 409 | `WORK_ORDER_NOT_CANCELLABLE`, `WORK_ORDER_NOT_COMPLETABLE` | 지금 상태에서는 취소/종료할 수 없음 |
| 409 | `DUPLICATE_LOGIN_ID`, `LOCK_ACQUISITION_FAILED`, `CONCURRENT_UPDATE_CONFLICT` | 아이디 중복, 같은 설비를 다른 요청이 처리 중, 동시 수정 충돌 |
| 500 | `INTERNAL_SERVER_ERROR` | 예상하지 못한 오류 (원인은 서버 로그에만 남김) |

## 실행 방법

필요한 것: JDK 21, Docker(MySQL과 Redis를 띄울 때), Python 3(프론트 서버).

**1. MySQL과 Redis를 켠다.** 이미 있다면 건너뛴다.

```bash
docker run -d --name linelock-mysql -e MYSQL_ROOT_PASSWORD=<비밀번호> -e MYSQL_DATABASE=linelock -p 3306:3306 mysql:9
docker run -d --name linelock-redis -p 6379:6379 redis:7
```

**2. 설정 파일을 만든다.** `application.properties`는 비밀번호와 서명키가 들어가므로 커밋하지 않는다(`.gitignore`). 예제 파일을 복사해서 값을 채운다.

```bash
cp backend/src/main/resources/application.properties.example backend/src/main/resources/application.properties
```

| 설정 | 설명 |
|---|---|
| `spring.datasource.password` | MySQL 비밀번호 |
| `jwt.secret` | 서명키. 32자 이상의 랜덤 문자열 (`openssl rand -base64 48`) |
| `cors.allowed-origins` | 프론트 주소. 기본값 `http://localhost:5500` |
| `redis.address` | Redis 주소. 기본값 `redis://127.0.0.1:6379` |
| `reservation.max-duration` | 한 번에 예약할 수 있는 최대 시간. 기본값 `24h` |

**3. 백엔드를 실행한다.** 처음 실행하면 JPA가 테이블을 만든다(`ddl-auto=update`).

```bash
cd backend
./gradlew bootRun
```

**4. 설비를 넣는다.** 설비를 만드는 API는 아직 없어서 DB에 직접 넣는다.

```bash
docker exec -it linelock-mysql mysql -uroot -p linelock
```

```sql
INSERT INTO equipment (equipment_number, status, version) VALUES
  ('EQ-001', 'IDLE', 0), ('EQ-002', 'IDLE', 0), ('EQ-003', 'MAINTENANCE', 0);
```

**5. 프론트를 실행한다.** 저장소 최상위 폴더에서 실행하고, 반드시 `http://localhost:5500`으로 연다(CORS 허용 출처가 이 주소다).

```bash
python3 -m http.server 5500 --directory frontend
```

### 관리자 계정

가입하면 항상 `USER`다. `ADMIN`이 필요하면 가입한 뒤 DB에서 역할을 바꾸고 **다시 로그인**한다(역할이 토큰에 들어 있어서 기존 토큰에는 반영되지 않는다).

```sql
UPDATE user SET role = 'ADMIN' WHERE login_id = '<아이디>';
```

## 테스트

```bash
cd backend
./gradlew test
```

Docker가 필요하다. 통합 테스트가 Testcontainers로 일회용 MySQL과 Redis를 띄운다. 현재 118개이고 모두 통과한다. GitHub Actions가 `main`, `dev`에 대한 push와 pull request마다 같은 테스트와 프론트 코드 검사(ESLint)를 실행한다.

### 동시성 비교 실험과 부하 테스트

락 방식별 비교 코드(`/api/demo/**`)는 **`demo` 프로필에서만** 켜진다. 기본 실행에서는 이 경로가 없다(404). 요청 본문으로 요청자를 마음대로 정할 수 있고 일부러 버그를 재현하는 코드도 있어서, 정식 API와 분리했다.

```bash
./gradlew bootRun --args='--spring.profiles.active=demo'
```

부하 테스트 스크립트는 [`backend/scripts/k6`](backend/scripts/k6)에 있다. 사용법은 각 스크립트 맨 위 주석에 적혀 있다.

## 프로젝트 구조

```text
line-lock/
├── backend/            Spring Boot 앱
│   ├── src/main/java/com/linelock/linelock/
│   │   ├── auth/              회원가입, 로그인
│   │   ├── user/              사용자
│   │   ├── equipment/         설비
│   │   ├── workorder/         예약(작업지시), 예약 규칙, 취소/종료
│   │   ├── concurrencydemo/   락 방식 비교 실험 (demo 프로필 전용)
│   │   └── global/            설정, 예외 처리, 보안 필터, 공통 응답
│   ├── src/test/              단위, 통합 테스트
│   └── scripts/               부하 테스트 (k6) 등
├── frontend/           순수 HTML/CSS/JS 화면
├── docs/               설계 로그
└── .github/workflows/  CI
```

## 알려진 한계와 앞으로 할 일

- **배포 전이다.** Docker Compose, HTTPS, 자동 배포는 아직 없다.
- **DB 마이그레이션 도구가 없다.** 테이블을 JPA(`ddl-auto=update`)가 만든다. 이 방식은 MySQL `enum` 컬럼에 새 값을 추가해 주지 않는다. 취소 기능(`CANCELLED`)이 생기기 전에 만든 DB는 직접 바꿔야 한다. Flyway를 도입하기 전까지 유지되는 한계다.

  ```sql
  ALTER TABLE work_order MODIFY status ENUM('COMPLETED','CONFIRMED','FAILED','PENDING','CANCELLED') NULL DEFAULT NULL;
  ```
- **설비와 관리자는 DB로만 만든다.** 설비 등록/수정 API와 관리자 화면이 없다.
- **끝난 예약이 자동으로 완료되지 않는다.** 시간이 지난 확정 예약은 `CONFIRMED`로 남는다(완료 처리를 하는 스케줄러가 없다).
- **지원하지 않는 HTTP 메서드로 호출하면 405가 아니라 500이 나온다.** (예: `GET /api/workorders/1/cancel`) 예외 처리기에 해당 예외가 빠져 있다.
- **Redis 장애 때의 동작을 아직 다루지 않았다.**
- **시간대 정보가 없다.** 시간은 `LocalDateTime`이고, 화면의 취소/종료 버튼은 브라우저 시계 기준으로 보인다(최종 판단은 항상 서버).
- **프론트엔드 자동 테스트가 없다.**
- **부하 테스트 결과는 아직 정리하지 않았다.** 측정한 뒤에 이 문서에 추가한다.
- 계획: 배포(Docker Compose, Flyway, HTTPS, 자동 배포), Redis 장애 처리, 부하 테스트와 인덱스 비교, 모니터링, 아두이노로 설비 가동 상태 반영.

## 문서

- [프론트엔드 README](frontend/README.md): 화면 구조와 실행
- [설계 로그](docs/design-log.md): 진행하며 내린 설계 결정
