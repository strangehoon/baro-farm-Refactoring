# Baro Farm

프로그래머스 데브코스 단기심화 과정에서 진행한 농산물 직거래 플랫폼 [Baro Farm 팀 프로젝트](https://github.com/prgrms-be-adv-devcourse/beadv2_2_dogs_BE)에서 출발한 포크입니다.

이 포크는 주문, 결제, 재고 기능을 유지합니다. 상품 카탈로그는 `baro-product`에서 제공하며, 쇼핑 화면은 `frontend`에서 제공합니다.

- [리팩터링 범위와 완료 기준](spec.md)
- [저장소 작업 지침과 GitHub 컨벤션](AGENTS.md)

## 로컬 데이터 인프라

저장소 루트에서 `docker compose -f docker-compose.data.yml up -d`를 실행하면 서비스별 MySQL 3개와 Kafka가 시작됩니다. 세 Spring Boot 서비스는 각자 아래 포트로 접속합니다.

| MySQL 서비스 | 로컬 포트 | CPU 상한 환경 변수 | 메모리 상한 환경 변수 |
| --- | --- | --- | --- |
| mysql-product | 3307 | PRODUCT_DB_CPUS | PRODUCT_DB_MEMORY |
| mysql-order | 3308 | ORDER_DB_CPUS | ORDER_DB_MEMORY |
| mysql-payment | 3309 | PAYMENT_DB_CPUS | PAYMENT_DB_MEMORY |

각 DB의 기본 상한은 t3.small 사양에 맞춘 2 vCPU와 메모리 2 GiB입니다. 예를 들어 주문 DB만 조정하려면 루트 `.env`에 `ORDER_DB_CPUS=0.75`와 `ORDER_DB_MEMORY=768m`를 한 줄씩 설정한 뒤 같은 Compose 명령을 다시 실행합니다.

기존 단일 MySQL 컨테이너(`baro-mysql`)가 실행 중이면 먼저 `docker stop baro-mysql`로 3307 포트를 비웁니다. 분리된 DB는 새 볼륨에서 시작하며, 이전 데이터는 기존 `mysql-data` 볼륨에 남습니다.

## 백엔드를 컨테이너로 실행

상품·주문·결제 앱 컨테이너의 상한은 각각 2 vCPU와 메모리 2 GiB입니다. 로컬에서 직접 실행 중인 앱이 있으면 먼저 종료해 포트를 비웁니다. 저장소 루트의 PowerShell에서 다음 명령으로 실행합니다.

```powershell
.\gradlew.bat :baro-product:bootJar :baro-order:bootJar :baro-payment:bootJar
docker compose -f docker-compose.data.yml --profile apps up -d --build
```

`apps` 프로필은 MySQL과 Kafka도 함께 시작합니다. 브라우저에서 사용하는 API 포트는 상품 `8082`, 주문 `8083`, 결제 `8088`입니다. 토스 테스트 결제를 사용하려면 Compose 실행 전에 PowerShell 환경 변수 `TOSS_SECRET_KEY`를 설정합니다.

## 로컬 모니터링

백엔드 JAR를 빌드한 뒤 저장소 루트에서 모니터링 구성을 함께 시작합니다.

```powershell
.\gradlew.bat :baro-product:bootJar :baro-order:bootJar :baro-payment:bootJar
docker compose -f docker-compose.data.yml -f docker-compose.monitoring.yml --profile apps up -d --build
```

[Grafana 대시보드](http://localhost:3000/d/baro-local)에서 서비스별 HTTP 요청률과 JVM 힙, 컨테이너별 CPU·메모리, MySQL별 접속 수와 쿼리율, Kafka 브로커 수와 컨슈머 그룹 지연을 확인합니다. Grafana의 최초 로그인은 `admin` / `admin`입니다. 데이터 소스와 대시보드는 자동 등록됩니다.

[Prometheus 수집 상태](http://localhost:9090/targets)에서 15초마다 수집하는 대상의 상태를 확인합니다. MySQL 자체 연결 상태는 대시보드의 `mysql_up` 값으로 확인합니다. Kafka 지연은 컨슈머 그룹이 오프셋을 기록한 뒤 표시됩니다.

전체 스택을 종료할 때는 같은 Compose 파일과 프로필로 `down`을 실행합니다. 수집 데이터와 Grafana 설정은 각각 전용 볼륨에 보관됩니다.

## 쇼핑 화면 실행

1. `frontend/.env.example`을 `.env`로 복사하고 필요한 API 주소와 토스 클라이언트 키를 설정합니다.
2. 주문, 결제, 상품 백엔드와 로컬 MySQL/Kafka를 실행합니다. 데이터 인프라 실행 예시는 `docker-compose.data.yml`을 참고합니다.
3. 프런트엔드 디렉터리에서 의존성을 설치하고 개발 서버를 시작합니다.

```bash
cd frontend
npm install
npm run dev
```

기본 API 주소는 주문 `8083`, 결제 `8088`, 상품 `8082` 포트입니다. 상품 서비스의 초기 카탈로그는 설정으로 비활성화할 수 있습니다. 프론트엔드에는 개발 연동 체험 상점의 API 개별 연동 테스트 클라이언트 키(`test_ck`)를 `frontend/.env`의 `VITE_TOSS_CLIENT_KEY`에 설정합니다. 결제 서버에는 같은 키 쌍의 시크릿 키(`test_sk`)를 PowerShell의 `TOSS_SECRET_KEY` 환경 변수로 설정한 뒤 실행합니다. 시크릿 키는 프론트엔드 `.env`나 Git에 넣지 않습니다. 장바구니는 브라우저에 보관하며 별도 장바구니 API를 호출하지 않습니다.

## 테스트와 빌드

```bash
cd frontend
npm test
npm run build
```

백엔드 테스트는 MySQL Testcontainers를 사용하므로 Docker가 필요합니다. 테스트 관례는 [docs/TESTING_CONVENTIONS.md](docs/TESTING_CONVENTIONS.md)를 따릅니다.
