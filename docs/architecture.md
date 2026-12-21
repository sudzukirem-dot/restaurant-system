# Архитектура: Бронирование столиков

## 1. Что делает система
Ресторан бронирует столики для посетителей.

**Основной сценарий:** посетитель создаёт запись «бронь столика» → Gateway передаёт запрос в reservations-service → сервис проверяет посетителя в visitors-service, сохраняет запись в PostgreSQL и отправляет уведомление.

## 2. C4 Level 1 — Context
```mermaid
C4Context
title Уровень 1. Context — Бронирование столиков
Person(user, "Посетитель", "Пользуется системой через браузер или приложение")
System(sys, "Бронирование столиков", "Ресторан бронирует столики для посетителей")
System_Ext(ext, "SMS-шлюз", "Внешняя система для уведомлений")
Rel(user, sys, "Создаёт и просматривает брони", "HTTPS")
Rel(sys, ext, "Отправляет уведомления", "HTTPS")
UpdateLayoutConfig($c4ShapeInRow="3", $c4BoundaryInRow="1")
```

## 3. C4 Level 2 — Container
```mermaid
C4Container
title Уровень 2. Container — Бронирование столиков
Person(user, "Посетитель")
System_Boundary(sys, "Бронирование столиков") {
  Container(gw, "API Gateway", "nginx 1.27", "Единая точка входа: маршруты, лимит, балансировка")
  Container(people, "visitors-service", "Java 21, Spring Boot", "Посетители: CRUD")
  Container(main, "reservations-service", "Spring Boot, 2 экземпляра", "Брони столиков: CRUD, кэш")
  Container(notify, "notify-service", "Java 21, Spring Boot", "Уведомления, пишет в лог")
  ContainerDb(db, "PostgreSQL", "postgres:16", "Таблицы visitors и reservations")
  ContainerDb(cache, "Redis", "redis:7", "Кэш списка, TTL 30 с")
}
System_Ext(ext, "SMS-шлюз")
Rel(user, gw, "Запросы", "HTTP :8080")
Rel(gw, people, "/api/visitors", "HTTP :8080")
Rel(gw, main, "/api/reservations", "HTTP :8080")
Rel(main, people, "Проверяет, что посетитель существует", "HTTP :8080")
Rel(main, notify, "POST /notify", "HTTP :8080")
Rel(people, db, "SQL", "TCP :5432")
Rel(main, db, "SQL", "TCP :5432")
Rel(main, cache, "GET / SET", "TCP :6379")
Rel(notify, ext, "Уведомление (имитация)", "HTTPS")
UpdateLayoutConfig($c4ShapeInRow="3", $c4BoundaryInRow="1")
```

## 4. C4 Level 3 — Component
```mermaid
C4Component
title Уровень 3. Component — reservations-service
Container(gw, "API Gateway", "nginx")
Container_Boundary(api, "reservations-service") {
  Component(ctrl, "ReservationController", "Spring Web", "Маршруты /health и /reservations")
  Component(jdbc, "JdbcTemplate", "Spring JDBC", "SQL-запросы к таблице")
  Component(cache, "StringRedisTemplate", "Spring Data Redis", "Кэш списка")
  Component(client, "RestClient", "Spring Web", "Вызовы других сервисов")
}
ContainerDb(db, "PostgreSQL", "postgres:16")
ContainerDb(cache, "Redis", "redis:7")
Container(people, "visitors-service", "Spring Boot")
Container(notify, "notify-service", "Spring Boot")
Rel(gw, ctrl, "HTTP")
Rel(ctrl, jdbc, "Читает и пишет")
Rel(ctrl, cache, "Проверяет кэш")
Rel(ctrl, client, "Вызывает")
Rel(jdbc, db, "SQL")
Rel(ctrl, cache, "GET / SET")
Rel(client, people, "GET /visitors/{id}")
Rel(client, notify, "POST /notify")
UpdateLayoutConfig($c4ShapeInRow="3", $c4BoundaryInRow="1")
```

## 5. Путь запроса
```mermaid
sequenceDiagram
actor U as Посетитель
participant G as Gateway (nginx)
participant M as reservations-service
participant P as visitors-service
participant D as PostgreSQL
participant R as Redis
participant N as notify-service
U->>G: POST /api/reservations
G->>M: POST /reservations
M->>P: GET /visitors/1
P-->>M: 200 (найден)
M->>D: INSERT INTO reservations
M->>R: DEL кэш списка
M-->>N: POST /notify
M-->>G: 201 Created
G-->>U: 201 + JSON
```
## 6. Роли компонентов

| Компонент | Технология | Роль |
|---|---|---|
| API Gateway | nginx 1.27 | Единая точка входа на порт 8080: маршрутизация запросов к сервисам, ограничение частоты запросов (5 r/s, ответ 429), скрытие версии nginx, балансировка нагрузки между экземплярами reservations-service |
| visitors-service | Java 21, Spring Boot | CRUD-операции над посетителями ресторана (создание, получение списка и одного, изменение, удаление), валидация `fullName`, хранение в PostgreSQL |
| reservations-service | Java 21, Spring Boot (2 экземпляра) | CRUD-операции над бронями столиков, проверка существования посетителя через visitors-service, отправка уведомлений в notify-service, кэширование списка броней в Redis (TTL 30 с) с инвалидацией при изменениях |
| notify-service | Java 21, Spring Boot | Приём уведомлений через `POST /notify`, хранение сообщений в памяти и запись в лог контейнера (имитация SMS-шлюза) |
| PostgreSQL | postgres:16 | Основное хранилище данных: таблицы `visitors` и `reservations`, данные сохраняются в Docker volume `db_data` |
| Redis | redis:7-alpine | Кэш списка броней (`reservations:all`) с ограничением памяти 64 МБ и политикой `allkeys-lru` |

## 7. Почему Redis
Список броней (`GET /api/reservations`) читают значительно чаще, чем меняют: в обычной работе ресторана запросов на просмотр много, а создание/изменение/удаление брони происходит реже. Redis хранит готовый JSON-ответ в памяти 30 секунд: первый запрос после изменения читает PostgreSQL и кладёт результат в кэш (`X-Cache: MISS`), а последующие запросы в течение 30 секунд отдают данные из Redis (`X-Cache: HIT`). Это снижает нагрузку на PostgreSQL и ускоряет ответ. При любом изменении брони (`POST`/`PUT`/`DELETE`) ключ `reservations:all` удаляется, поэтому кэш не устаревает.

## 8. Безопасность
В проекте реализованы следующие меры защиты:
1. **Запуск Java-сервисов от непривилегированного пользователя `app`** — в `Dockerfile` создаётся системный пользователь `app`, и контейнеры работают не от `root`; это уменьшает последствия возможной компрометации контейнера.
2. **Ограничение частоты запросов на Gateway (`limit_req`)** — не более 5 запросов в секунду с одного IP (burst=10), при превышении возвращается `429 Too Many Requests`, что защищает систему от перегрузки и простого DoS.
3. **Скрытие версии nginx (`server_tokens off`)** — в ответах отдаётся только `Server: nginx` без номера версии, чтобы злоумышленнику было сложнее подобрать известную уязвимость.
4. **Изоляция внутренней сети (`backend: internal: true`)** — PostgreSQL, Redis и внутренние сервисы доступны только внутри Docker-сети `backend`; наружу опубликован только порт `8080` API Gateway, а порты остальных сервисов не пробрасываются.
5. **Секреты не попадают в Git** — пароль БД и логин Docker Hub хранятся в `.env`, который добавлен в `.gitignore`; в репозитории лежит только шаблон `.env.example` без реальных паролей.
6. **Параметризованные SQL-запросы** — `JdbcTemplate` использует плейсхолдеры `?`, что предотвращает SQL-инъекции.
