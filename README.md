# Baro Farm

프로그래머스 데브코스 단기심화 과정에서 진행한 농산물 직거래 플랫폼 [Baro Farm 팀 프로젝트](https://github.com/prgrms-be-adv-devcourse/beadv2_2_dogs_BE)에서 출발한 포크입니다.

이 포크는 주문, 결제, 재고 기능을 유지합니다. 상품 카탈로그는 `baro-product`에서 제공하며, 쇼핑 화면은 `frontend`에서 제공합니다.

- [리팩터링 범위와 완료 기준](spec.md)
- [저장소 작업 지침과 GitHub 컨벤션](AGENTS.md)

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
