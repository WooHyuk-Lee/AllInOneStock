# ![AllInOneStock](docs/portfolio/assets/banner.svg)

## 프로젝트 소개

**AllInOneStock은 경제 뉴스에서 얻은 투자 아이디어를 가상 자금으로 시험해 보는 국내 주식 모의투자 서비스입니다.**

뉴스를 읽다가 관심이 생긴 기업의 주가를 찾아보고, 직접 매수와 매도 시점을 정해 볼 수 있습니다. 거래를 마친 뒤에는 매매 내역과 자산 변화를 함께 보며 내 판단이 어떤 결과로 이어졌는지 돌아볼 수 있습니다.

## 목차

- **[주요 기능](#주요-기능)**
- **[기술 스택](#기술-스택)**
- **[인프라 아키텍처](#인프라-아키텍처)**
- **[핵심 기술](#핵심-기술)**
- **[트러블슈팅](#트러블슈팅)**

## 주요 기능

### 주식 시장

종목명이나 코드로 국내 상장 종목을 찾습니다. 검색 결과에서 종목을 선택하면 해당 종목의 시세와 차트가 열립니다.

![종목 목록에서 삼성전자와 SK하이닉스를 검색하고 상세 화면으로 이동](docs/portfolio/assets/market.gif)

### 실시간 주식 시세

일봉과 1분봉을 오가며 거래량과 가격 흐름을 살펴봅니다. 일봉에서는 5·10·20·60·120일 이동평균선을 비교하고, 호가창에서는 매수·매도 잔량을 확인합니다.

![일봉과 분봉, 이동평균선, 거래량과 실시간 호가](docs/portfolio/assets/stock.gif)

### 모의투자

매수할 수량을 입력하고 호가와 예상 금액을 확인한 뒤 주문합니다. 가상계좌에 반영된 주식을 확인하고 원하는 수량만큼 매도할 수 있습니다.

![가상 매수 주문 확인부터 보유 종목 반영과 매도까지](docs/portfolio/assets/trade.gif)

### 자산 관리

보유 종목별 평균 매입가와 평가손익을 비교하고, 시세에 따라 총자산이 어떻게 달라지는지 확인합니다. 매도 후에는 내 자산에서 실현손익을, 거래 내역에서 체결 가격과 수량을 살펴봅니다.

![두 종목의 평가손익과 총자산 변화, 매도 후 거래 내역](docs/portfolio/assets/portfolio.gif)

### 경제 인사이트

**경제 뉴스**에서 주요 기사를 읽고 **거시경제**에서 미국의 금리와 고용·실업률 추이를 살펴봅니다. **시장 위험**에서는 미국 종합 화물운송지수와 ATA 기반 트럭 운송지수의 월별 흐름을 각각 확인합니다.

![경제 뉴스에서 거시경제를 거쳐 시장 위험의 두 운송지수로 이동](docs/portfolio/assets/insights.gif)

## 기술 스택

### Common

![Git, GitHub](docs/portfolio/assets/stack-common.svg)

### Frontend

<picture>
  <source media="(max-width: 640px)" srcset="docs/portfolio/assets/stack-frontend-mobile.svg">
  <img src="docs/portfolio/assets/stack-frontend.svg" alt="React, TypeScript, Tailwind CSS, Vite, Lightweight Charts">
</picture>

### Backend

<picture>
  <source media="(max-width: 640px)" srcset="docs/portfolio/assets/stack-backend-mobile.svg">
  <img src="docs/portfolio/assets/stack-backend.svg" alt="Java 17 (Eclipse Temurin 17), Spring Boot, Spring Security, Gradle">
</picture>

### Database

<picture>
  <source media="(max-width: 640px)" srcset="docs/portfolio/assets/stack-database-mobile.svg">
  <img src="docs/portfolio/assets/stack-database.svg" alt="MySQL, Redis 7, Flyway">
</picture>

### Infrastructure

<picture>
  <source media="(max-width: 640px)" srcset="docs/portfolio/assets/stack-infrastructure-mobile.svg">
  <img src="docs/portfolio/assets/stack-infrastructure.svg" alt="Docker Compose, Nginx, GitHub Actions, Amazon EC2">
</picture>

### External APIs

![한국투자증권 KIS API 및 NAVER API HUB](docs/portfolio/assets/stack-external-apis.svg)

## 인프라 아키텍처

![브라우저와 Spring Boot의 통신 경로, 외부 API 연동 및 AWS 배포 당시의 구성](docs/portfolio/assets/architecture.svg)

Nginx가 웹 화면과 API를 같은 주소로 제공합니다. 다종목 상세 화면은 **Raw WebSocket**으로 최신 시세를 요청하고, DEMO 시세 화면은 **STOMP**로 종목별 시세를 구독합니다. Spring Boot는 가상 주문을 처리하고 MySQL에 계좌와 체결 내역을 저장합니다. Redis에는 DEMO의 최신 시세를 보관합니다.

## 핵심 기술

- **계좌 단위 비관적 락** — MySQL 트랜잭션에서 `SELECT … FOR UPDATE`로 계좌를 먼저 잠급니다. 서로 다른 종목을 동시에 매수해도 같은 잔고를 두 번 쓰지 않도록 합니다.
- **주문 멱등성과 복구** — 계좌 ID와 요청 키에 유니크 제약을 둡니다. 주문 응답이 끊기면 같은 키로 기존 체결을 찾아 중복 매매를 막습니다.
- **시세 조회 캐시와 Single-flight** — 같은 종목·유형의 동시 요청은 진행 중인 조회 결과를 공유합니다. 완료된 결과는 잠시 캐시합니다. 대기열에서는 차트보다 현재가·호가 조회를 우선합니다.
- **실시간 구독 공유** — 하나의 공급자 연결에서 종목과 채널별로 구독을 공유합니다. 해당 종목을 쓰는 화면과 금융 기능이 모두 빠지면 해제를 예약합니다.
- **거래 내역 페이지네이션** — DEMO의 매수·매도 필터에는 복합 인덱스를 사용합니다. 페이지를 지정하면 주문 ID부터 고르고, 연속 조회에는 마지막 ID를 커서로 씁니다.
- **시세 장애 대응** — 체결가나 호가가 20초보다 오래되면 신규 체결을 차단합니다. 자동 재연결 후에는 새 연결 세대의 시세를 종목별로 다시 검증합니다.

## 트러블슈팅

| 사례 | 확인한 결과 |
|---|---|
| [두 종목이 같은 잔고를 쓸 때](docs/troubleshooting/01-account-lock.md) | 합성 계좌에 5,000만 원을 두고 3,500만 원씩 두 종목을 동시에 주문해 한 건만 체결됨을 확인했습니다. |
| [주문 응답을 받지 못했을 때](docs/troubleshooting/02-order-recovery.md) | 격리 MySQL에서 같은 키로 동시에 보낸 8건이 모두 같은 체결 ID를 반환했습니다. |
| [같은 시세에 몰린 32건의 요청](docs/troubleshooting/03-single-flight.md) | 합성 시험에서 현재가와 호가를 한 번씩 조회해 **32건 모두**에 응답했습니다. |
| [실시간 연결 127개가 끊긴 이유](docs/troubleshooting/04-shared-stream.md) | 요청 간격을 단조 시계로 측정한 뒤 합성 클라이언트 **128개**가 조기 종료 없이 시세를 받았습니다. |
| [거래 내역 10만 건의 뒷페이지 조회](docs/troubleshooting/05-order-history.md) | DEMO 합성 주문의 뒷페이지 조회에서 HTTP p95를 **300.9ms에서 139.1ms**로 줄였습니다. |
| [시세가 끊긴 뒤 거래를 재개하는 조건](docs/troubleshooting/06-market-recovery.md) | 실제 KIS 연결을 끊고 자동 복구를 시험했습니다. 재연결 후 두 종목의 가상 주문 가능 시점이 달랐습니다. |
