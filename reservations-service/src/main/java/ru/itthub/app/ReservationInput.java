package ru.itthub.app;

public record ReservationInput(long visitorId, String tableZone, String reserveTime, int persons, boolean confirmed) {
}
