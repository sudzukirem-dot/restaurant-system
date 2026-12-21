# Бронирование столиков

Ресторан бронирует столики для посетителей.

Автор: Амаева Фатима Саидовна, группа ЗП2.24

## Состав системы
- gateway — nginx, единственный вход :8080
- visitors-service — посетители, CRUD
- reservations-service — брони столиков, CRUD, кэш Redis, вызывает другие сервисы
- notify-service — уведомления в лог
- PostgreSQL 16 (volume db_data), Redis 7

## Запуск
cp .env.example .env      # и заполнить значения
docker compose up -d --build
docker compose ps

## Проверка
curl http://localhost:8080/api/visitors
curl http://localhost:8080/api/reservations
curl http://localhost:8080/api/notifications
./scripts/check.sh

## Документация
Схемы C4 — docs/architecture.md, картинки — docs/*.png, конфликт — git-conflict.md.
Образы: sudzukirem/restaurant-visitors:1.0, sudzukirem/restaurant-reservations:1.0, sudzukirem/restaurant-notify:1.0
